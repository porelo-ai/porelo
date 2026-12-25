# The daemon's packaged unit, which a CI leg's accounts do not have.
@slow @machine-package
Feature: Stopping the daemon does not wait for a program that ignores the stop

    porelod's unit is stopped with everything in its control group. A program the daemon ran and that does not end at
    SIGTERM is killed after the unit's own 20 seconds, not after the 90 a manager waits by default.

    Scenario: a process of the daemon's group that does not end at SIGTERM is gone soon after the stop
        When a script runs:
            """
            unit=porelod.service; helper=porelo-acceptance-holdout; pid=
            named() { [ "$(tr '\0' ' ' 2>/dev/null < "/proc/$1/cmdline")" = "sleep 317 " ]; }
            restore() {
                [ -n "$pid" ] && named "$pid" && kill -9 "$pid"
                systemctl --user stop "$helper.service" 2>/dev/null
                systemctl --user reset-failed "$helper.service" 2>/dev/null
                systemctl --user start "$unit" && systemctl --user is-active "$unit" | sed 's/^/daemon again: /'
            }
            trap restore EXIT
            trap 'exit 1' HUP INT TERM
            systemctl --user start "$unit" || exit 1
            group=$(systemctl --user show -p ControlGroup --value "$unit")
            [ -n "$group" ] || { echo "the daemon has no control group"; exit 1; }
            # Started by the account's manager: from a login's own scope, which root owns, no process may move there. An
            # ignored signal stays ignored in the program bash becomes.
            systemd-run --user --quiet --collect --expand-environment=no --unit="$helper" \
                bash -c 'trap "" TERM; echo $$ > "$0" && exec sleep 317' "/sys/fs/cgroup$group/cgroup.procs" || exit 1
            pid=$(systemctl --user show -p MainPID --value "$helper.service")
            for i in $(seq 50); do named "$pid" && break; sleep 0.1; done
            named "$pid" && grep -q "/$unit\$" "/proc/$pid/cgroup" && echo "the process is in the daemon's group"
            before=$(date +%s)
            timeout 120 systemctl --user stop "$unit"; echo "stop exit: $?"
            took=$(($(date +%s) - before)); echo "the stop took $took s"
            [ "$took" -le 40 ] && echo "the stop ended in time"
            for i in $(seq 20); do named "$pid" || break; sleep 0.1; done
            named "$pid" && echo "the process is still there" || echo "the process is gone"
            """
        Then its output contains "the process is in the daemon's group"
        And its output contains "stop exit: 0"
        And its output contains "the stop ended in time"
        And its output contains "the process is gone"
        And its output contains "daemon again: active"
