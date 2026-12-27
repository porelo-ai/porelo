@slow
Feature: A task holds more than one credential

    Besides its agent's own, a task holds every credential its project names, each as a token worthless
    anywhere else and reached through the broker, which puts the real key where that service expects it.
    The service here echoes the headers it received, so what arrived upstream can be read back.

    Scenario: a second credential reaches its own service with its real key, and the key never enters the container
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "search" of kind "api-key"
        # Asked of the daemon below: one that is known to answer, not whatever state a prepared account's is in.
        And a daemon of this scenario's own
        And a script runs:
            """
            mkdir -p "${XDG_DATA_HOME:-$HOME/.local/share}/porelo/destinations"
            printf '%s\n' 'name: echo' 'upstream: https://postman-echo.com' 'auth_header: X-Echo-Key' \
                > "${XDG_DATA_HOME:-$HOME/.local/share}/porelo/destinations/acceptance-echo.yaml"
            """
        And a project called "credentialed" of class "guarded" whose project file also says:
            """
            credentials:
              search: echo
            """
        When a task called "holding" is started in "credentialed" for the "stub" agent and left running
        And a script runs about the task:
            """
            podman exec --user agent {task} sh -c 'echo "url: $PORELO_URL_SEARCH"; curl -s --max-time 30 -H "X-Echo-Key: $PORELO_TOKEN_SEARCH" "$PORELO_URL_SEARCH/headers"'
            """
        Then its output has a line matching "url: http://host\.containers\.internal:[0-9]+"
        # The echo shows the header as it arrived upstream: the real key, put there by the broker.
        And its output contains "sk-porelo-acceptance-not-a-real-key"
        # What stands between the task and the key is the task's own token: without one the broker asks nobody.
        When a script runs about the task:
            """
            podman exec --user agent {task} sh -c 'curl -s -o /dev/null -w "no token: %{http_code}\n" --max-time 30 "$PORELO_URL_SEARCH/headers"
                curl -s -o /dev/null -w "a foreign token: %{http_code}\n" --max-time 30 -H "X-Echo-Key: porelo_pt_of-another-task" "$PORELO_URL_SEARCH/headers"'
            grep -c 'porelo_pt_of-another-task' {state}/vault.log | sed 's/^/the token in the log: /'
            """
        Then its output contains "no token: 401"
        And its output contains "a foreign token: 401"
        And its output contains "the token in the log: 0"
        # A token grant in a zstd body is read and refused; the frame holds the grant only once decoded, so a broker that
        # scanned the raw bytes would have forwarded it. A clean zstd body is decoded and goes on: whatever the echo service
        # makes of it, the broker does not refuse the request - no 400, 403, 413 or 415.
        When a script runs about the task:
            """
            post() { base64 -d | podman exec --user agent -i {task} sh -c 'curl -s -o /tmp/said -w "%{http_code}" --max-time 30 -X POST -H "X-Echo-Key: $PORELO_TOKEN_SEARCH" -H "Content-Encoding: zstd" --data-binary @- "$PORELO_URL_SEARCH/post"; grep -q "porelo:" /tmp/said && echo " by porelo" || echo " not by porelo"'; }
            printf '%s' 'KLUv/QRoBQEA0HJlZnJlc2hfdG9rZW4mZ3JhbnRfdHlwZT1yAQAyN8e3ZVOE' | post | sed 's/^/zstd grant: /'
            printf '%s' 'KLUv/QRYiQAAeyJpbnB1dCI6ImhlbGxvIn1ogvc5' | post | sed 's/^/zstd clean: /'
            """
        Then its output contains "zstd grant: 403 by porelo"
        And its output contains "zstd clean:"
        And its output does not contain "zstd clean: 400"
        And its output does not contain "zstd clean: 403"
        And its output does not contain "zstd clean: 413"
        And its output does not contain "zstd clean: 415"
        When a script runs about the task:
            """
            podman exec --user agent {task} env | grep -c 'sk-porelo-acceptance-not-a-real-key' | sed 's/^/real key in the container: /'
            podman exec --user agent {task} sh -c 'test -n "$PORELO_TOKEN_SEARCH" && echo "a token for search is there"'
            """
        Then its output contains "real key in the container: 0"
        And its output contains "a token for search is there"
        # The account's event log names the credential the start gave, by entry and destination, never a token.
        When a script runs "porelo events | grep credential"
        Then its output contains "search for echo, named by the project"
        And its output does not contain "sk-porelo-acceptance-not-a-real-key"
        # An interface lists what a task holds, by name and destination, never a token.
        When a script runs:
            """
            ask_daemon 60 TaskControl/List > "$HOME/list.out" 2>&1
            grep -m1 -o '"credentials":{"search":"echo"}' "$HOME/list.out" || head -c 400 "$HOME/list.out"
            rm -f "$HOME/list.out"
            # A destination nobody declared, named by the run: refused before anything exists, and said as the run's.
            porelo task start undeclared --project credentialed --repository credentialed --agent stub --prompt 'x' \
                --clearance deny --credential extra=nowhere; echo "exit $?"
            # A person's sign-in at a forge no adapter here serves: refused before anything exists too.
            porelo task start unlent --project credentialed --repository credentialed --agent stub --prompt 'x' \
                --clearance deny --credential reads=nowhere@https://forge.example/; echo "unlent exit $?"
            podman ps -a --format '{{.Names}}' | grep -c 'porelo-credentialed_unlent' | sed 's/^/unlent containers: /'
            """
        Then its output contains '"credentials":{"search":"echo"}'
        And its output contains "the run names credential 'extra' for 'nowhere'"
        And its output contains "exit 69"
        And its output contains "credential 'reads': no adapter nowhere is installed"
        And its output contains "unlent exit 69"
        And its output contains "unlent containers: 0"
        And a script runs "rm -f ${XDG_DATA_HOME:-$HOME/.local/share}/porelo/destinations/acceptance-echo.yaml; porelo task remove {task} --force" about the task

    Scenario: an unattended run whose credential's token cannot be bought is refused before anything is made
        # A credential the broker buys a token with is tried once before the container exists: an authorization
        # server that cannot be reached makes it as missing as a key the vault lacks.
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a script runs:
            """
            # A made-up client secret: the runner's secrets reach the machine on standard input only, never as a
            # variable a script could read.
            printf '%s\n' 'acceptance-client-secret-not-a-real-one' | porelo vault put buyer --type client-credentials \
                --setting token_url=https://porelo-acceptance.invalid/token --setting client_id=acceptance
            mkdir -p "${XDG_DATA_HOME:-$HOME/.local/share}/porelo/destinations"
            printf '%s\n' 'name: bought' 'upstream: https://postman-echo.com' \
                > "${XDG_DATA_HOME:-$HOME/.local/share}/porelo/destinations/acceptance-bought.yaml"
            """
        And a project called "buying" of class "guarded" whose project file also says:
            """
            credentials:
              buyer: bought
            """
        When a script runs:
            """
            porelo task start unbought --project buying --repository buying --agent stub --prompt 'say hello' --clearance deny
            echo "exit $?"
            podman ps -a --format '{{.Names}}' | grep -c 'porelo-buying_unbought' | sed 's/^/containers: /'
            rm -f "${XDG_DATA_HOME:-$HOME/.local/share}/porelo/destinations/acceptance-bought.yaml"
            """
        Then its output contains "credential 'buyer': the authorization server at porelo-acceptance.invalid could not be reached"
        And its output contains "nothing was created"
        And its output contains "exit 69"
        And its output contains "containers: 0"

    Scenario: a credential a person grants once refuses an unattended run until somebody has granted it
        # The device code flow: 'vault authorize' shows a link and a code and keeps the grant in this account's
        # vault. Without one, an unattended run is refused before anything exists, as with a missing key.
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        # Asked of the daemon below, so a second person would see the refused start as a question.
        And a daemon of this scenario's own
        And a script runs:
            """
            # A public client: no secret, so its value is '-'.
            printf '%s\n' '-' | porelo vault put forge-app --type oauth-device --setting client_id=acceptance \
                --setting device_authorization_url=https://porelo-acceptance.invalid/device \
                --setting token_url=https://porelo-acceptance.invalid/token --setting scopes=offline_access
            mkdir -p "${XDG_DATA_HOME:-$HOME/.local/share}/porelo/destinations"
            printf '%s\n' 'name: forge' 'upstream: https://postman-echo.com' \
                > "${XDG_DATA_HOME:-$HOME/.local/share}/porelo/destinations/acceptance-forge.yaml"
            """
        And a project called "granting" of class "guarded" whose project file also says:
            """
            credentials:
              forge-app: forge
            """
        When a script runs:
            """
            porelo task start ungranted --project granting --repository granting --agent stub --prompt 'say hello' --clearance deny
            echo "exit $?"
            podman ps -a --format '{{.Names}}' | grep -c 'porelo-granting_ungranted' | sed 's/^/containers: /'
            # The refusal is a question every interface sees: the stream's first event is what is open now.
            ask_daemon 5 Vault/Authorizations '{}' -N -H 'Accept: text/event-stream' 2>&1 \
                | grep -m1 -v '^event: ' > "$HOME/asked.out"
            grep -o '"credential":"forge-app"' "$HOME/asked.out" | sed 's/^/asked: /' || head -c 400 "$HOME/asked.out"
            grep -o '"state":"never"' "$HOME/asked.out" | sed 's/^/asked: /'
            rm -f "$HOME/asked.out" "${XDG_STATE_HOME:-$HOME/.local/state}/porelo/authorizations/forge-app.json"
            porelo vault authorize forge-app; echo "authorize exit $?"
            porelo vault list | grep -c 'grant/' | sed 's/^/grants listed: /'
            rm -f "${XDG_DATA_HOME:-$HOME/.local/share}/porelo/destinations/acceptance-forge.yaml"
            """
        Then its output contains "credential 'forge-app': nobody has granted it yet"
        And its output contains "porelo vault authorize forge-app"
        And its output contains "exit 69"
        And its output contains "containers: 0"
        And its output contains 'asked: "credential":"forge-app"'
        And its output contains 'asked: "state":"never"'
        And its output contains "the service at porelo-acceptance.invalid could not be reached"
        And its output contains "authorize exit 1"
        And its output contains "grants listed: 0"
