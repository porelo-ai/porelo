@slow
Feature: A directory of the host in a task

    A person can have one directory of the host mounted into a task, writable, at /porelo/exchange. Both sides work on
    each other's files there, whoever made them, and still do once the task was stopped and started again. The
    task's removal takes back what Porelo changed for it and leaves every file.

    Scenario: both sides change each other's files, also after a stop, and the removal leaves them
        Given the suite runs as an unprivileged user
        And the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a project called "exchanging" of class "guarded" with a file in it
        And a daemon of this scenario's own
        And the scenario's vault is open to its daemon
        When a script runs:
            """
            cd /var/tmp && mkdir -p porelo-acceptance-exchange && cd porelo-acceptance-exchange || exit 1
            rm -f by-person by-task by-task-again
            chmod 700 . && echo "the person's own, made before" > before
            """
        And a task called "both" is started in "exchanging" through the daemon for the stub agent and left running, its request also saying:
            """
            {"hostDirectory": "/var/tmp/porelo-acceptance-exchange", "hostDirectoryAccepted": true}
            """
        And a script runs:
            """
            cd /var/tmp/porelo-acceptance-exchange && echo "from the person" > by-person && echo "person wrote: $?"
            """
        Then its output contains "person wrote: 0"
        When the task's container runs:
            """
            cd /porelo/exchange
            cat by-person && echo "changed by the task" >> by-person && echo "task changed: $?"
            echo "from the task" > by-task && echo "task wrote: $?"
            """
        Then its output contains "from the person"
        And its output contains "task changed: 0"
        And its output contains "task wrote: 0"
        When a script runs about the task:
            """
            cd /var/tmp/porelo-acceptance-exchange
            tail -1 by-person
            cat by-task && echo "changed by the person" >> by-task && echo "person changed: $?"
            porelo task stop {task} > /dev/null; echo "stop exit $?"
            porelo task start {task} --detach --json > /dev/null; echo "start exit $?"
            """
        Then its output contains "changed by the task"
        And its output contains "from the task"
        And its output contains "person changed: 0"
        And its output contains "stop exit 0"
        And its output contains "start exit 0"
        When the task's container runs:
            """
            cd /porelo/exchange
            tail -1 by-task
            rm by-person && echo "task deleted: $?"
            echo "after the new start" > by-task-again && echo "task wrote again: $?"
            """
        Then its output contains "changed by the person"
        And its output contains "task deleted: 0"
        And its output contains "task wrote again: 0"
        When a script runs about the task:
            """
            cd /var/tmp/porelo-acceptance-exchange
            lists() { python3 -c 'import os; print("lists:", sorted(a for a in os.listxattr(".") if "posix_acl" in a))'; }
            test -e by-person || echo "the task's deletion is seen"
            rm by-task && echo "person deleted: $?"
            lists
            porelo task remove {task} --force > /dev/null; echo "remove exit $?"
            lists | sed 's/^/afterwards /'
            stat -c 'mode %a' .
            cat before by-task-again
            """
        Then its output contains "the task's deletion is seen"
        And its output contains "person deleted: 0"
        And its output contains "lists: ['system.posix_acl_access', 'system.posix_acl_default']"
        And its output contains "remove exit 0"
        And its output contains "afterwards lists: []"
        And its output contains "mode 700"
        And its output contains "the person's own, made before"
        And its output contains "after the new start"
        When a script runs:
            """
            cd /var/tmp && rm -f porelo-acceptance-exchange/before porelo-acceptance-exchange/by-task-again
            rmdir porelo-acceptance-exchange; echo "cleared: $?"
            """
        Then its output contains "cleared: 0"
