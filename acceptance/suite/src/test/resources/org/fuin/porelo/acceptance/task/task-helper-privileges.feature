@slow
Feature: A daemon's host-side task helpers cannot gain privileges

    Scenario: a broker and the task's namespace helpers have no-new-privileges in the kernel
        Given the suite runs as an unprivileged user
        And the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a project called "restricted" of class "guarded" with a file in it
        And a daemon of this scenario's own
        When a script runs:
            """
            printf '%s\0' '{"method":"org.fuin.porelo.Tasks1.Start","parameters":{"task":"helpers","project":"restricted","agent":"stub","repository":"restricted","clearance":"deny","keep":true}}' \
                | timeout 600 porelo daemon connect 2>/dev/null | tr '\0' '\n' | head -1 | grep -oE '"container":"[^"]*"'
            """
        Then its output contains '"container":"porelo-restricted_helpers"'
        When a script runs:
            """
            state="${XDG_RUNTIME_DIR:-/run/user/$(id -u)}/porelo/porelo-restricted_helpers"
            for helper in vault gate reader dnsmasq watcher; do
                record="$state/$helper.pid"
                if [ ! -r "$record" ]; then
                    echo "missing helper: $helper"
                    continue
                fi
                pid=$(cut -d' ' -f1 "$record")
                flag=$(awk '/^NoNewPrivs:/ {print $2}' "/proc/$pid/status")
                echo "$helper NoNewPrivs:$flag"
            done
            """
        Then its output contains "vault NoNewPrivs:1"
        And its output contains "gate NoNewPrivs:1"
        And its output contains "reader NoNewPrivs:1"
        And its output contains "dnsmasq NoNewPrivs:1"
        And its output contains "watcher NoNewPrivs:1"
        And its output does not contain "missing helper:"
