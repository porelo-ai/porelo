# Reads porelo's printed form: the start's line on a repository, which names the variable and no token.
@slow
Feature: A package repository's credential is a record at its address and path

    A project's tool repositories are read through a broker on the host with the credential recorded at the address
    of their manager: one record without a path answers every repository below it, a second for the same address
    and path is refused, and the draft of a project offers what a build tool's settings hold. The manager here is
    a stub that answers only the password the scenario made, over a certificate signed by an authority of its own,
    and logs each request's method, path and login, never a password. The adapter is the stub ecosystem, which
    writes no settings of its own, so the task reaches each repository at the address its environment names.

    Background:
        Given the suite runs as an unprivileged user
        And the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"

    @first-start-answers
    Scenario: one credential without a path answers both repositories below a manager, and the manager sees its login
        # Cleared first: a run that failed half-way leaves a manager and an authority behind.
        Given a script runs:
            """
            w="$HOME/porelo-package-manager"
            [ ! -e "$w/stop.sh" ] || sh "$w/stop.sh"
            set -eu
            umask 077
            mkdir -p "$w"
            printf 'manager-pass-0123456789' > "$w/password"
            cat > "$w/manager.py" <<'PY'
            import base64, http.server, os, ssl, sys
            work = sys.argv[1]
            expected = open(os.path.join(work, "password")).read().strip()

            class Manager(http.server.BaseHTTPRequestHandler):
                protocol_version = "HTTP/1.1"

                def answer(self):
                    header = self.headers.get("Authorization", "")
                    login, allowed = "-", False
                    if header.startswith("Basic "):
                        try:
                            login, _, password = base64.b64decode(header[6:], validate=True).decode().partition(":")
                            allowed = password == expected
                        except ValueError:
                            pass
                    # The method, the path, the status and the login: never the password.
                    with open(os.path.join(work, "manager.log"), "a") as log:
                        log.write("%s %s %d login=%s\n" % (self.command, self.path, 200 if allowed else 401, login))
                    body = b"stub artifact\n" if allowed else b""
                    self.send_response(200 if allowed else 401)
                    if not allowed:
                        self.send_header("WWW-Authenticate", 'Basic realm="stub-manager"')
                    self.send_header("Content-Length", str(len(body)))
                    self.end_headers()
                    if self.command == "GET":
                        self.wfile.write(body)

                do_GET = answer
                do_HEAD = answer

                def log_message(self, format, *args):
                    pass

            server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Manager)
            context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
            context.load_cert_chain(os.path.join(work, "server.pem"), os.path.join(work, "server.key"))
            server.socket = context.wrap_socket(server.socket, server_side=True)
            with open(os.path.join(work, "port.new"), "w") as written:
                written.write(str(server.server_address[1]))
            os.replace(os.path.join(work, "port.new"), os.path.join(work, "port"))
            server.serve_forever()
            PY
            a="${XDG_CONFIG_HOME:-$HOME/.config}/porelo/ca-certificates.pem"
            openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:P-256 -nodes -days 2 \
                -subj /CN=porelo-package-manager-authority -keyout "$w/ca.key" -out "$w/ca.pem" 2> "$w/openssl.log"
            openssl req -newkey ec -pkeyopt ec_paramgen_curve:P-256 -nodes -subj /CN=127.0.0.1 \
                -keyout "$w/server.key" -out "$w/server.csr" 2>> "$w/openssl.log"
            printf 'subjectAltName=IP:127.0.0.1\nbasicConstraints=CA:FALSE\nextendedKeyUsage=serverAuth\n' > "$w/server.ext"
            openssl x509 -req -in "$w/server.csr" -CA "$w/ca.pem" -CAkey "$w/ca.key" -CAcreateserial -days 2 \
                -extfile "$w/server.ext" -out "$w/server.pem" 2>> "$w/openssl.log"
            rm -f "$w/ca.key"
            # What stops it: the server, and the account's authorities as they were.
            cat > "$w/stop.sh" <<'STOP'
            w="$HOME/porelo-package-manager"
            a="${XDG_CONFIG_HOME:-$HOME/.config}/porelo/ca-certificates.pem"
            if [ -s "$w/pid" ]; then kill "$(cat "$w/pid")" 2>/dev/null || true; fi
            if [ -e "$w/authorities.kept" ]; then cp -p -- "$w/authorities.kept" "$a"
            elif [ -e "$w/authorities.made" ]; then rm -f -- "$a"; fi
            rm -rf -- "$w"
            STOP
            mkdir -p "$(dirname "$a")"
            if [ -e "$a" ]; then cp -p -- "$a" "$w/authorities.kept"; else : > "$w/authorities.made"; fi
            cat "$w/ca.pem" >> "$a"
            chmod 600 "$a"
            cd "$w"
            setsid python3 -I manager.py "$PWD" > manager.out 2>&1 < /dev/null &
            echo $! > pid
            for i in $(seq 1 100); do [ -s port ] && break; sleep 0.1; done
            test -s port && echo "manager listening on $(cat port)"
            """
        Then it exits zero
        And its output contains "manager listening on"
        Given a project called "packages" of class "guarded" whose project file also says:
            """
            tool_repositories:
              - ecosystem: stub-ecosystem
                name: first
                url: "https://127.0.0.1:PORT/repository/releases/"
              - ecosystem: stub-ecosystem
                name: second
                url: "https://127.0.0.1:PORT/repository/snapshots/"
            """
        When a script runs:
            """
            w="$HOME/porelo-package-manager"
            port=$(cat "$w/port")
            sed -i "s/PORT/$port/" "$HOME/packages/project.yml"
            git -C "$HOME/packages" commit -q -a -m 'the manager'
            echo '{"configure": {"files": []}}' > "${XDG_DATA_HOME:-$HOME/.local/share}/porelo/adapters/stub-ecosystem/answers.json"
            porelo credentials declare --id acceptance-manager --instance "packages@https://127.0.0.1:$port/" \
                --holder PERSON --kind basic --account acceptance-builder < "$w/password" > "$w/declare.out" 2>&1
            echo "declare exit $?"
            grep -c 'manager-pass-0123456789' "$w/declare.out" | sed 's/^/password in what it said: /'
            porelo credentials list | grep -c acceptance-manager | sed 's/^/listed: /'
            """
        Then its output contains "declare exit 0"
        And its output contains "password in what it said: 0"
        And its output contains "listed: 1"
        When a task is started in "packages" for the "stub" agent and left running
        And a script runs about the task:
            """
            podman exec --user agent {task} sh -c 'curl -s -o /dev/null -w "first status %{http_code}\n" "$PORELO_REPOSITORY_FIRST_URL"lib/a.jar'
            podman exec --user agent {task} sh -c 'curl -s -o /dev/null -w "second status %{http_code}\n" "$PORELO_REPOSITORY_SECOND_URL"lib/b.jar'
            podman exec --user agent {task} sh -c 'curl -s -o /dev/null -w "sent by the task status %{http_code}\n" -u me:task-guess "$PORELO_REPOSITORY_FIRST_URL"lib/c.jar'
            """
        Then its output contains "first status 200"
        And its output contains "second status 200"
        # The task's own credential is dropped by the broker, which adds the recorded one.
        And its output contains "sent by the task status 200"
        # The address holds this task's own token. Asked from this host without it, with another task's or as another
        # of its accounts, the broker answers nothing the repository holds. A token goes to curl over standard input
        # and to grep from its file, so this script puts it on no command line.
        When a script runs about the task:
            """
            seen=$(mktemp -d)
            trap 'porelo task remove porelo-packages_other --force > /dev/null 2>&1; rm -rf "$seen"' EXIT
            ask() { sed 's/^/url = "/; s/$/"/' | "$@" curl -s -o /dev/null -w '%{http_code}' --max-time 20 -K -; }
            another() { podman unshare setpriv --reuid 1000 --regid 1000 --clear-groups "$@"; }
            address() { podman exec --user agent {task} printenv PORELO_REPOSITORY_FIRST_URL; }
            url=$(address)
            token=$(cat {state}/repository.token)
            port=$(printf '%s' "$url" | sed 's|^http://host\.containers\.internal:\([0-9]*\)/.*|\1|')
            [ -n "$token" ] && [ "$url" = "http://host.containers.internal:$port/$token/first/" ] \
                && echo "the address is the port, the token and the name"
            porelo task remove porelo-packages_other --force > /dev/null 2>&1
            timeout 900 porelo task start other --project packages --repository packages --agent stub --detach \
                --clearance deny > "$seen/start" 2>&1
            echo "other start exit $?"
            others=$(dirname {state})/porelo-packages_other
            theirs=$(cat "$others/repository.token")
            [ -n "$theirs" ] && [ "$theirs" != "$token" ] && echo "each task has a token of its own"
            grep -x 'repository first as PORELO_REPOSITORY_FIRST_URL' "$seen/start"
            grep -cFf "$others/repository.token" "$seen/start" | sed 's/^/token in what the start said: /'
            here="http://127.0.0.1:$port"
            echo "its token: $(echo "$here/$token/first/lib/d.jar" | ask env)"
            echo "no token: $(echo "$here/first/lib/refused.jar" | ask env)"
            echo "a wrong token: $(echo "$here/${token}x/first/lib/refused.jar" | ask env)"
            echo "another task's token: $(echo "$here/$theirs/first/lib/refused.jar" | ask env)"
            echo "another account: $(echo "$here/$token/first/lib/refused.jar" | ask another)"
            grep -q 'refused a connection of another account, uid [0-9]' {state}/repository.log \
                && echo "repository.log names the other account"
            grep -c 'refused.jar' "$HOME/porelo-package-manager/manager.log" | sed 's/^/refused requests at the manager: /'
            # What Porelo writes: every file of both tasks' state, their logs among them, the event log, and the
            # command lines of the helpers. The first line of each pair shows that there was something to read.
            grep -c 'GET /first/lib/a.jar -> 200' {state}/repository.log | sed 's/^/lines on the first jar: /'
            grep -rlFf {state}/repository.token -f "$others/repository.token" {state} "$others" > "$seen/holding"
            grep -c '/repository\.token$' "$seen/holding" | sed 's/^/token files of the two tasks: /'
            grep -vc '/repository\.token$' "$seen/holding" | sed 's/^/other files that hold a token: /'
            porelo events > "$seen/events" 2>&1
            grep -q 'porelo-packages_other' "$seen/events" && echo "the event log names the other task"
            grep -cFf {state}/repository.token -f "$others/repository.token" "$seen/events" | sed 's/^/token in the event log: /'
            ps -eww -o args > "$seen/commands"
            grep -qF "$others/repository.token" "$seen/commands" && echo "its broker's command line was read"
            grep -cFf {state}/repository.token -f "$others/repository.token" "$seen/commands" | sed 's/^/token on a command line: /'
            # In the task's network only its forwarder listens, for lookups and web connections: read in the task,
            # since gVisor keeps its sockets from the host; state 0A listens.
            podman exec --user root {task} cat /proc/net/tcp /proc/net/tcp6 | awk '$4 == "0A" { sub(/.*:/, "", $2); print $2 }' \
                | while read -r hex; do printf ':%d\n' "0x$hex"; done > "$seen/listeners"
            grep -q ':53$' "$seen/listeners" && echo "the task's forwarder listens"
            grep -vE ':(53|80|443)$' "$seen/listeners" | sed 's/^/listens in the task: /'
            podman exec --user root {task} find / '(' -path /proc -o -path /sys ')' -prune -o -path '*porelo*' \
                -printf '%y %p\n' > "$seen/files" 2>/dev/null
            grep -q '^d /run/porelo/' "$seen/files" && echo "Porelo's directories in the task were read"
            grep '^s ' "$seen/files" | sed 's/^s /socket in the task: /'
            porelo task stop {task} > /dev/null 2>&1
            told=$(porelo task start {task} --detach 2>&1); rc=$?
            [ "$rc" = 0 ] || printf '%s\n' "$told"
            echo "resume exit $rc"
            [ -n "$url" ] && [ "$(address)" = "$url" ] && echo "the address is the same after a stop and a start"
            podman exec --user agent {task} sh -c 'curl -s -o /dev/null -w "after the resume status %{http_code}\n" "$PORELO_REPOSITORY_FIRST_URL"lib/e.jar'
            """
        Then its output contains "the address is the port, the token and the name"
        And its output contains "other start exit 0"
        And its output contains "each task has a token of its own"
        And its output contains "repository first as PORELO_REPOSITORY_FIRST_URL"
        And its output contains "token in what the start said: 0"
        And its output contains "its token: 200"
        And its output contains "no token: 403"
        And its output contains "a wrong token: 403"
        And its output contains "another task's token: 403"
        And its output contains "another account: 000"
        And its output contains "repository.log names the other account"
        And its output contains "refused requests at the manager: 0"
        And its output contains "lines on the first jar: 1"
        And its output contains "token files of the two tasks: 2"
        And its output contains "other files that hold a token: 0"
        And its output contains "the event log names the other task"
        And its output contains "token in the event log: 0"
        And its output contains "its broker's command line was read"
        And its output contains "token on a command line: 0"
        And its output contains "the task's forwarder listens"
        And its output does not contain "listens in the task:"
        And its output contains "Porelo's directories in the task were read"
        And its output does not contain "socket in the task:"
        And its output contains "resume exit 0"
        And its output contains "the address is the same after a stop and a start"
        And its output contains "after the resume status 200"
        When a script runs:
            """
            w="$HOME/porelo-package-manager"
            grep -c 'GET /repository/releases/lib/a.jar 200 login=acceptance-builder' "$w/manager.log" | sed 's/^/releases read as the login: /'
            grep -c 'GET /repository/snapshots/lib/b.jar 200 login=acceptance-builder' "$w/manager.log" | sed 's/^/snapshots read as the login: /'
            grep -c 'login=me' "$w/manager.log" | sed 's/^/requests as the task'"'"'s own login: /'
            grep -c 'manager-pass-0123456789' "$w/manager.log" | sed 's/^/password in the log: /'
            """
        Then its output contains "releases read as the login: 1"
        And its output contains "snapshots read as the login: 1"
        And its output contains "requests as the task's own login: 0"
        And its output contains "password in the log: 0"
        # Stopped last, by its process id, and the account's authorities put back as they were.
        When a script runs:
            """
            porelo task remove {task} --force > /dev/null 2>&1 || true
            porelo credentials forget acceptance-manager > /dev/null 2>&1 || true
            sh "$HOME/porelo-package-manager/stop.sh"
            test ! -e "$HOME/porelo-package-manager" && echo "manager gone"
            """
        Then its output contains "manager gone"

    Scenario: a second credential for the same address and path is refused when it is stored
        Given a script runs:
            """
            porelo credentials forget acceptance-pk-one > /dev/null 2>&1 || true
            porelo credentials forget acceptance-pk-two > /dev/null 2>&1 || true
            printf 'first-password-0123456789' | porelo credentials declare --id acceptance-pk-one \
                --instance packages@https://packages.acceptance.invalid/ --holder PERSON --kind basic --account one
            echo "first exit $?"
            printf 'second-password-0123456789' | porelo credentials declare --id acceptance-pk-two \
                --instance packages@https://packages.acceptance.invalid:443/ --holder PERSON --kind basic --account two \
                > second.out 2>&1 && echo "second exit 0" || echo "second refused"
            cat second.out
            porelo credentials list | grep -c acceptance-pk-one | sed 's/^/first listed: /'
            porelo credentials list | grep -c acceptance-pk-two | sed 's/^/second listed: /'
            rm -f second.out
            """
        Then its output contains "first exit 0"
        And its output contains "second refused"
        And its output contains "acceptance-pk-one"
        And its output contains "first listed: 1"
        And its output contains "second listed: 0"
        And its output does not contain "second-password-0123456789"
        When a script runs:
            """
            porelo credentials forget acceptance-pk-one > /dev/null 2>&1 || true
            """
        Then it exits zero

    @first-start-answers
    Scenario: the draft offers the credentials the stub ecosystem's settings hold, one confirmation each
        Given a script runs:
            """
            set -eu
            base=~/package-draft
            rm -rf "$base"
            mkdir -p "$base"
            git init -q --initial-branch=main "$base/shop"
            git -C "$base/shop" remote add origin https://forge.example/acme/shop.git
            cat > "${XDG_DATA_HOME:-$HOME/.local/share}/porelo/adapters/stub-ecosystem/answers.json" <<'JSON'
            {"detect":{"findings":[
              {"part":"TOOLS","key":"package.maven","value":"","file":"pom.xml","line":1,"origin":"CHECKOUT","unknown":false,"note":""}
             ],"unplaced":[]},
             "offered":{"offers":[
              {"id":"Corp Nexus","address":"https://nexus.acceptance.invalid/repository/releases/","addressFrom":"YOURS","kind":"basic","login":"builder","header":"","file":".m2/settings.xml","line":7,"origin":"YOURS","typed":false},
              {"id":"Corp Nexus","address":"https://mirror.acceptance.invalid/repository/public/","addressFrom":"YOURS","kind":"basic","login":"builder","header":"","file":".m2/settings.xml","line":7,"origin":"YOURS","typed":false},
              {"id":"From Pom","address":"https://pom.acceptance.invalid/m/","addressFrom":"CHECKOUT","kind":"basic","login":"builder","header":"","file":".m2/settings.xml","line":9,"origin":"YOURS","typed":false}],
              "notOffered":[{"id":"old","reason":"it names no login","file":".m2/settings.xml","line":12,"origin":"YOURS"}],
              "secrets":{"Corp Nexus":"stub-secret-0123456789"}}}
            JSON
            for id in corp-nexus corp-nexus-mirror-acceptance-invalid; do porelo credentials forget "$id" > /dev/null 2>&1 || true; done
            """
        Then it exits zero
        Given a terminal on the machine
        When I run "porelo project init ~/package-draft/shop"
        Then the terminal shows "not offered: 'old'"
        And the terminal shows "'only the checkout names this address'"
        And the terminal shows "your credential 'corp-nexus'"
        And the terminal shows "[y/N, or another id]"
        When I type "y"
        Then the terminal shows "your credential 'corp-nexus-mirror-acceptance-invalid'"
        When I type "y"
        Then the terminal shows "stored the credential 'corp-nexus-mirror-acceptance-invalid'"
        When a script runs:
            """
            porelo credentials list | grep -c 'For: .*nexus.acceptance.invalid' | sed 's/^/first listed: /'
            porelo credentials list | grep -c 'For: .*mirror.acceptance.invalid' | sed 's/^/second listed: /'
            porelo credentials list | grep -c 'For: .*pom.acceptance.invalid' | sed 's/^/from the pom listed: /'
            for id in corp-nexus corp-nexus-mirror-acceptance-invalid; do porelo credentials forget "$id" > /dev/null 2>&1 || true; done
            rm -rf ~/package-draft
            """
        Then its output contains "first listed: 1"
        And its output contains "second listed: 1"
        And its output contains "from the pom listed: 0"
