@slow
Feature: A task's life stands in the account's event log

    The log says when a task was made, when its run began and ended, and when it was stopped and removed. Its lines
    outlive the task, and the user's journal vouches for them.

    Scenario: a task that ran, was stopped and removed leaves its lines in order, and the log verifies
        Given the suite runs as an unprivileged user
        And the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a project called "lifelog" of class "guarded" with a file in it
        When a script runs:
            """
            # The account's log outlives every scenario: only what this one adds is read.
            log="${XDG_STATE_HOME:-$HOME/.local/state}/porelo/events.jsonl"
            before=$(cat "$log" 2>/dev/null | wc -l)
            porelo task start logged --project lifelog --repository lifelog --agent stub --clearance deny \
                --prompt "say hello and stop" >/dev/null 2>&1
            porelo task stop porelo-lifelog_logged >/dev/null 2>&1; echo "stop exit $?"
            porelo task remove porelo-lifelog_logged --force >/dev/null 2>&1; echo "remove exit $?"
            porelo events | tail -n +$((before + 1)) | awk '$4 == "porelo-lifelog_logged" && $2 ~ /^(task|run)-/ { print $2 }' \
                | paste -sd ' ' | sed 's/^/lines: /'
            # A failed check shows the log's end and what the journal holds of it: the machine is gone afterwards.
            porelo events --verify > ~/verified.txt || {
                tail -n 40 "${XDG_STATE_HOME:-$HOME/.local/state}/porelo/events.jsonl"
                journalctl --user --no-pager -o short-iso-precise SYSLOG_IDENTIFIER=porelo-events | tail -n 40
            }
            sed 's/^/the log /' ~/verified.txt; rm -f ~/verified.txt
            """
        Then its output contains "stop exit 0"
        And its output contains "remove exit 0"
        And its output contains "lines: task-created run-started run-ended run-numbers task-stopped task-removed"
        And its output contains "the log holds"
