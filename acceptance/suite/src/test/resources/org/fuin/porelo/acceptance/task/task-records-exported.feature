# Reads porelo's printed form: the export's status and the status page's export line.
@slow
Feature: A task's records reach a collector the person named

    The lines of the event log about a task's life and its numbers go to the stand-in collector, for the one project
    named with it. The prompt, what a program in the task printed and the credential are markers, and nothing the
    collector received may hold one. Each ended run is also one span in the trace its records name, and what the runs used
    are running totals. The collector is then stopped while a task runs, and porelod is started anew before it is back:
    no span is missing or there twice, and the totals are right.

    Background:
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a project called "exported" of class "guarded" with a file in it
        And a project called "kept" of class "guarded" with a file in it
        And a stand-in telemetry collector on a port of this account's own
        And a daemon of this scenario's own

    Scenario: the records of the named project arrive once each, also after the collector and porelod were away
        Given the task records of the project "exported" go to the stand-in collector
        When a script runs:
            """
            run() {
                porelo task start "$2" --project "$1" --repository "$1" --agent stub --clearance deny \
                    --prompt "stub sleeps 5
            marker-planted-prompt" >/dev/null 2>&1 &
                start=$!
                # As long as the start runs: it builds the project's image before there is a container.
                while kill -0 "$start" 2>/dev/null; do
                    podman exec --user agent "porelo-$1_$2" sh -c 'echo marker-planted-output' 2>/dev/null && break
                    sleep 0.5
                done
                wait "$start"; echo "started $1 $2: $?"
                porelo task remove "porelo-$1_$2" --force >/dev/null 2>&1; echo "removed $1 $2: $?"
            }
            run kept other
            run exported first
            """
        Then its output contains "marker-planted-output"
        And its output contains "removed kept other: 0"
        And its output contains "removed exported first: 0"
        And within 30 seconds the collector has the records "task-created run-started run-ended run-numbers task-removed" of the task "porelo-exported_first"
        And within 30 seconds the collector has one span for each of the 1 runs of the task "porelo-exported_first"
        And within 30 seconds the metric "porelo.task.runs" of the project "exported" is 1
        And the collector has no record of the task "porelo-kept_other"
        And within 0 seconds the metric "porelo.task.runs" of the project "kept" is 0
        When the stand-in collector is stopped
        And a script runs:
            """
            porelo task start second --project exported --repository exported --agent stub --clearance deny \
                --prompt "marker-planted-prompt" >/dev/null 2>&1
            sleep 12
            porelo task status porelo-exported_second | grep '^export'
            porelo telemetry export status
            # A failed check shows the log's end and what the journal holds of it: the machine is gone afterwards.
            porelo events --verify > ~/verified.txt || {
                tail -n 40 "${XDG_STATE_HOME:-$HOME/.local/state}/porelo/events.jsonl"
                journalctl --user --no-pager -o short-iso-precise SYSLOG_IDENTIFIER=porelo-events | tail -n 40
            }
            sed 's/^/the log /' ~/verified.txt; rm -f ~/verified.txt
            """
        Then its output contains "4 lines wait to be sent since"
        And its output contains "4 wait from line"
        And its output contains "no answer no connection"
        And its output contains "the log holds"
        When the daemon's unit is stopped
        And the daemon is started again
        And the stand-in collector is started again
        Then within 90 seconds the collector has the records "task-created run-started run-ended run-numbers" of the task "porelo-exported_second"
        And within 1 seconds the collector has the records "task-created run-started run-ended run-numbers task-removed" of the task "porelo-exported_first"
        And within 90 seconds the collector has one span for each of the 1 runs of the task "porelo-exported_second"
        And within 1 seconds the collector has one span for each of the 1 runs of the task "porelo-exported_first"
        And within 90 seconds the metric "porelo.task.runs" of the project "exported" is 2
        And nothing the collector received holds "marker-planted"
        And nothing the collector received holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        When a script runs:
            """
            porelo telemetry export status
            porelo task remove porelo-exported_second --force >/dev/null 2>&1
            """
        Then its output contains "nothing waits"
