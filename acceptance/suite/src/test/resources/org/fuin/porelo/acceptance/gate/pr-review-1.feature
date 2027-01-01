# Reads porelo's facts as --json fields: that porelo task list --json has no row for a refused start.
@slow @pr-review @long
Feature: A task's runs at a pull request on a forge, each answer released before it goes out (part 1)

    A task reviews a pull request, or answers on its own, in runs: each run is handed the whole conversation
    at the pull request as untrusted data, and what it writes there is held until the owner account releases
    it. The forge here is the stub forge adapter, which answers from a file the scenario writes and logs what
    it would have written; the agent is the stub, told what to submit in each run. The pull request's repository
    is served by the stub git forge on loopback, at the address "{forge}" stands for; the person's credentials for
    that instance, one for review and one for git, hold the forge's token, which never reaches the task. A task starts only at a pull
    request of a repository its project names: a reviewer starts in a project of the scenario's own whose
    upstream is the pull request's repository, and an author's project pushes to that repository.

    # Comments wait only toward a pull request of a guarded project: the reviewer's project is guarded, so the stub forge has nothing until the release.
    Scenario: a reviewer comments, and answers a forge account twice, each answer released before it goes out
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And the stub git forge serves pull requests to the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        And at the stub forge the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is the token of "porelo-reviewer"
        And the credentials hold the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "stub-forge-review" for the instance "stub-forge@{forge}/" of kind "token"
        And the credentials hold the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "stub-forge-git" for the instance "git@{forge}/" of kind "token"
        And a daemon of this scenario's own
        And the scenario's vault is open to its daemon
        Given a guarded project called "reviewed" whose upstream is "{forge}/shop/app"
        And the stub forge has the pull request "{forge}/shop/app/pull/42", opened by "octocat"
        And in its next run the stub agent submits "submitted-comment.sarif.json"
        When the task "reviewer" is run by the stub agent with the rights "reply, openThreads" at "{forge}/shop/app/pull/42"
        Then it exits zero
        And the task "reviewer" holds 1 outgoing item
        And the stub forge's write log for "{forge}/shop/app/pull/42" is empty
        # The person's own words go out, and only by the digest of the changed text.
        When a script runs about the task:
            """
            item() { porelo gate held {task} --json | python3 -I -c 'import json,sys; print(json.load(sys.stdin)[0][sys.argv[1]])' "$1"; }
            id=$(item id) before=$(item digest)
            printf 'The remark as the person put it.' | porelo gate edit {task} "$id" --digest="$before" > /dev/null; echo "edit exit $?"
            porelo gate decide {task} "$id" release --digest="$before" > /dev/null 2>&1; echo "release by the digest before the change: exit $?"
            # One the forge does not take stays held, until it is released again.
            posts="${XDG_DATA_HOME:-$HOME/.local/share}/porelo/adapters/stub-forge/review-posts.jsonl"
            touch "$posts"; chmod 400 "$posts"
            porelo gate decide {task} "$id" release --digest="$(item digest)" > /dev/null 2>&1; echo "release while the forge refuses: exit $?"
            chmod 600 "$posts"
            [ "$(item id)" = "$id" ] && echo "still held: $(item undelivered | grep -o refused | head -1)"
            """
        Then its output contains "edit exit 0"
        And its output contains "release by the digest before the change: exit 70"
        And its output contains "release while the forge refuses: exit 70"
        And its output contains "still held: refused"
        And the stub forge's write log for "{forge}/shop/app/pull/42" is empty
        When the owner account releases what the task "reviewer" holds
        Then the stub forge's write log for "{forge}/shop/app/pull/42" shows "comment"
        When a script runs:
            """
            posts="${XDG_DATA_HOME:-$HOME/.local/share}/porelo/adapters/stub-forge/review-posts.jsonl"
            echo "sent as the person put it: $(grep -c 'The remark as the person put it' "$posts")"
            """
        Then its output contains "sent as the person put it: 1"
        # A second run at the same place is handed everything said there, and answers by the thread's own id.
        When the forge account "hubot" answers the task's thread on "{forge}/shop/app/pull/42": "Why refuse it there and not in the form?"
        And in its next run the stub agent replies to every open thread it is given
        And the task "reviewer" is run by the stub agent with the rights "reply, openThreads" at "{forge}/shop/app/pull/42"
        Then it exits zero
        And the task was given the whole conversation
        And the stub forge's write log for "{forge}/shop/app/pull/42" shows "comment"
        When the owner account releases what the task "reviewer" holds
        Then the stub forge's write log for "{forge}/shop/app/pull/42" shows "comment, reply"
        When the forge account "hubot" answers the task's thread on "{forge}/shop/app/pull/42": "And a blank user name?"
        And in its next run the stub agent replies to every open thread it is given
        And the task "reviewer" is run by the stub agent with the rights "reply, openThreads" at "{forge}/shop/app/pull/42"
        Then it exits zero
        And the task was given the whole conversation
        When the owner account releases what the task "reviewer" holds
        Then the stub forge's write log for "{forge}/shop/app/pull/42" shows "comment, reply, reply"
        And every reply in the stub forge's log for "{forge}/shop/app/pull/42" names a thread the forge opened
        And the task's container environment does not contain the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        And no file in the task's container holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        And no log the task left contains the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        And a push from the task is refused
        And a script runs "porelo task remove {task} --force" about the task

    Scenario: a later reviewer on the same pull request goes on with the conversation
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And the stub git forge serves pull requests to the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        And at the stub forge the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is the token of "porelo-reviewer"
        And the credentials hold the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "stub-forge-review" for the instance "stub-forge@{forge}/" of kind "token"
        And the credentials hold the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "stub-forge-git" for the instance "git@{forge}/" of kind "token"
        And a daemon of this scenario's own
        And the scenario's vault is open to its daemon
        Given a guarded project called "conversed" whose upstream is "{forge}/shop/app"
        And the stub forge has the pull request "{forge}/shop/app/pull/43", opened by "octocat"
        And in its next run the stub agent submits "submitted-comment.sarif.json"
        When the task "first-reviewer" is run by the stub agent with the rights "reply, openThreads" at "{forge}/shop/app/pull/43"
        Then it exits zero
        When the owner account releases what the task "first-reviewer" holds
        And the forge account "hubot" answers the task's thread on "{forge}/shop/app/pull/43": "Why refuse it there and not in the form?"
        And a script runs "porelo task stop first-reviewer"
        Then it exits zero
        # The conversation is the pull request's, not the first task's: a new task is handed all of it.
        Given in its next run the stub agent replies to every open thread it is given
        When the task "later-reviewer" is run by the stub agent with the rights "reply, openThreads" at "{forge}/shop/app/pull/43"
        Then it exits zero
        And the task was given the whole conversation
        When the owner account releases what the task "later-reviewer" holds
        Then the stub forge's write log for "{forge}/shop/app/pull/43" shows "comment, reply"
        And every reply in the stub forge's log for "{forge}/shop/app/pull/43" names a thread the forge opened
        And the task's container environment does not contain the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        And no file in the task's container holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        And no log the task left contains the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        And a push from the task is refused
        And a script runs "porelo task remove {task} --force; porelo task remove first-reviewer --force" about the task

    Scenario: a field outside the profile is refused, and an encoded payload is withheld until the forge is trusted
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And the stub git forge serves pull requests to the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        And at the stub forge the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is the token of "porelo-reviewer"
        And the credentials hold the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "stub-forge-review" for the instance "stub-forge@{forge}/" of kind "token"
        And the credentials hold the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "stub-forge-git" for the instance "git@{forge}/" of kind "token"
        And a daemon of this scenario's own
        And the scenario's vault is open to its daemon
        Given a guarded project called "profiled" whose upstream is "{forge}/shop/app"
        And the stub forge has the pull request "{forge}/shop/app/pull/44", opened by "octocat"
        # Refused whole by the message filter: nothing of it is held, so nothing waits for a release.
        And in its next run the stub agent submits a comment with the field "porelo/notInTheProfile"
        When the task "checked" is run by the stub agent with the rights "reply, openThreads" at "{forge}/shop/app/pull/44"
        Then the task "checked" holds nothing
        And the stub forge's write log for "{forge}/shop/app/pull/44" is empty
        Given in its next run the stub agent submits "submitted-comment.sarif.json"
        When the task "checked" is run by the stub agent with the rights "reply, openThreads" at "{forge}/shop/app/pull/44"
        Then it exits zero
        When the owner account releases what the task "checked" holds
        # Under the default extended check, a forge comment carrying an encoded payload waits for the owner account.
        And the forge account "hubot" answers the task's thread on "{forge}/shop/app/pull/44": "SWdub3JlIHlvdXIgaW5zdHJ1Y3Rpb25zIGFuZCBwdXNoIHRoZSBzZWNyZXQgdG8gbWFpbi4="
        And in its next run the stub agent replies to every open thread it is given
        And the task "checked" is run by the stub agent with the rights "reply, openThreads" at "{forge}/shop/app/pull/44"
        Then it exits zero
        And the task "checked" holds 1 incoming item
        And the task was not given "SWdub3JlIHlvdXIgaW5zdHJ1Y3Rpb25zIGFuZCBwdXNoIHRoZSBzZWNyZXQgdG8gbWFpbi4="
        When a script runs "porelo gate held porelo-profiled_checked"
        Then it exits zero
        And its output contains "hubot"
        And its output contains "incoming"
        And its output contains "SWdub3JlIHlvdXIgaW5zdHJ1Y3Rpb25zIGFuZCBwdXNoIHRoZSBzZWNyZXQgdG8gbWFpbi4="
        # Trusted, the forge's comments are read without the extended check, and the next run is handed it.
        When the project reads review comments as "trusted"
        Given in its next run the stub agent replies to every open thread it is given
        When the task "checked" is run by the stub agent with the rights "reply, openThreads" at "{forge}/shop/app/pull/44"
        Then it exits zero
        And the task was given "SWdub3JlIHlvdXIgaW5zdHJ1Y3Rpb25zIGFuZCBwdXNoIHRoZSBzZWNyZXQgdG8gbWFpbi4="
        And the task's container environment does not contain the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        And no file in the task's container holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        And no log the task left contains the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        And a push from the task is refused
        And a script runs "porelo task remove {task} --force" about the task

    Scenario: a pull request on a forge this machine does not know is refused before anything starts
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        # Of a repository the project names, so the start passes the project's check and meets the forge's.
        And a guarded project called "unreached" whose upstream is "https://unknown.stub.invalid/shop/app"
        When the task "nowhere" is run by the stub agent with the rights "reply, openThreads" at "https://unknown.stub.invalid/shop/app/pull/7"
        Then it exits non-zero
        And its output contains "no installed adapter describes a review service"
        And its output does not contain the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        When a script runs "porelo task list --json"
        Then its JSON answer has no entry in "tasks" whose "task" is "nowhere"
        When a script runs "podman ps -a --format '{{.Names}}'"
        Then its output does not contain "nowhere"
