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
            ask() { printf '%s\0' "$1" | timeout 120 porelo daemon connect 2>/dev/null | tr '\0' '\n' | head -1; }
            porelo panic >/dev/null 2>&1; echo "panic exit $?"
            porelo task start first --project held --repository held --agent stub --clearance deny -P "echo marker" >/dev/null 2>&1
            echo "command line exit $?"
            ask '{"method":"org.fuin.porelo.Tasks1.Start","parameters":{"project":"held","repository":"held","task":"second","agent":"stub","clearance":"deny","prompt":"echo marker","mode":"SHELL"}}' \
                | grep -oE '"error":"[A-Za-z0-9.]+"' | sed 's/^/socket: /'
            systemctl --user restart porelo-acceptance-porelod.service 2>/dev/null || true
            sleep 2
            ask '{"method":"org.fuin.porelo.Tasks1.List","parameters":{}}' \
                | grep -oE '"kind":"emergency"' | head -1 | sed 's/^/after restart: /'
            podman ps -a --format '{{.Names}}' | grep -c 'porelo-held_' | sed 's/^/containers: /'
            porelo lift emergency; echo "lift exit $?"
            ask '{"method":"org.fuin.porelo.Tasks1.List","parameters":{}}' \
                | grep -oE '"kind":"emergency"' | head -1 | sed 's/^/after lift: /'
            echo done
            """
        Then it exits zero
        And its output contains "panic exit 0"
        And its output contains "command line exit 75"
        And its output contains 'socket: "error":"org.fuin.porelo.Tasks1.StartsHeld"'
        And its output contains 'after restart: "kind":"emergency"'
        And its output contains "containers: 0"
        And its output contains "unattended starts of this account go on"
        And its output contains "lift exit 0"
        And its output does not contain "after lift:"
