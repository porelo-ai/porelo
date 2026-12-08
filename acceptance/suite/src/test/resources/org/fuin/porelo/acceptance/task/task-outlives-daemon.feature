@slow
Feature: A task outlives the daemon that started it

    A task ends when something asks for that task to end - not when the daemon that started it is
    stopped, restarted or lost. The daemon is a unit whose control group systemd stops whole, and a task
    started through it had its monitor, its network, its resolver and its helpers there: stopping the
    daemon left the task Exited (143). Every one of them now runs in a scope of its own, and a record
    of each carries its start time, so removing the task reaps them.

    The daemon here is this scenario's own unit, so stopping it is what stopping porelod.service is; the
    account's daemon is started again afterwards.

    Background:
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a project called "outlived" of class "guarded" with a file in it
        And a daemon of this scenario's own

    Scenario: a task started through the daemon keeps running when the daemon is stopped, restarted or lost
        When a script runs:
            """
            printf '%s\0' '{"method":"org.fuin.porelo.Tasks1.Start","parameters":{"task":"outlives","project":"outlived","agent":"stub","repository":"outlived","clearance":"deny","keep":true}}' \
                | timeout 600 porelo daemon connect 2>/dev/null | tr '\0' '\n' | head -1 | grep -oE '"container":"[^"]*"'
            """
        Then its output contains '"container":"porelo-outlived_outlives"'
        # A test that fails if a task's process is ever found in the daemon's control group again.
        When a script runs:
            """
            c=porelo-outlived_outlives; state="${XDG_RUNTIME_DIR:-/run/user/$(id -u)}/porelo/$c"
            for pid in $(podman inspect --format '{{.State.ConmonPid}}' "$c") $(cut -d' ' -f1 "$state"/*.pid 2>/dev/null); do
                grep -q 'porelo-acceptance-porelod.service' "/proc/$pid/cgroup" 2>/dev/null && echo "in the daemon's group: $pid $(tr '\0' ' ' < /proc/$pid/cmdline)"
                grep -q '/porelo.slice/' "/proc/$pid/cgroup" 2>/dev/null && echo "in a scope of its own: $pid"
            done
            """
        Then its output contains "in a scope of its own"
        And its output does not contain "in the daemon's group"
        When the daemon's unit is stopped
        And a script runs:
            """
            c=porelo-outlived_outlives; state="${XDG_RUNTIME_DIR:-/run/user/$(id -u)}/porelo/$c"
            podman ps --filter "name=^$c\$" --format '{{.Status}}' | sed 's/^/container: /'
            for f in "$state"/*.pid; do kill -0 "$(cut -d' ' -f1 "$f")" 2>/dev/null && echo "alive: $(basename "$f" .pid)" || echo "gone: $(basename "$f" .pid)"; done
            podman exec --user agent "$c" sh -c 'cd /workspace && timeout 20 git ls-remote porelo >/dev/null' && echo "the gate answers"
            """
        Then its output contains "container: Up"
        And its output contains "alive: gate"
        And its output does not contain "gone:"
        And its output contains "the gate answers"
        When the daemon is started again
        And the daemon crashes and systemd restarts it
        And a script runs:
            """
            c=porelo-outlived_outlives
            podman ps --filter "name=^$c\$" --format '{{.Status}}' | sed 's/^/container: /'
            podman exec --user agent "$c" sh -c 'cd /workspace && timeout 20 git ls-remote porelo >/dev/null' && echo "the gate answers"
            """
        Then its output contains "container: Up"
        And its output contains "the gate answers"
        # A task's scopes end when the task ends: nothing of it outlives its removal.
        When a script runs:
            """
            # Put together here, so this script's own command line does not match what it looks for.
            p=outlived; c="porelo-${p}_outlives"
            porelo task remove "$c" --force >/dev/null 2>&1
            sleep 2
            systemctl --user list-units --type=scope --all --no-legend --plain | grep -F "porelo $c" | sed 's/^/left: /'
            pgrep -af "[s]okar-${p}_outlives" | sed 's/^/process left: /'
            true
            """
        Then its output does not contain "left:"

    Scenario: a run's end is recorded when the daemon that waited for it was restarted or its command was killed
        When a script runs:
            """
            # Records of an earlier run of this scenario are kept, so only what ends from now on counts.
            echo "since=$(date -u +%Y-%m-%dT%H:%M:%SZ)" > ~/outlived-runs.sh
            cat >> ~/outlived-runs.sh <<'SH'
            start() {
                # Asked in the background: the run waits in the daemon, and its connection ends with it.
                (printf '%s\0' '{"method":"org.fuin.porelo.Tasks1.Start","parameters":{"task":"'"$1"'","project":"outlived","agent":"stub","repository":"outlived","clearance":"deny","keep":true,"prompt":"stub sleeps '"$2"'"}}' \
                    | timeout 600 porelo daemon connect >/dev/null 2>&1 &)
            }
            # The client of the run, up once the agent was started.
            client() {
                for i in $(seq 120); do
                    pid=$(pgrep -f "[p]orelo-outlived_$1/run-exit-" | head -1)
                    [ -n "$pid" ] && { sleep 2; echo "$pid"; return; }
                    sleep 2
                done
            }
            # The record's end, waited for longer than a pass of the watch.
            end() {
                for i in $(seq 90); do
                    said=$(porelo task records --project outlived --since "$since" --json | python3 -c '
            import json, sys
            found = json.load(sys.stdin)
            rows = found["records"] if isinstance(found, dict) else found
            for row in rows:
                if row["task"] == "porelo-outlived_" + sys.argv[1] and row.get("endedAt"):
                    print(row["end"], row["toolCallsAsked"])' "$1")
                    [ -n "$said" ] && { echo "$1 ended: $said"; return; }
                    sleep 2
                done
                echo "$1 has no end"
            }
            SH
            . ~/outlived-runs.sh
            start before 30
            pid=$(client before)
            grep -q '/porelo.slice/' "/proc/$pid/cgroup" && echo "the client is in porelo.slice"
            grep -q 'porelo-acceptance-porelod.service' "/proc/$pid/cgroup" && echo "the client is in the daemon's group"
            true
            """
        Then its output contains "the client is in porelo.slice"
        And its output does not contain "the client is in the daemon's group"
        When the daemon's unit is stopped
        # The agent ends while no daemon is there.
        And a script runs "sleep 45"
        And the daemon is started again
        And a script runs:
            """
            . ~/outlived-runs.sh
            end before
            start after 60
            client after >/dev/null
            """
        Then its output contains "before ended: done CANNOT_SAY"
        # The agent ends after the daemon is up again.
        When the daemon crashes and systemd restarts it
        And a script runs:
            """
            . ~/outlived-runs.sh
            end after
            # What the agent wrote after the restart is in the log.
            grep -o 'stub: finished' "${XDG_RUNTIME_DIR:-/run/user/$(id -u)}/porelo/porelo-outlived_after/task.log" | sed 's/^/kept: /'
            porelo task start killed --project outlived --repository outlived --agent stub -P 'stub sleeps 30' --clearance deny \
                >~/outlived-killed.log 2>&1 &
            waiting=$!
            if [ -n "$(client killed)" ] && kill -9 "$waiting" 2>/dev/null; then
                end killed
            else
                # The start ended before its run was found: what it said is the only account of why.
                wait "$waiting"; echo "the killed start ended by itself, exit $?, before its run was found:"
                sed 's/^/  /' ~/outlived-killed.log | tail -n 30
            fi
            rm -f ~/outlived-killed.log
            rm -f ~/outlived-runs.sh
            for task in before after killed; do porelo task remove "porelo-outlived_$task" --force >/dev/null 2>&1; done
            true
            """
        Then its output contains "after ended: done CANNOT_SAY"
        And its output contains "kept: stub: finished"
        And its output contains "killed ended: done CANNOT_SAY"
