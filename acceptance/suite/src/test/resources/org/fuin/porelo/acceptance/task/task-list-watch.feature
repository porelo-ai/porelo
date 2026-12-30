# Reads porelo's printed form: the task list a person watches.
@slow @offline-task
Feature: The task list that stays open
    # --agent is named because this machine may have more than one installed; the stub stands in for any.

    'porelo task list --watch' draws the list on the alternate screen with the cursor hidden and redraws a row when
    the daemon's Watch says its task changed. Ctrl-C ends it, and the terminal it leaves is the one it found: its
    settings, the main screen and the cursor. Only a real terminal shows that, so it is asserted here.

    The scenario removes its task at the end, as the other scenarios with a task do. An agent's task is
    started only with the agent's credential in the vault, so the scenario puts one in a vault of its own.

    The list stays open only while the daemon's Watch answers. Without a daemon it prints the list once and ends,
    so the scenario has a daemon of its own and fails if the list says it cannot be watched.

    Scenario: a stopped task's row changes in the open list, and Ctrl-C leaves the terminal as it was
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a daemon of this scenario's own
        And a project called "watched" with a file in it
        When a script runs "timeout 600 porelo task start shell --project watched --repository watched --agent stub --clearance deny --detach"
        Then it exits zero
        Given a terminal on the machine
        When I run "stty -a > stty-before-watch; porelo task list --watch --project watched"
        Then within 30 seconds the terminal shows "HELPERS"
        And the terminal does not show "cannot be watched"
        When a script runs "porelo task stop porelo-watched_shell"
        Then within 30 seconds the terminal shows "Exited ("
        When I press the key "Ctrl+C"
        And I run "stty -a | diff -q - stty-before-watch >/dev/null && printf 'SAME-%s\n' SETTINGS; rm -f stty-before-watch"
        Then the terminal shows "SAME-SETTINGS"
        And the terminal is back on its main screen with its cursor shown
        And a script runs "porelo task remove porelo-watched_shell --force"

    Scenario: a start under way is seen from a second terminal and ended by its id, with nothing left of it
        # The image's own line holds the start still for as long as the scenario looks at it: its container is not
        # made yet, so the list can know of it only by its start.
        Given a daemon of this scenario's own
        And a project called "underway" of class "guarded" whose project file also says:
            """
            image:
              from: "ubuntu:24.04"
              run: |
                RUN sleep 300
            """
        When a script runs:
            """
            set -e
            for one in first second; do
                source=~/underway/.git/$one-source
                rm -rf "$source" && git init -q -b main "$source"
                git -C "$source" -c user.name=T -c user.email=t@example.com commit -q --allow-empty -m "$one"
            done
            printf '%s\n' 'repositories:' '  first:' "    upstream: \"file://$HOME/underway/.git/first-source\"" \
                '  second:' "    upstream: \"file://$HOME/underway/.git/second-source\"" >> ~/underway/project.yml
            git -C ~/underway add project.yml && git -C ~/underway commit -q -m repositories
            """
        Then it exits zero
        Given a terminal on the machine
        When I run "porelo task start slow --project underway --repository first --agent stub --attach shell --detach --clearance deny; echo start-exit-$?"
        Then within 120 seconds a script running "porelo task list --project underway | grep -E 'slow .*Starting'" exits zero
        When a script runs:
            """
            podman ps -a --format '{{.Names}}' | grep -c '^porelo-underway_slow$' | sed 's/^/containers before: /'
            id=$(porelo task list --json --project underway | tr -d ' \n' | sed 's/.*"starts":\[//' | grep -oE '"id":"[0-9a-f]{32}"' | head -1 | cut -d'"' -f4)
            ask_daemon 120 TaskControl/StopStart "{\"id\":\"$id\"}" 2>/dev/null | tr -d ' \n' | grep -oE '"outcome":"[A-Z_]+"'
            porelo task list --project underway | grep -c 'slow' | sed 's/^/rows after: /'
            podman ps -a --format '{{.Names}}' | grep -c '^porelo-underway_slow$' | sed 's/^/containers after: /'
            echo looked
            """
        Then its output contains "containers before: 0"
        And its output contains '"outcome":"STOPPED"'
        And its output contains "rows after: 0"
        And its output contains "containers after: 0"
        And within 60 seconds the terminal shows "slow was stopped while it was being started"
        And within 60 seconds the terminal shows "start-exit-70"
