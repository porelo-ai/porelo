@slow @restart
Feature: A run the machine's restart interrupted keeps its record open

    A run whose waiting process is gone gets its end from porelod. The machine's restart ends the run's client too, and
    that is no end of the run: its record stays open, so whoever reads it sees an interrupted run, never a failed one.

    Scenario: an unattended run's record has no end after the machine restarted, also once porelod started again
        Given a script runs "porelo task remove porelo-interrupted_run --force"
        And the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a project called "interrupted" of class "guarded" with a file in it
        When a script runs:
            """
            nohup porelo task start run --project interrupted --repository interrupted --agent stub -P 'stub sleeps 1200' \
                --clearance deny >/dev/null 2>&1 &
            for i in $(seq 120); do pgrep -f "[p]orelo-interrupted_run/run-exit-" >/dev/null && break; sleep 2; done
            pgrep -f "[p]orelo-interrupted_run/run-exit-" >/dev/null && echo "the run is there"
            """
        Then its output contains "the run is there"
        When the machine restarts
        And a script runs:
            """
            record() {
                porelo task records --project interrupted --since 2026-01-01 --json | python3 -c '
            import json, sys
            found = json.load(sys.stdin)
            for row in (found["records"] if isinstance(found, dict) else found):
                if row["task"] == "porelo-interrupted_run":
                    print("record end:", row.get("end"), row.get("endedAt"))'
            }
            # Not before the started daemon's first podman call ended: a restart then kills podman's pause process, and
            # no task is listed any more, so nothing would look at the run.
            listed() { podman ps -a --format '{{.Names}}' 2>/dev/null | grep -x porelo-interrupted_run | sed 's/^/listed: /'; }
            for i in $(seq 30); do [ -n "$(listed)" ] && break; sleep 2; done
            # Longer than a pass of the watch, after the machine's restart and after porelod's own.
            sleep 70; listed | sed 's/^/booted, /'; record | sed 's/^/booted, /'
            systemctl --user restart porelod.service; sleep 70; listed | sed 's/^/again, /'; record | sed 's/^/again, /'
            porelo task remove porelo-interrupted_run --force >/dev/null 2>&1
            # A restart of the host holds the account's unattended starts until the person says Go on.
            porelo lift restart >/dev/null 2>&1
            true
            """
        Then its output contains "booted, listed: porelo-interrupted_run"
        And its output contains "booted, record end: None None"
        And its output contains "again, listed: porelo-interrupted_run"
        And its output contains "again, record end: None None"
        And its output does not contain "record end: done"
        And its output does not contain "record end: failed"
