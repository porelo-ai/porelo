# Reads porelo's printed form: that the task list says nothing of telemetry.
@slow
Feature: One trace of a command, of porelod and of the programs both ran

    With nothing configured, Porelo sends its traces to a collector on port 4318 of this machine as long as one
    answers. The scenario starts a stand-in there and names the trace itself, since the port is the whole machine's:
    another account's Porelo may send to it too.

    'porelo task list' reads the tasks itself. With --watch it has porelod send them, so that one shows porelod's part;
    the end of porelod's unit ends the open list, and only then are the spans of both over. A usage limit record that
    does not read makes porelod write a log line, which names the record's file and is sent without it.

    Scenario: the command, porelod's operation, their programs and a log line are one trace, and no name leaves
        Given a stand-in telemetry collector
        And a daemon of this scenario's own
        When a script runs:
            """
            set -u
            unset OTEL_EXPORTER_OTLP_ENDPOINT OTEL_SDK_DISABLED
            # This daemon's own lines: the unit's journal holds those of an earlier run too.
            run=$(systemctl --user show -p InvocationID --value porelo-acceptance-porelod)
            said() { journalctl --user "_SYSTEMD_INVOCATION_ID=$run" --no-pager; }
            limits="${XDG_STATE_HOME:-$HOME/.local/state}/porelo/usage-limits"
            record="$limits/marker-planted-record.json"
            trap 'rm -f "$record"' EXIT
            TRACEPARENT="00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01" \
                porelo task list --project marker-planted-project || exit 1
            mkdir -p -m 0700 "$limits"
            echo "marker-planted-text" > "$record"
            TRACEPARENT="00-1bf7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01" \
                timeout 120 porelo task list --watch --project marker-planted-project &
            for i in $(seq 60); do
                said | grep -q marker-planted-record && break
                sleep 1
            done
            said | grep -F marker-planted-record || exit 2
            systemctl --user stop porelo-acceptance-porelod || exit 3
            wait $!
            echo "the open list ended with $?"
            """
        Then it exits zero
        And within 30 seconds the collector has the span "task list" of "porelo" in the trace "0af7651916cd43dd8448eb211c80319c"
        And within 30 seconds the collector has the span "podman ps" of "porelo" under "task list" of "porelo" in the trace "0af7651916cd43dd8448eb211c80319c"
        And within 30 seconds the collector has the span "TaskControl/Watch" of "porelod" under "task list" of "porelo" in the trace "1bf7651916cd43dd8448eb211c80319c"
        And within 30 seconds the collector has the span "podman ps" of "porelod" under "TaskControl/Watch" of "porelod" in the trace "1bf7651916cd43dd8448eb211c80319c"
        And within 30 seconds the collector has the line "a hold or limit record cannot be read" of "porelod" under "TaskControl/Watch" of "porelod" in the trace "1bf7651916cd43dd8448eb211c80319c"
        And nothing the collector received holds "marker-planted"
        When the stand-in collector is stopped
        And a script runs:
            """
            unset OTEL_EXPORTER_OTLP_ENDPOINT OTEL_SDK_DISABLED
            said=$(porelo task list 2>&1) || exit 1
            ! printf '%s\n' "$said" | grep -i telemetry
            """
        Then it exits zero
