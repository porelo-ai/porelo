# Asks the daemon itself: no command of porelo's shows or makes this merge.
@slow @pr-review
Feature: A change that waits on one machine is merged and signed on the person's own computer

    The person's window takes waiting work from the machine it waits on as a bundle, and gives it to the daemon of the
    computer the person sits at, with the repository's address. That daemon shows the merge, signs it with the key of
    the person's SSH agent and pushes it with the credential kept there. One account plays both machines here: the
    merging call carries everything the daemon is told, and it opens no gate. The repository is served by the stub git
    forge, over https and to the person's credential alone.

    Scenario: a waiting change of project.yml is shown whole, signed with the person's key and pushed, once
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And the stub git forge serves pull requests to the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        And the credentials hold the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "stub-forge-review" for the instance "stub-forge@{forge}/" of kind "token"
        And the credentials hold the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "stub-forge-git" for the instance "git@{forge}/" of kind "token"
        And a daemon of this scenario's own
        And the scenario's vault is open to its daemon
        And a project called "countersigned" of class "guarded" with a file in it
        When a task called "rules" is started in "countersigned" for the "stub" agent and left running
        And a script runs about the task:
            """
            podman exec --user agent {task} sh -c 'cd /workspace && echo "# read by a person first" >> project.yml && git add project.yml && git -c user.email=agent@localhost -c user.name=agent commit -qm "acceptance: change the rules" && timeout 30 git push -q porelo HEAD:"$PORELO_TASK_REF"'
            """
        Then it exits zero
        When a script runs:
            """
            work=$(mktemp -d)
            forge=~/porelo-stub-git-forge
            before=$(systemctl --user show-environment | sed -n 's/^SSH_AUTH_SOCK=//p')
            # No agent of the machine's own is ever given the key or ended.
            unset SSH_AUTH_SOCK SSH_AGENT_PID
            had_config=$(test -e ~/.gitconfig && echo yes)
            named=
            put_back() {
                if [ -n "$before" ]; then
                    systemctl --user set-environment "SSH_AUTH_SOCK=$before"
                else
                    systemctl --user unset-environment SSH_AUTH_SOCK
                fi
                for each in $named; do git config --global --unset "$each"; done
                [ -n "$had_config" ] || rm -f ~/.gitconfig
                ssh-agent -k > /dev/null 2>&1
                rm -rf "$work"
            }
            trap put_back EXIT
            # The person's name is their git's own; an account without one gets one while this runs.
            for each in user.name=Person user.email=person@example.org; do
                git config --global "${each%%=*}" > /dev/null && continue
                git config --global "${each%%=*}" "${each#*=}"
                named="$named ${each%%=*}"
            done
            # An agent started after the daemon, made known the way its refusal says.
            ssh-keygen -q -t ed25519 -N '' -C "acceptance person" -f "$work/key"
            eval "$(ssh-agent -a "$work/agent")" > /dev/null && ssh-add -q "$work/key"
            systemctl --user import-environment SSH_AUTH_SOCK

            served="$forge/served/shop/countersigned"
            mkdir -p "$forge/served/shop"
            git init -q --bare --initial-branch=main "$served"
            git -C ~/countersigned push -q "$served" HEAD:main
            { daemon_python; cat <<'PY'; } > "$work/merge.py"
            import subprocess, sys
            address, served, work = sys.argv[1:]
            named = {"project": "countersigned", "name": "rules"}

            def git(*arguments):
                return subprocess.run(["git", "--git-dir", served, *arguments], check=True, capture_output=True,
                                      text=True).stdout.strip()

            def prepare(**other):
                return daemon_ask("Gate/SignedMergePrepare", {**named, "commit": waiting, "bundle": bundle,
                                                              "address": address, **other})

            def make(shown):
                return daemon_ask("Gate/SignedMergeMake", {
                    "preparation": shown["preparation"], "commit": shown["commit"],
                    "branchCommit": shown["branchCommit"], "fingerprint": shown["keys"][0]["fingerprint"]})

            waiting = daemon_ask("Gate/Review", named)["commit"]
            bundle = daemon_ask("Gate/PendingBundle", named)["bundle"]
            start = git("rev-parse", "main")

            print("plain http:", prepare(address=address.replace("https:", "http:")).get("error"))
            shown = prepare()
            if "error" in shown:
                sys.exit(json.dumps(shown))
            print("shown on:", shown["branch"], shown["branchCommit"] == start, shown["commit"] == waiting)
            print("shown files:", [each["path"] for each in shown["files"]])
            print("shown diff holds the change:", "+# read by a person first" in shown["diff"])
            print("shown keys:", [each["comment"] for each in shown["keys"]])
            print("nothing pushed yet:", git("rev-parse", "main") == start)

            # The branch gains a commit after the merge was shown.
            tree = git("rev-parse", "main^{tree}")
            other = git("-c", "user.name=Other", "-c", "user.email=other@example.org", "commit-tree", tree, "-p", start,
                        "-m", "somebody else's")
            git("update-ref", "refs/heads/main", other)
            moved = make(shown)
            print("moved branch:", moved.get("error"), moved.get("parameters", {}).get("now") == other,
                  git("rev-parse", "main") == other)
            print("used up:", make(shown).get("error"))

            made = make(prepare())
            if "error" in made:
                sys.exit(json.dumps(made))
            print("on the branch:", made["branch"], git("rev-parse", "main") == made["merge"])
            print("parents:", git("log", "-1", "--format=%P", "main") == other + " " + waiting)
            print("changed:", git("diff", "--name-only", other, "main"))
            with open(work + "/signers", "w") as signers:
                signers.write("person " + open(work + "/key.pub").read())
            git("-c", "gpg.ssh.allowedSignersFile=" + work + "/signers", "verify-commit", "main")
            print("signed by the person's key")
            print("merged twice:", prepare().get("error"))
            PY
            python3 -I "$work/merge.py" "$(cat "$forge/origin")/shop/countersigned" "$served" "$work"
            result=$?
            porelo gate pending --project countersigned | grep -c '^rules ' | sed 's/^/still waiting where it was: /'
            exit $result
            """
        Then it exits zero
        And its output contains "plain http: InvalidParameter"
        And its output contains "shown on: main True True"
        And its output contains "shown files: ['project.yml']"
        And its output contains "shown diff holds the change: True"
        And its output contains "shown keys: ['acceptance person']"
        And its output contains "nothing pushed yet: True"
        And its output contains "moved branch: BranchMoved True True"
        And its output contains "used up: PreparationGone"
        And its output contains "on the branch: main True"
        And its output contains "parents: True"
        And its output contains "changed: project.yml"
        And its output contains "signed by the person's key"
        And its output contains "merged twice: AlreadyUpstream"
        And its output contains "still waiting where it was: 1"
        # A daemon that ended with a merge shown leaves its folder; the next one removes it before it answers.
        When the daemon's unit is stopped
        And a script runs:
            """
            left="${XDG_STATE_HOME:-$HOME/.local/state}/porelo/signed-merges"
            ls -A "$left" 2>/dev/null | wc -l | sed 's/^/folders after the merges: /'
            mkdir -p -m 700 "$left/merge-left"
            """
        Then its output contains "folders after the merges: 0"
        When the daemon is started again
        And a script runs:
            """
            left="${XDG_STATE_HOME:-$HOME/.local/state}/porelo/signed-merges"
            if [ -e "$left/merge-left" ]; then echo "an earlier folder stayed"; else echo "an earlier folder is gone"; fi
            """
        Then its output contains "an earlier folder is gone"
        And a script runs "porelo task remove {task} --force" about the task
