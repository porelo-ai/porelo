@slow
Feature: A task that ends by itself needs no open terminal

    With --end-when-settled porelod ends a task once its agent has ended and nothing of it is held or waiting: stopped
    and kept, or removed with --rm. The terminal that started it may be closed long before that.

    Background:
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a project called "settling" of class "guarded" with a file in it
        And a daemon of this scenario's own

    Scenario Outline: a task whose terminal was closed while its agent worked is <end> once the agent has ended
        Given a script runs "porelo task remove porelo-settling_<task> --force"
        And a terminal on the machine
        When I run "porelo task start <task> --project settling --repository settling --agent stub --clearance deny --end-when-settled <option> -P 'stub sleeps 60'"
        And a script runs:
            """
            # The first start builds the image.
            for i in $(seq 300); do
                podman top porelo-settling_<task> args 2>/dev/null | grep -q 'sleep 60' && { echo "its agent works"; break; }
                sleep 2
            done
            """
        Then its output contains "its agent works"
        When I log off
        And a script runs:
            """
            c=porelo-settling_<task>
            for i in $(seq 15); do pgrep -f "[p]orelo task start <task>" >/dev/null || { echo "the start is gone"; break; }; sleep 1; done
            podman top "$c" args 2>/dev/null | grep -q 'sleep 60' && echo "its agent goes on"
            for i in $(seq 90); do
                state=$(podman ps -a --filter "name=^$c\$" --format '{{.State}}')
                [ "$state" = running ] || break
                sleep 2
            done
            # Longer than a pass, so that what becomes of a stopped one is seen.
            sleep 15
            state=$(podman ps -a --filter "name=^$c\$" --format '{{.State}}')
            echo "then: ${state:-removed}"
            porelo task remove "$c" --force >/dev/null 2>&1
            true
            """
        Then its output contains "the start is gone"
        And its output contains "its agent goes on"
        And its output contains "then: <end>"

        Examples:
            | task    | option | end     |
            | kept    |        | exited  |
            | dropped | --rm   | removed |
