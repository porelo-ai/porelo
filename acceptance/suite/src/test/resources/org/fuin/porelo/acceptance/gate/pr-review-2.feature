# Reads porelo's facts as --json fields: that porelo task list --json has no row for a refused start.
@slow @pr-review @long
Feature: A task's runs at a pull request on a forge, each answer released before it goes out (part 2)

    A task reviews a pull request, or answers on its own, in runs: each run is handed the whole conversation
    at the pull request as untrusted data, and what it writes there is held until the owner account releases
    it. The forge here is the stub forge adapter, which answers from a file the scenario writes and logs what
    it would have written; the agent is the stub, told what to submit in each run. The pull request's repository
    is served by the stub git forge on loopback, at the address "{forge}" stands for; the person's credentials for
    that instance, one for review and one for git, hold the forge's token, which never reaches the task. A task starts only at a pull
    request of a repository its project names: a reviewer starts in a project of the scenario's own whose
    upstream is the pull request's repository, and an author's project pushes to that repository.

    # At every pull request the task writes under the forge instance's account; no start names an account, so --write-as is an unknown option.
    Scenario: a reviewer at a colleague's pull request writes under the instance's account, and --write-as is refused as unknown
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And the stub git forge serves pull requests to the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        And at the stub forge the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is the token of "porelo-reviewer"
        And the credentials hold the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "stub-forge-review" for the instance "stub-forge@{forge}/" of kind "token"
        And the credentials hold the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "stub-forge-git" for the instance "git@{forge}/" of kind "token"
        And a daemon of this scenario's own
        And the scenario's vault is open to its daemon
        Given a guarded project called "colleague" whose upstream is "{forge}/shop/app"
        And the stub forge has the pull request "{forge}/shop/app/pull/47", opened by "octocat"
        When a script runs "porelo task start as-colleague --agent stub --write-as review; echo exit $?"
        Then its output contains "exit 64"
        And its output contains "--write-as"
        And its output does not contain the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        When a script runs "porelo task list --json"
        Then its JSON answer has no entry in "tasks" whose "task" is "as-colleague"
        When a script runs "podman ps -a --format '{{.Names}}'"
        Then its output does not contain "as-colleague"
        Given in its next run the stub agent submits "submitted-comment.sarif.json"
        When the task "reviewer" is run by the stub agent with the rights "reply, openThreads" at "{forge}/shop/app/pull/47"
        Then it exits zero
        And the task "reviewer" holds 1 outgoing item
        When the owner account releases what the task "reviewer" holds
        Then the stub forge's write log for "{forge}/shop/app/pull/47" shows "comment"
        And every write in the stub forge's log for "{forge}/shop/app/pull/47" went out under "porelo-reviewer"
        And a script runs "porelo task remove {task} --force" about the task

    # What the task may write there could never be sent, so it is said at the start, not at the release.
    Scenario: a start that may comment is refused before anything is made while the person's record at the forge only reads
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And the stub git forge serves pull requests to the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        And the credentials hold the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "stub-forge-git" for the instance "git@{forge}/" of kind "token"
        And a daemon of this scenario's own
        And the scenario's vault is open to its daemon
        Given a guarded project called "readsalone" whose upstream is "{forge}/shop/app"
        And the stub forge has the pull request "{forge}/shop/app/pull/48", opened by "octocat"
        When a script runs:
            """
            forge=$(sed -n 's|^ *upstream: "*\(https://[^"]*\)/shop/app"*$|\1|p' ~/readsalone/project.yml)
            printf 'reads-alone' | porelo credentials declare --id stub-forge-review --instance "stub-forge@$forge/" \
                --holder PERSON --kind token --service review:read > /dev/null; echo "declare exit $?"
            timeout 300 porelo task start onlyreads -p readsalone -r readsalone --place "$forge/shop/app/pull/48" --right openThreads \
                --agent stub --attach shell --detach --clearance deny --no-input 2>&1; echo "a start that may comment exit $?"
            { daemon_python; cat <<'PY'; } > ~/readsalone/.git/window.py
            import sys
            start = {"project": "readsalone", "repository": "readsalone", "place": {"pullRequest": sys.argv[1]}, "task": "onlyreads",
                     "agent": "stub"}
            can = daemon_ask("TaskControl/CanStart", {**start, "rights": ["reply"]})
            print("the window's check:", can.get("outcome"), (can.get("missingForgeCredential") or {}).get("need"))
            can = daemon_ask("TaskControl/CanStart", {**start, "rights": ["report"]})
            print("a task that only reads is not held up by it:", can.get("outcome") != "FORGE_CREDENTIAL_MISSING")
            PY
            python3 -I ~/readsalone/.git/window.py "$forge/shop/app/pull/48"
            podman container exists porelo-readsalone_onlyreads && echo "a container exists" || echo "nothing was started"
            """
        Then its output contains "declare exit 0"
        And its output contains "a start that may comment exit 69"
        And its output contains "the window's check: FORGE_CREDENTIAL_MISSING REVIEW"
        And its output contains "a task that only reads is not held up by it: True"
        And its output contains "nothing was started"

    # Comments wait only toward a pull request of a guarded project: in an online project the stub forge has the comment at once.
    Scenario: an author answers a forge account on its own pull request, under the account that opened it
        Given the suite runs as an unprivileged user
        And the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And the stub git forge serves pull requests to the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        And at the stub forge the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is the token of "porelo-author"
        And the credentials hold the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "stub-forge-review" for the instance "stub-forge@{forge}/" of kind "token"
        And the credentials hold the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "stub-forge-git" for the instance "git@{forge}/" of kind "token"
        And a daemon of this scenario's own
        And the scenario's vault is open to its daemon
        And the credentials hold the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "forge-token" for the instance "stub-forge@https://forge.example/" of kind "token"
        Given an online project called "authored" pushing to "{forge}/shop/app" on the stub git forge, whose project file also says:
            """
            builds:
              adapter: "stub-forge"
              address: https://forge.example/
              credential: "forge-token"
            """
        When a certified task is started in "authored" for the stub agent and left running
        And a script runs about the task:
            """
            podman exec --user agent {task} sh -c 'cd /workspace && echo answered >> README.md && git add README.md && git -c user.email=agent@localhost -c user.name=agent commit -qm "acceptance: work for a pull request" && timeout 30 git push -q porelo HEAD:"$PORELO_TASK_REF"'
            """
        Then it exits zero
        Given the stub forge has the pull request "{forge}/shop/app/pull/45" from the task's branch in "authored", opened by "porelo-author"
        When the forge account "hubot" comments on "{forge}/shop/app/pull/45": "Does the README need this line?"
        And in its next run the stub agent replies to every open thread it is given
        And the task is run by the stub agent at "{forge}/shop/app/pull/45"
        Then it exits zero
        And the task was given the whole conversation
        # In an online project a certified task's reply goes to the forge at once, and nothing is held.
        And the stub forge's write log for "{forge}/shop/app/pull/45" shows "reply"
        And the task holds 0 outgoing items
        And every write in the stub forge's log for "{forge}/shop/app/pull/45" went out under "porelo-author"
        And the task's container environment does not contain the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        And no file in the task's container holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        And no log the task left contains the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        And a script runs "porelo task remove {task} --force" about the task

    # The pull request's own task is gone; the new one works on its branch and opens none of its own.
    Scenario: a task goes on in an open pull request, and what it pushes lands on that pull request's branch
        Given the suite runs as an unprivileged user
        And the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And the stub git forge serves pull requests to the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        And at the stub forge the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is the token of "porelo-author"
        And the credentials hold the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "stub-forge-review" for the instance "stub-forge@{forge}/" of kind "token"
        And the credentials hold the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "stub-forge-git" for the instance "git@{forge}/" of kind "token"
        And a daemon of this scenario's own
        And the scenario's vault is open to its daemon
        And the credentials hold the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "forge-token" for the instance "stub-forge@https://forge.example/" of kind "token"
        Given an online project called "continued" pushing to "{forge}/shop/app" on the stub git forge, whose project file also says:
            """
            builds:
              adapter: "stub-forge"
              address: https://forge.example/
              credential: "forge-token"
            """
        When a task called "first" is started in "continued" through the daemon for the stub agent and left running
        And the task "first" pushes a change to its gate
        Given the stub forge has the pull request "{forge}/shop/app/pull/49" from the task's branch in "continued", opened by "porelo-author"
        When a script runs "porelo task remove {task} --force" about the task
        Then it exits zero
        When a task called "second" is started in "continued" through the daemon for the stub agent to go on in "{forge}/shop/app/pull/49" and left running
        Then its output has a line matching '.*"baseSource" *: *"PULL_REQUEST".*'
        When a script runs "podman exec --user agent {task} git -C /workspace log -1 --format=%s" about the task
        Then its output contains "acceptance: the change of first"
        When the task "second" pushes a change to its gate
        And a script runs:
            """
            cd ~/continued/.git/upstream.git
            git for-each-ref --format='branch %(refname:short)' refs/heads
            git log --format='first-parent %s' --first-parent -2 porelo/first
            calls="${XDG_DATA_HOME:-$HOME/.local/share}/porelo/adapters/stub-forge/forge-calls.jsonl"
            if [ -e "$calls" ] && grep -q OpenPullRequest "$calls"; then echo "a pull request was opened"; fi
            """
        Then its output contains "branch porelo/first"
        And its output contains "first-parent acceptance: the change of second"
        And its output contains "first-parent acceptance: the change of first"
        And its output does not contain "branch porelo/second"
        And its output does not contain "a pull request was opened"
        And a script runs "porelo task remove {task} --force" about the task

    Scenario: what is open at a pull request of an online project is gone once the task's answer went out at once
        Given the suite runs as an unprivileged user
        And the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And the stub git forge serves pull requests to the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        And at the stub forge the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is the token of "porelo-author"
        And the credentials hold the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "stub-forge-review" for the instance "stub-forge@{forge}/" of kind "token"
        And the credentials hold the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "stub-forge-git" for the instance "git@{forge}/" of kind "token"
        And a daemon of this scenario's own
        And the scenario's vault is open to its daemon
        And the credentials hold the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "forge-token" for the instance "stub-forge@https://forge.example/" of kind "token"
        Given an online project called "opened" pushing to "{forge}/shop/app" on the stub git forge, whose project file also says:
            """
            builds:
              adapter: "stub-forge"
              address: https://forge.example/
              credential: "forge-token"
            """
        When a certified task is started in "opened" for the stub agent and left running
        And a script runs about the task:
            """
            podman exec --user agent {task} sh -c 'cd /workspace && echo open >> README.md && git add README.md && git -c user.email=agent@localhost -c user.name=agent commit -qm "acceptance: work with an open thread" && timeout 30 git push -q porelo HEAD:"$PORELO_TASK_REF"'
            """
        Then it exits zero
        Given the stub forge has the pull request "{forge}/shop/app/pull/46" from the task's branch in "opened", opened by "porelo-author"
        When the forge account "hubot" comments on "{forge}/shop/app/pull/46": "Is this line meant to stay?"
        And in its next run the stub agent replies to every open thread it is given
        And the task is run by the stub agent at "{forge}/shop/app/pull/46"
        Then it exits zero
        # In an online project the certified task's reply goes to the forge at once: nothing is held, nothing stays open.
        And the stub forge's write log for "{forge}/shop/app/pull/46" shows "reply"
        And the task holds 0 outgoing items
        When a script runs 'porelo review open --project opened --pull-request "$(cat "$HOME/porelo-stub-git-forge/origin")/shop/app/pull/46" --task opened --json'
        Then it exits zero
        And its output has a line matching '.*"points" *: *\[\].*'
        And its output has a line matching '.*"held" *: *0\b.*'
        When the stub forge answers "{forge}/shop/app/pull/46" as merged
        And a script runs 'porelo review open --project opened --pull-request "$(cat "$HOME/porelo-stub-git-forge/origin")/shop/app/pull/46" --task opened --json'
        Then it exits zero
        And its output has a line matching '.*"decision" *: *"MERGED".*'
        And the task's container environment does not contain the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        And no file in the task's container holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        And no log the task left contains the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        And a script runs "porelo task remove {task} --force" about the task
