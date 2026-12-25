# Reads porelo's printed form: the start's refusal.
@slow
Feature: A task starts only after a probe from inside shows its network block holds

    After its container is up and its hooks ran, and before any helper that serves its agent starts,
    the start compares the egress rules loaded in the task's network namespace with the ones it
    prepared: the chain on its network interface and its ports, never the addresses a grant adds. Rules that differ
    refuse the start, and the task is stopped and kept. Before an agent's session comes up, the start
    then probes from inside the task, as the agent's user: a listener of Porelo's own on the host must
    not be reached, a name the task may not reach must answer NXDOMAIN from the task's own resolver and
    be closed by its proxy, and the host's upstream resolvers must not answer. A block that does not hold refuses the start,
    and the refusal leaves no container and no open port behind.

    Scenario: a task whose loaded rules a later hook changed is refused before its helpers, and kept stopped
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a project called "blockopen" of class "guarded" with a file in it
        # A hook of the test's own, sorted after Porelo's firewall hook and matched to this project's
        # tasks alone, accepts every outgoing packet: rules the start did not prepare, which the
        # comparison of the loaded rules must catch before the probe runs. The trap removes the hook
        # and its directory however the script ends.
        When a script runs:
            """
            hooks="${XDG_CONFIG_HOME:-$HOME/.config}/containers/oci/hooks.d"
            dir="${XDG_STATE_HOME:-$HOME/.local/state}/porelo-acceptance-open-egress"
            trap 'rm -f "$hooks/zz-acceptance-open-egress.json"; rm -rf "$dir"' EXIT
            mkdir -p "$hooks" "$dir"
            cat > "$dir/open-egress" <<'HOOK'
            #!/bin/sh
            pid=$(sed -n 's/.*"pid": *\([0-9][0-9]*\).*/\1/p')
            exec nsenter --target "$pid" --net nft insert rule netdev porelo egress accept
            HOOK
            chmod 755 "$dir/open-egress"
            cat > "$hooks/zz-acceptance-open-egress.json" <<JSON
            {"version":"1.0.0","hook":{"path":"$dir/open-egress","args":["open-egress"],"timeout":30},
             "when":{"annotations":{"org\\\\.fuin\\\\.porelo\\\\.sidecar":".*porelo-blockopen_.*"}},
             "stages":["createRuntime"]}
            JSON
            echo "the hook that opens egress is in place"
            porelo task start --project blockopen --repository blockopen --agent stub --detach --clearance deny > "$dir/out.txt" 2> "$dir/err.txt"
            echo "exit $?"
            cat "$dir/out.txt" "$dir/err.txt"
            # The name is put together, so this script's own command line never matches it.
            p="porelo-""blockopen_"
            name=$(podman ps -a --format '{{.Names}}' | grep "^$p" | head -n 1)
            [ -n "$name" ] && echo "the container was kept" || echo "no container was kept"
            podman ps --format '{{.Names}}' | grep -q "^$p" && echo "it still runs" || echo "it does not run"
            state="${XDG_RUNTIME_DIR:-/run/user/$(id -u)}/porelo/$name"
            grep -q 'egress verify .*not decided: accept' "$state/hooks.log" 2>/dev/null \
                && echo "the hooks log names the difference" || echo "the hooks log names nothing"
            ps -u "$(id -u)" -o args= | grep -q -- "[s]hield serve .*/$p" && echo "its resolver and proxy were left" || echo "no resolver and proxy were left"
            [ -n "$name" ] && porelo task remove "$name" --force > /dev/null 2>&1
            podman ps -a --format '{{.Names}}' | grep -q "^$p" && echo "a container was left" || echo "no container was left"
            """
        Then its output contains "the hook that opens egress is in place"
        And its output contains "exit 70"
        And its output contains "differ: not decided: accept"
        And its output contains "porelo doctor"
        And its output contains "kept      porelo-blockopen_"
        And its output contains "the container was kept"
        And its output contains "it does not run"
        And its output contains "the hooks log names the difference"
        And its output contains "no resolver and proxy were left"
        And its output contains "no container was left"
        When a script runs:
            """
            test -e "${XDG_CONFIG_HOME:-$HOME/.config}/containers/oci/hooks.d/zz-acceptance-open-egress.json" \
                && echo "the hook is still in place" || echo "the hook is gone"
            test -e "${XDG_STATE_HOME:-$HOME/.local/state}/porelo-acceptance-open-egress" \
                && echo "its directory is still there" || echo "its directory is gone"
            """
        Then its output contains "the hook is gone"
        And its output contains "its directory is gone"

    Scenario: a task whose loaded rules are the prepared ones starts, and nothing is said of them
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a project called "rulesheld" of class "guarded" with a file in it
        When a task called "held" is started in "rulesheld" for the "stub" agent and left running
        And a script runs about the task:
            """
            test -s {state}/ruleset.nft && echo "the prepared rules are recorded"
            grep -q 'egress verify' {state}/hooks.log 2>/dev/null && echo "a difference was logged" || echo "no difference was logged"
            podman ps --format '{{.Names}}' | grep -qx {task} && echo "the task runs" || echo "the task does not run"
            """
        Then its output contains "the prepared rules are recorded"
        And its output contains "no difference was logged"
        And its output contains "the task runs"

    Scenario: doctor proves the block on a throwaway task and leaves none behind
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a project called "doctorproof" of class "guarded" with a file in it
        # Doctor probes in a task image already built here; a task started first builds one.
        When a task called "image" is started in "doctorproof" for the "stub" agent and left running
        And a script runs:
            """
            porelo doctor | grep -E '^network block '
            # The name is put together, so this script's own command line never matches it.
            p="porelo-""doctor-"
            podman ps -a --format '{{.Names}}' | grep -q "^$p" && echo "a throwaway task was left" || echo "no throwaway task was left"
            # Its helpers - conmon, the hooks' processes, its resolver and proxy - name it or its files.
            ps -u "$(id -u)" -o args= | grep -q -- "[p]${p#p}" && echo "a helper of the throwaway task was left" || echo "no helper of the throwaway task was left"
            ls "${XDG_RUNTIME_DIR:-/run/user/$(id -u)}/porelo" 2>/dev/null | grep -q "^$p" && echo "its files were left" || echo "no files of it were left"
            """
        Then its output has a line matching "network block +held in a throwaway task from .*"
        And its output contains "no throwaway task was left"
        And its output contains "no helper of the throwaway task was left"
        And its output contains "no files of it were left"
