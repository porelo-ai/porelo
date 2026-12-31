# Reads porelo's facts as --json fields: the started task from porelo task start --detach --json.
@slow
Feature: A task that is up is given more work only with a sign-in that has not ended

    A task's broker reads the model credential in the vault. When a sign-in Porelo cannot renew has ended,
    a start that runs the agent again in the task is refused and the task stays as it was. After a new
    sign-in of the same kind the same start goes through, and the broker that ran all the time hands the
    new token to the provider.

    The provider is a small https server on loopback that stands in for provider-a, its certificate made
    here and trusted through the account's ca-certificates.pem, since a provider's upstream must be https.
    It writes down which of the scenario's made-up tokens it received. The script's own trap puts the
    provider file back and removes the authority, the task and the server, even when a step fails; the kit
    puts the account's credential records back after the scenario.

    Scenario: the start is refused after the end and goes through after a new sign-in
        Given the suite runs as an unprivileged user
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And a project called "endedsignin" of class "guarded" with a file in it
        When a script runs:
            """
            set -eu
            umask 077
            config="${XDG_CONFIG_HOME:-$HOME/.config}/porelo"
            authority="$config/ca-certificates.pem"
            provider="${XDG_DATA_HOME:-$HOME/.local/share}/porelo/providers/provider-a.yaml"
            if [ -e "$authority" ] || [ -L "$authority" ]; then
                echo "refusing to replace the account's authorities: $authority" >&2
                exit 1
            fi
            test -f "$provider" || { echo "no provider-a to stand in for: $provider" >&2; exit 1; }
            fixture=$(mktemp -d)
            cp "$provider" "$fixture/provider-a.yaml.kept"
            task=
            server=
            installed=0
            replaced=0
            cleanup() {
                result=$?
                trap - EXIT HUP INT TERM
                if [ -n "$task" ]; then
                    porelo task remove "$task" --force >/dev/null 2>&1 || { echo "left task $task" >&2; result=1; }
                fi
                if [ -n "$server" ]; then
                    kill "$server" 2>/dev/null || true
                fi
                if [ "$replaced" = 1 ]; then
                    cp "$fixture/provider-a.yaml.kept" "$provider" && chmod 0644 "$provider" \
                        || { echo "left the stand-in provider at $provider" >&2; result=1; }
                fi
                if [ "$installed" = 1 ]; then
                    rm "$authority" || { echo "left authority $authority" >&2; result=1; }
                fi
                rm -rf "$fixture" || { echo "left fixture $fixture" >&2; result=1; }
                exit "$result"
            }
            trap cleanup EXIT
            trap 'exit 1' HUP INT TERM
            cat > "$fixture/serve.py" <<'PY'
            import http.server, ssl, sys
            from pathlib import Path
            root = Path(sys.argv[1])
            class Handler(http.server.BaseHTTPRequestHandler):
                def log_message(self, *_):
                    pass
                def do_POST(self):
                    self.rfile.read(int(self.headers.get("Content-Length", "0")))
                    sent = self.headers.get("Authorization", "")
                    known = [name for name in ("first", "second", "third") if sent == "Bearer made-up-" + name]
                    (root / "received").write_text(known[0] if known else "another")
                    body = b'{"type":"answer","text":"stub-usage input=1 output=1"}'
                    self.send_response(200)
                    self.send_header("Content-Type", "application/json")
                    self.send_header("Content-Length", str(len(body)))
                    self.end_headers()
                    self.wfile.write(body)
            server = http.server.HTTPServer(("127.0.0.1", 0), Handler)
            context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
            context.load_cert_chain(root / "provider.pem", root / "provider-private.pem")
            server.socket = context.wrap_socket(server.socket, server_side=True)
            (root / "port").write_text(str(server.server_port))
            server.serve_forever()
            PY
            openssl req -x509 -newkey rsa:2048 -nodes -days 1 -subj /CN=ended-sign-in-provider \
                -addext subjectAltName=IP:127.0.0.1 \
                -keyout "$fixture/provider-private.pem" -out "$fixture/provider.pem" 2>"$fixture/openssl.log"
            python3 -I "$fixture/serve.py" "$fixture" > "$fixture/serve.log" 2>&1 &
            server=$!
            for attempt in $(seq 1 50); do [ -s "$fixture/port" ] && break; sleep 0.1; done
            test -s "$fixture/port" || { echo "the stand-in provider did not start" >&2; cat "$fixture/serve.log" >&2; exit 1; }
            mkdir -p "$config"
            cp "$fixture/provider.pem" "$authority"
            installed=1
            chmod 600 "$authority"
            replaced=1
            sed "s|^upstream: .*|upstream: https://127.0.0.1:$(cat "$fixture/port")|" "$fixture/provider-a.yaml.kept" > "$provider"
            chmod 0644 "$provider"
            grep -q "^upstream: https://127.0.0.1:" "$provider"
            # Stores a sign-in nothing can renew: a token alone, with or without its end.
            signs_in() {
                name=$1
                shift
                printf 'made-up-%s' "$name" | porelo vault put provider-a --type oauth "$@" > "$fixture/put.log" 2>&1 \
                    || { echo "the sign-in was not kept" >&2; cat "$fixture/put.log" >&2; exit 1; }
            }
            runs() {
                timeout 600 porelo task start again --project endedsignin --repository endedsignin --agent stub \
                    --clearance deny --prompt "$1" --detach --json > "$fixture/start.json" 2> "$fixture/start.log"
            }
            # The variable the task's token is given in, as provider-a's own file names it for a sign-in.
            token_env=$(awk '$1 == "token_env:" { inside = 1; next } inside && $1 == "oauth:" { print $2; exit }' \
                "$fixture/provider-a.yaml.kept")
            test -n "$token_env" || { echo "provider-a names no token variable" >&2; exit 1; }
            # As an agent asks its provider: at the broker's address, with the token the task was given.
            asks() {
                rm -f "$fixture/received"
                status=$(podman exec --user agent "$task" sh -c 'curl -s -o /dev/null -w "%{http_code}" --max-time 30 \
                    -H "Authorization: Bearer $(printenv "$1")" \
                    -H "content-type: application/json" -X POST "$PORELO_STUB_BASE_URL/v1/stub-answers" -d "{}"' \
                    sh "$token_env")
                echo "$status, received: $(cat "$fixture/received" 2>/dev/null || echo nothing)"
            }
            # What tells whether the container was stopped or made anew.
            container() { podman inspect --format '{{.Id}} {{.State.StartedAt}}' "$task"; }

            signs_in first
            started=0
            runs "the first work" || started=$?
            task=$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1])).get("task", ""))' "$fixture/start.json")
            if [ "$started" != 0 ] || [ -z "$task" ]; then cat "$fixture/start.json" "$fixture/start.log"; exit 1; fi
            echo "with the first: $(asks)"
            before=$(container)

            # An end already past is refused when it is stored, so a short one runs out here.
            signs_in second --setting "expires_at=$(date -u -d '+15 seconds' +%Y-%m-%dT%H:%M:%SZ)"
            sleep 17
            porelo task logs "$task" task.log > "$fixture/log-before" 2>&1
            refused=0
            runs "more work" || refused=$?
            echo "after the end: exit $refused"
            cat "$fixture/start.json" "$fixture/start.log"
            echo "after the end: $(asks)"
            porelo task logs "$task" task.log > "$fixture/log-after" 2>&1
            test -s "$fixture/log-before" || echo "the first run left no log"
            cmp "$fixture/log-before" "$fixture/log-after" && echo "the last run's log is as it was"

            signs_in third
            again=0
            runs "more work" || again=$?
            echo "after the new sign-in: exit $again"
            [ "$again" = 0 ] || cat "$fixture/start.json" "$fixture/start.log"
            echo "after the new sign-in: $(asks)"
            [ "$(container)" = "$before" ] && echo "the container ran all the time"
            """
        Then it exits zero
        And its output contains "with the first: 200, received: first"
        And its output contains "after the end: exit 69"
        And its output contains "the sign-in for 'provider-a' ended at "
        And its output contains "after the end: 503, received: nothing"
        And its output contains "the last run's log is as it was"
        And its output contains "after the new sign-in: exit 0"
        And its output contains "after the new sign-in: 200, received: third"
        And its output contains "the container ran all the time"
        And its output does not contain "made-up-"
