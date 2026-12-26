@slow
Feature: How an unattended run ended is told apart from a lost connection and from a task that is gone

    Each of the three answers its starter with a number that could be the agent's own. Only a real container shows
    which numbers podman gives, and that the task's processes tell them apart.

    Background:
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a project called "ending" of class "guarded" with a file in it
        And a daemon of this scenario's own

    Scenario: a killed agent failed, a killed task was stopped, and a killed connection leaves the run open
        When a script runs:
            """
            begin() {
                c=porelo-ending_$1
                porelo task start "$1" --project ending --repository ending --agent stub --clearance deny \
                    -P 'stub sleeps 600' >"$HOME/ending-$1.log" 2>&1 &
                start=$!
                while kill -0 "$start" 2>/dev/null; do
                    podman top "$c" args 2>/dev/null | grep -q 'sleep 600' && break
                    sleep 1
                done
                podman top "$c" args 2>/dev/null | grep -q 'sleep 600' || { echo "$1 never ran:"; tail -5 "$HOME/ending-$1.log"; }
            }
            end() {
                porelo task records --project ending --since 2026-01-01 --json | python3 -c '
            import json, sys
            found = json.load(sys.stdin)
            for record in (found["records"] if isinstance(found, dict) else found):
                if record["task"] == sys.argv[1]:
                    print(sys.argv[2], "end:", record.get("end"))' "$c" "$1"
            }
            # The agent's own process, killed inside its task by its own user.
            begin agent
            podman exec --user agent "$c" sh -c 'for p in /proc/[0-9]*; do
                grep -qz "^stub sleeps" "$p/cmdline" 2>/dev/null && kill -9 "${p#/proc/}"; done; true'
            wait "$start"; echo "agent killed: the start answered $?"
            end 'agent killed:'
            porelo task remove "$c" --force >/dev/null 2>&1
            # The whole task.
            begin whole
            podman kill "$c" >/dev/null
            wait "$start"; echo "task killed: the start answered $?"
            end 'task killed:'
            porelo task remove "$c" --force >/dev/null 2>&1
            # The podman client alone; the shell above it keeps the client's code.
            begin client
            kill -9 $(pgrep -P "$(pgrep -f "[p]orelo-ending_client/run-exit-" | head -1)")
            wait "$start"; echo "client killed: the start answered $?"
            grep -o "how the agent's run ended is not known" "$HOME/ending-client.log"
            podman top "$c" args | grep -q 'sleep 600' && echo "client killed: the agent goes on"
            end 'client killed:'
            porelo task stop "$c" >/dev/null 2>&1
            end 'then stopped:'
            porelo task remove "$c" --force >/dev/null 2>&1
            rm -f "$HOME"/ending-agent.log "$HOME"/ending-whole.log "$HOME"/ending-client.log
            true
            """
        Then its output contains "agent killed: end: failed"
        And its output contains "task killed: end: stopped"
        And its output contains "client killed: the start answered 70"
        And its output contains "how the agent's run ended is not known"
        And its output contains "client killed: the agent goes on"
        And its output contains "client killed: end: None"
        And its output contains "then stopped: end: stopped"
