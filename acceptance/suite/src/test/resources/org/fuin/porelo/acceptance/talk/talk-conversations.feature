@long
Feature: The tasks of a conversation talk to each other, and to nobody else

    A start names the conversation its task takes part in. The tasks of one conversation reach each other by name; a
    task of the same project outside it reaches none of them and sees nothing of what they say. The transport here keeps
    each conversation in a directory of its own, and lets a sender or a reader into the one its secret names.

    @slow
    Scenario: two tasks of one conversation reach each other, and a third task of the project sees nothing
        Given the suite runs as an unprivileged user
        And the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a message transport "rooms" that keeps conversations is installed
        And a project called "plans" of class "guarded" with a file in it
        And a daemon of this scenario's own
        And the scenario's vault is open to its daemon
        When a certified task called "outsider" is started in "plans" for the stub agent in the conversation "plan-two" and left running
        And a certified task called "reader" is started in "plans" for the stub agent in the conversation "plan-one" and left running
        And a certified task called "writer" is started in "plans" for the stub agent in the conversation "plan-one" and left running
        # The daemon writes a task's card again once another joined, so the name comes a moment later.
        Then within 120 seconds this script about the task exits zero:
            """
            podman exec --user agent {task} cat /run/porelo/mail/agent-card.json | grep -q reader
            """
        When a script runs "podman exec --user agent {task} cat /run/porelo/mail/agent-card.json" about the task
        Then its output contains "reader"
        And its output does not contain "outsider"
        When the task's agent hands its mailbox a message to "reader" saying "the interface is settled"
        And a script runs "porelo talk pass {task}" about the task
        Then within 120 seconds this script exits zero:
            """
            porelo talk pass porelo-plans_reader > /dev/null 2>&1
            podman exec --user agent porelo-plans_reader sh -c 'cat /run/porelo/mail/inbox/new/* /run/porelo/mail/inbox/cur/* 2>/dev/null' | grep -q 'the interface is settled'
            """
        # Addressed by name, the other conversation's task is nobody the writer knows: nothing carries it there.
        When the task's agent hands its mailbox a message to "outsider" saying "this stays in its plan"
        And a script runs "porelo talk pass {task}; porelo talk pass porelo-plans_outsider" about the task
        And a script runs:
            """
            podman exec --user agent porelo-plans_outsider sh -c 'cat /run/porelo/mail/inbox/new/* /run/porelo/mail/inbox/cur/* 2>/dev/null'
            echo read
            """
        Then its output contains "read"
        And its output does not contain "the interface is settled"
        And its output does not contain "this stays in its plan"
        When a script runs "for t in outsider reader writer; do porelo task remove porelo-plans_$t --force; done"
        Then it exits zero

    @slow
    Scenario: removing the last task of a conversation closes its room, and its name is not taken again
        Given the suite runs as an unprivileged user
        And the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a message transport "rooms" that keeps conversations is installed
        And a project called "plans" of class "guarded" with a file in it
        And a daemon of this scenario's own
        And the scenario's vault is open to its daemon
        When a certified task called "reader" is started in "plans" for the stub agent in the conversation "plan-ended" and left running
        And a certified task called "writer" is started in "plans" for the stub agent in the conversation "plan-ended" and left running
        # The first removal leaves the writer in the room: it stays open.
        And a script runs "porelo task remove porelo-plans_reader --force && test ! -e ${XDG_DATA_HOME:-$HOME/.local/share}/porelo/adapters/rooms/rooms/plans+plan-ended/closed"
        Then it exits zero
        When a script runs "porelo task remove porelo-plans_writer --force && test -e ${XDG_DATA_HOME:-$HOME/.local/share}/porelo/adapters/rooms/rooms/plans+plan-ended/closed && echo closed"
        Then it exits zero
        And its output contains "closed"
        When a script runs "timeout 900 porelo task start late --project plans --repository plans --conversation plan-ended --agent stub --detach --clearance deny"
        Then it exits non-zero
        And its output contains "plan-ended"
        And its output contains "has ended"
        # The refused start leaves nothing to finish: no task of its name, and no unfinished start
        # holds the project.
        When a script runs "porelo task remove porelo-plans_late --force"
        Then it exits zero
        And its output contains "No task porelo-plans_late; nothing to remove."

    @slow
    Scenario: a start in the built-in project takes part in the conversation it names
        Given the suite runs as an unprivileged user
        And the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a message transport "rooms" that keeps conversations is installed
        And a daemon of this scenario's own
        And the scenario's vault is open to its daemon
        # A repository of its own: Default keeps what other work added, and then a start has to name one.
        When a script runs:
            """
            set -eu
            base=~/conversing-default
            porelo project default remove conversing > /dev/null 2>&1 || true
            rm -rf "$base"
            git init -q --bare --initial-branch=main "$base/conversing.git"
            git init -q --initial-branch=main "$base/seed"
            git -C "$base/seed" -c user.name=T -c user.email=t@example.org commit -q --allow-empty -m 'first'
            git -C "$base/seed" push -q "$base/conversing.git" HEAD:main
            porelo project default add "$base/conversing.git" --name conversing
            timeout 900 porelo task start chatting --project default --repository conversing --conversation plan-one --agent stub --detach --clearance deny
            """
        Then it exits zero
        When a script runs "ls ${XDG_DATA_HOME:-$HOME/.local/share}/porelo/adapters/rooms/rooms"
        Then its output contains "default+plan-one"
        When a script runs "porelo task remove porelo-default_chatting --force && porelo project default remove conversing && rm -rf ~/conversing-default"
        Then it exits zero

    @slow @offline-task
    Scenario: a start in an offline project goes on without a chat and says so
        Given the suite runs as an unprivileged user
        And the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a message transport "rooms" that keeps conversations is installed
        And a project called "quiet" of class "offline" with a file in it
        When a script runs "timeout 900 porelo task start alone --project quiet --repository quiet --conversation plan-one --agent stub --attach shell --detach --clearance deny"
        Then it exits zero
        And its output contains "no chat"
        When a script runs "test ! -e ${XDG_DATA_HOME:-$HOME/.local/share}/porelo/adapters/rooms/rooms/quiet+plan-one && porelo task remove porelo-quiet_alone --force"
        Then it exits zero
