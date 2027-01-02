@emergency-hold
Feature: An emergency stop holds every unattended start until the person lifts it

    After 'porelo panic' a program that keeps starting tasks must not start the next one. Every start
    that runs an agent with nobody attached is refused, whoever makes it - the command line, the
    daemon's Start with a prompt, also with mode SHELL beside it - until 'porelo lift emergency'. The
    hold lies in the account's own state, so the daemon's restart keeps it.

    Background:
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a project called "held" of class "guarded" with a file in it

    Scenario: after the stop no unattended start runs, the daemon's restart keeps the hold, and the lift ends it
        Given a daemon of this scenario's own
        When a script runs:
            """
            # What holds starts back now, apart from the refused starts, which the list names with the hold they met.
            holds() {
                ask_daemon 120 TaskControl/List 2>/dev/null | python3 -c '
            import json, sys
            print("holds " + sys.argv[1] + ":", [hold["kind"] for hold in json.loads(sys.stdin.readline())["startsHeld"]])' "$1"
            }
            porelo panic >/dev/null 2>&1; echo "panic exit $?"
            porelo task start first --project held --repository held --agent stub --clearance deny -P "echo marker" >/dev/null 2>&1
            echo "command line exit $?"
            ask_daemon 120 TaskControl/Start '{"project":"held","repository":"held","task":"second","agent":"stub","clearance":"deny","prompt":"echo marker","mode":"SHELL"}' 2>/dev/null \
                | grep -oE '"error":"[A-Za-z0-9.]+"' | sed 's/^/socket: /'
            systemctl --user restart porelo-acceptance-porelod.service 2>/dev/null || true
            # Until the restarted daemon answers: on a loaded machine it listens only after some seconds.
            for i in $(seq 120); do ask_daemon 5 TaskControl/List >/dev/null 2>&1 && break; sleep 0.5; done
            holds "after restart"
            podman ps -a --format '{{.Names}}' | grep -c 'porelo-held_' | sed 's/^/containers: /'
            porelo lift emergency; echo "lift exit $?"
            holds "after lift"
            echo done
            """
        Then it exits zero
        And its output contains "panic exit 0"
        And its output contains "command line exit 75"
        And its output contains 'socket: "error":"StartsHeld"'
        And its output contains "holds after restart: ['emergency']"
        And its output contains "containers: 0"
        And its output contains "unattended starts of this account go on"
        And its output contains "lift exit 0"
        And its output contains "holds after lift: []"
