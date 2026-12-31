# Reads porelo's printed form: the start's refusal.
@slow
Feature: A task that must not start, and what its refusal leaves behind

    A refusal is only worth having if it creates nothing on its way out. A start that failed after its
    broker was listening, or an unattended run refused after its gate mirror was made, is the old
    failure with a different exit code - and the next run fails for a reason that has nothing to do
    with what changed.

    Scenario: a start names the repository it is for, and a dry run needs none
        Given a project called "chosen" of class "guarded" with a file in it
        # Porelo never picks, not even where the project has exactly one; the refusal names where to look.
        When a script runs "porelo task start --project chosen --agent stub --detach --clearance deny"
        Then it exits non-zero
        And its output contains "--repository"
        And its output contains "chosen"
        # A dry run starts nothing, so what it reports without one is the plan every repository shares.
        When a script runs "porelo task start --project chosen --agent stub --dry-run"
        Then it exits zero

    Scenario: a task whose image cannot be built fails, and leaves no helper and no pid behind
        # Broken on purpose so the failure comes after the broker is listening and before a container
        # exists - the gap no poststop hook covers, because it only fires for a container that ran.
        Given a project called "unbuildable" of class "guarded" whose project file also says:
            """
            image:
              from: "porelo-no-such-base-image:0"
            """
        When a script runs:
            """
            porelo task start --project unbuildable --repository unbuildable --agent stub --detach --clearance deny >/dev/null 2>&1 \
                && echo "the start reported success" || echo "the start failed"
            # The name is put together here, so this script's own command line does not match it.
            p=unbuildable
            pgrep -f "[s]okar-${p}_" >/dev/null && echo "a helper is still running" || echo "no helper is running"
            find "${XDG_RUNTIME_DIR:-/run/user/$(id -u)}/porelo" -maxdepth 2 -path "*porelo-${p}_*" -name '*.pid' | grep -q . \
                && echo "a pid file claims a live helper" || echo "no pid file is left"
            rm -rf "${XDG_RUNTIME_DIR:-/run/user/$(id -u)}/porelo/porelo-${p}_"*
            """
        Then its output contains "the start failed"
        And its output contains "no helper is running"
        And its output contains "no pid file is left"

    Scenario: an image made for another processor is refused before anything is built, the index's own starts
        # One image of ubuntu for each processor, and the index both are listed in.
        Given a project called "foreign" of class "guarded" whose project file also says:
            """
            image:
              from: "docker.io/library/ubuntu@sha256:68ee22004a9109b44973313b02ff7b1de250f1de0f5ecb628d73f579aaff33ac"
            """
        When a script runs:
            """
            index=68ee22004a9109b44973313b02ff7b1de250f1de0f5ecb628d73f579aaff33ac
            amd64=a2d43bffc46670d7108bb3c0468c67c5557c4c92e83e1e34cbff1322ad1b94dc
            arm64=18b33ff3829707f31ada654a963b9ee35f2e6f0241b964bd17a22a9b330cb63d
            case "$(uname -m)" in aarch64) other=$amd64; said="amd64, and this machine is arm64" ;; *) other=$arm64; said="arm64, and this machine is amd64" ;; esac
            trap 'porelo task remove porelo-foreign_own --force > /dev/null 2>&1; podman rmi porelo/foreign "docker.io/library/ubuntu@sha256:$other" > /dev/null 2>&1' EXIT
            sed -i "s/$index/$other/" ~/foreign/project.yml && git -C ~/foreign commit -q -am other
            timeout 600 porelo task start other --project foreign --repository foreign --agent stub --attach shell --detach --clearance deny > ~/foreign.said 2>&1
            echo "other exit $?"
            grep -qF "the image docker.io/library/ubuntu@sha256:$other is made for $said" ~/foreign.said && echo "both are named" || cat ~/foreign.said
            rm -f ~/foreign.said
            podman image exists porelo/foreign && echo "an image was built" || echo "no image was built"
            podman ps -a --format '{{.Names}}' | grep -q '^porelo-foreign_other' && echo "a container was made" || echo "no container was made"
            sed -i "s/$other/$index/" ~/foreign/project.yml && git -C ~/foreign commit -q -am index
            timeout 600 porelo task start own --project foreign --repository foreign --agent stub --attach shell --detach --clearance deny
            echo "own exit $?"
            """
        Then its output has a line matching "other exit [1-9][0-9]*"
        And its output contains "both are named"
        And its output contains "no image was built"
        And its output contains "no container was made"
        And its output contains "own exit 0"

    Scenario: an unattended run with a locked vault is refused, and creates nothing
        # The one case where Porelo refuses instead of warning: nobody is watching, so the failure would be
        # found later by somebody who did not start it, with a workspace and a container to clear up.
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a project called "locked" of class "guarded" with a file in it
        # The vault still holds the credential; what is missing is the ability to read it.
        When a script runs:
            """
            rm -rf "${XDG_DATA_HOME:-$HOME/.local/share}/porelo/mirrors/locked.git"
            porelo vault lock >/dev/null
            porelo task start unattended --project locked --repository locked --agent stub --clearance deny -P "say hello and stop"
            echo "exit $?"
            test -d "${XDG_DATA_HOME:-$HOME/.local/share}/porelo/mirrors/locked.git" && echo "a gate mirror was made" || echo "no gate mirror was made"
            podman ps -a --format '{{.Names}}' | grep -q '^porelo-locked_unattended' && echo "a container was made" || echo "no container was made"
            """
        Then its output contains "the vault is locked"
        And its output does not contain "exit 0"
        And its output contains "no gate mirror was made"
        And its output contains "no container was made"

    Scenario: a start that names a directory of the host without accepting its reminder makes nothing
        Given a project called "shared" of class "guarded" with a file in it
        # The general --yes is there to show that it does not accept this.
        When a script runs:
            """
            mkdir -p ~/shared-exchange
            before=$(stat -c '%a %u %g %Z' ~/shared-exchange)
            porelo task start reader --project shared --repository shared --agent stub --attach shell --detach --clearance deny --yes --host-directory ~/shared-exchange
            echo "exit $?"
            podman ps -a --format '{{.Names}}' | grep -q '^porelo-shared_reader' && echo "a container was made" || echo "no container was made"
            test "$before" = "$(stat -c '%a %u %g %Z' ~/shared-exchange)" && echo "the directory is as it was" || echo "the directory was changed"
            rmdir ~/shared-exchange
            """
        Then its output contains "--accept-reminder"
        And its output contains "exit 64"
        And its output contains "no container was made"
        And its output contains "the directory is as it was"
