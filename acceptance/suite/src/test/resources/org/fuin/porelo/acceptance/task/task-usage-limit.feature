# Reads porelo's facts as --json fields: the started task from porelo task start --detach --json.
@slow @usage-limit
Feature: An agent's usage limit is listed until a normal answer clears it

    The broker reads, at the end of each answer to a path the agent declares under its usage, what the
    agent's adapter says of it; an answer that says the limit is reached is recorded in the account's
    state, and porelod's List names the agent and its provider in usageReached until a normal answer
    of the same agent, provider, credential and model clears it. Only the stub's own provider can be
    told to answer either way, so the scenario puts a provider of its own on this machine for a while.

    That provider is a small https server on loopback, its certificate made here and trusted through
    the account's ca-certificates.pem, since a provider's upstream must be https. It stands in for
    provider-a, whose file is put back at the end, so the stub's models and its default provider stay
    valid. A credential's record names the provider at its upstream, so the one kept for provider-a
    does not answer the stand-in: the script keeps a key for it once its upstream is in place, which
    the stand-in does not check. It answers the stub's usage path first with 429 and the stub's
    limit line, then with 200 and a usage line. The script's own trap puts the provider file back,
    removes the authority, the task, the server and any limit record it made, even when a step fails;
    the kit puts the account's credential records back after the scenario.

    Scenario: the stub agent's limit is listed until a normal answer clears it
        Given the suite runs as an unprivileged user
        And the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a project called "usagelimit" of class "guarded" with a file in it
        And a daemon of this scenario's own
        When a script runs:
            """
            set -eu
            umask 077
            config="${XDG_CONFIG_HOME:-$HOME/.config}/porelo"
            authority="$config/ca-certificates.pem"
            provider="${XDG_DATA_HOME:-$HOME/.local/share}/porelo/providers/provider-a.yaml"
            limits="${XDG_STATE_HOME:-$HOME/.local/state}/porelo/usage-limits"
            if [ -e "$authority" ] || [ -L "$authority" ]; then
                echo "refusing to replace the account's authorities: $authority" >&2
                exit 1
            fi
            test -f "$provider" || { echo "no provider-a to stand in for: $provider" >&2; exit 1; }
            fixture=$(mktemp -d)
            cp "$provider" "$fixture/provider-a.yaml.kept"
            # The directory is Porelo's to make, with its own mode; only its names are noted here.
            ls -A "$limits" > "$fixture/limits-before" 2>/dev/null || : > "$fixture/limits-before"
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
                # Only the records this scenario made: a name that was not there before it began.
                ls -A "$limits" 2>/dev/null | while IFS= read -r name; do
                    grep -qxF -- "$name" "$fixture/limits-before" || rm -f -- "$limits/$name"
                done
                rm -rf "$fixture" || { echo "left fixture $fixture" >&2; result=1; }
                exit "$result"
            }
            trap cleanup EXIT
            trap 'exit 1' HUP INT TERM
            ask() { printf '%s\0' "$1" | timeout 120 porelo daemon connect 2>/dev/null | tr '\0' '\n' | head -1; }
            cat > "$fixture/reached.py" <<'PY'
            import json, sys
            reply = sys.stdin.read().strip()
            reached = json.loads(reply).get("parameters", {}).get("usageReached") if reply else None
            if reached is None:
                print("reached: absent")
            elif not reached:
                print("reached: none")
            for entry in reached or []:
                print("reached:", entry.get("agent"), entry.get("provider"), "until", entry.get("until"))
            PY
            reached() { ask '{"method":"org.fuin.porelo.Tasks1.List","parameters":{}}' | python3 -I "$fixture/reached.py"; }
            # Waits up to 30 seconds for List to say what is asked: the broker records at an answer's end.
            settles() {
                for attempt in $(seq 1 60); do
                    now=$(reached)
                    if printf '%s\n' "$now" | grep -q "$1"; then break; fi
                    sleep 0.5
                done
                printf '%s\n' "$now" | sed "s/^/$2 /"
            }
            cat > "$fixture/serve.py" <<'PY'
            import datetime, http.server, ssl, sys
            from pathlib import Path
            root = Path(sys.argv[1])
            resets = (datetime.datetime.now(datetime.timezone.utc)
                      + datetime.timedelta(hours=1)).strftime("%Y-%m-%dT%H:%M:%SZ")
            (root / "resets").write_text(resets)
            answered = []
            class Handler(http.server.BaseHTTPRequestHandler):
                def log_message(self, *_):
                    pass
                def do_POST(self):
                    self.rfile.read(int(self.headers.get("Content-Length", "0")))
                    if self.path.split("?")[0] != "/v1/stub-answers":
                        status, text = 404, "not here"
                    elif not answered:
                        status, text = 429, "stub-limit reached resets=" + resets
                    else:
                        status, text = 200, "stub-usage input=1 output=1"
                    answered.append(status)
                    body = ('{"type":"answer","text":"' + text + '"}').encode()
                    self.send_response(status)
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
            openssl req -x509 -newkey rsa:2048 -nodes -days 1 -subj /CN=usage-limit-provider \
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
            # The record found for a start is the provider at its upstream: one for the stand-in's.
            printf 'not-a-real-key' | porelo vault put provider-a --type api-key > "$fixture/put.log" 2>&1 \
                || { echo "the stand-in's key was not kept" >&2; cat "$fixture/put.log" >&2; exit 1; }
            reached | sed 's/^/before: /'
            started=0
            porelo task start limited --project usagelimit --repository usagelimit --agent stub \
                --detach --json --clearance deny > "$fixture/start.json" 2> "$fixture/start.log" || started=$?
            task=$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["task"])' "$fixture/start.json")
            if [ "$started" != 0 ] || [ -z "$task" ]; then cat "$fixture/start.json" "$fixture/start.log"; exit 1; fi
            # The variable the task's token is given in, as provider-a's own file names it.
            token_env=$(awk '$1 == "token_env:" { inside = 1; next } inside && $1 == "_default:" { print $2; exit }' \
                "$fixture/provider-a.yaml.kept")
            test -n "$token_env" || { echo "provider-a names no token variable" >&2; exit 1; }
            # As the stub's own script asks its provider: through the broker's socket, with the token it was given.
            answer() {
                podman exec --user agent "$task" sh -c 'curl -s -o /dev/null -w "%{http_code}" --max-time 30 \
                    --unix-socket "$PORELO_STUB_SOCKET" -H "x-api-key: $(printenv "$1")" \
                    -H "content-type: application/json" -X POST "$PORELO_STUB_BASE_URL/v1/stub-answers" -d "{}"' \
                    sh "$token_env"
            }
            echo "first answer: $(answer)"
            settles "reached: stub provider-a" "limited:"
            resets=$(cat "$fixture/resets")
            reached | grep -qxF "reached: stub provider-a until $resets" && echo "the limit ends when the provider said"
            echo "second answer: $(answer)"
            settles "reached: none" "cleared:"
            """
        Then it exits zero
        And its output contains "before: reached: none"
        And its output contains "first answer: 429"
        And its output contains "limited: reached: stub provider-a until "
        And its output contains "the limit ends when the provider said"
        And its output contains "second answer: 200"
        And its output contains "cleared: reached: none"
        And its output does not contain "cleared: reached: stub"
