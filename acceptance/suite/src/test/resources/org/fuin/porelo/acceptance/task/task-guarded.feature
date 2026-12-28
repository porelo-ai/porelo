# Reads porelo's printed form: the supply chain and the start's notices; the task's provider and the stub's refused domains are --json fields; its providers' hosts are read from the printed provider lines.
@slow @long
Feature: A task in a guarded project, from its image to what it hands back

    What a guarded task is promised, checked on a real container: the image it runs, the hardening it
    runs under, the credential it never sees, the names and ports it may reach, and the gate its work
    leaves by. Each layer between a project file and a packet has been wrong at least once - the
    package that ships the sets, the binary that reads them, the resolver that answers for them, the
    firewall rule that decides the port - and a unit test sees none of them together.

    The credential is fake and set by this suite's configuration. The provider rejects it, and that
    rejection is the proof that the broker swapped the task's token for it: a refusal from Porelo would
    mean the swap never happened. Every scenario starts a task of its own name, nearly all in one
    project, so its image is built once.

    Background:
        Given the suite runs as an unprivileged user
        And the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a project called "guarded" of class "guarded" whose project file also says:
            """
              run: |
                RUN apt-get update && apt-get install -y --no-install-recommends jq \
                    && rm -rf /var/lib/apt/lists/*
            egress:
              sets: [maven, git-hosting]
            """

    Scenario: the image carries the agent's tool at the version it pins, the project's tooling, and no root
        When a task called "image" is started in "guarded" for the "stub" agent and left running
        Then its output has a line matching "agent +stub .*"
        And its output has a line matching "snippet +2 lines from the project's image .guarded."
        When a script runs about the task:
            """
            image=$(podman container inspect --format '{{.ImageName}}' {task})
            pinned=$(porelo agents --supply-chain | awk '/^[^ ]/ { row = ($1 == "stub") } row && $1 == "installs:" { print $2 }')
            podman run --rm "$image" sh -c 'command -v porelo-stub-cli; command -v jq; echo "runs as $(whoami)"'
            running=$(podman run --rm "$image" porelo-stub-cli --version | awk '{ print $1 }')
            [ -n "$pinned" ] && [ "$running" = "$pinned" ] && echo "the tool is the pinned version" || echo "the image runs $running, the agent pins $pinned"
            """
        Then it exits zero
        And its output contains "/usr/local/bin/porelo-stub-cli"
        And its output contains "/usr/bin/jq"
        And its output contains "runs as agent"
        And its output contains "the tool is the pinned version"

    Scenario: the container holds no privilege, and the firewall was in place before it ran
        When a task called "hardened" is started in "guarded" for the "stub" agent and left running
        And a script runs about the task:
            """
            podman exec --user agent {task} sh -c 'grep -E "^(NoNewPrivs|CapEff):" /proc/self/status' | awk '{ print $1 $2 }'
            grep -q 'nft createRuntime ok' {state}/hooks.log && echo "the firewall hook ran when the container was created"
            # Closed is refused (1) or dropped until the limit (124); a probe that could not run is neither.
            podman exec --user agent {task} bash -c 'timeout 5 bash -c "echo > /dev/tcp/1.1.1.1/443"' 2>/dev/null; rc=$?
            case $rc in
              0) echo "an undeclared address is open" ;;
              1|124) echo "an undeclared address is closed" ;;
              *) echo "the probe could not run (exit $rc)" ;;
            esac
            # One attempt is one line, however often its SYN went out again in those five seconds; it read as two.
            sleep 1
            grep -c '"destination":"1.1.1.1","port":443' {state}/events.jsonl | sed 's/^/lines for the one attempt: /'
            # No rule opens an upstream resolver: asked directly, it carried data out in query names.
            up=$(awk '$1 == "nameserver" && $2 !~ /^127\./ && $2 !~ /:/ { print $2; exit }' /run/systemd/resolve/resolv.conf /etc/resolv.conf 2>/dev/null)
            [ -n "$up" ] && echo "this host names an upstream resolver"
            podman exec --user agent {task} bash -c "timeout 5 bash -c 'echo > /dev/tcp/$up/53'" 2>/dev/null; rc=$?
            case $rc in
              0) echo "the upstream resolver is open to the agent" ;;
              1|124) echo "the upstream resolver is closed to the agent" ;;
              *) echo "the resolver probe could not run (exit $rc)" ;;
            esac
            """
        Then its output contains "NoNewPrivs:1"
        And its output contains "CapEff:0000000000000000"
        And its output contains "the firewall hook ran when the container was created"
        And its output contains "lines for the one attempt: 1"
        And its output contains "this host names an upstream resolver"
        And its output contains "the upstream resolver is closed to the agent"
        And its output contains "an undeclared address is closed"

    Scenario: the agent is given a token worth nothing outside the task, and its broker redeems it
        When a task called "token" is started in "guarded" for the "stub" agent and left running
        # The variable's name and nothing of its value: a prefix is part of a secret.
        Then its output has a line matching "token +[A-Z0-9_]+"
        And its output does not contain "porelo_pt_"
        And the task's container environment does not contain the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        # Which service its prompts go to is the task's own record, answerable after the start has scrolled away.
        When a script runs "porelo task status {task} --json" about the task
        Then its JSON answer has "provider" equal to "provider-a"
        # The stub asks the provider at the address it was pointed at, with the token it was given.
        When the task's container runs:
            """
            echo "its broker: $PORELO_STUB_BASE_URL"
            porelo-stub-cli
            """
        Then its output has a line matching "its broker: http://host\.containers\.internal:[0-9]+"
        And its output contains "authentication_error"
        And its output does not contain "porelo:"
        And its output does not contain the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"

    Scenario: its broker and its gate serve this account alone, and a removed task's token is worth nothing
        When a task called "served" is started in "guarded" for the "stub" agent and left running
        # An account of this host's beside the person's own: one of those podman maps for it. The token goes to it
        # over standard input, so it is on no command line.
        And a script runs about the task:
            """
            cat > "$HOME/ask.py" <<'EOF'
            import socket, sys
            token = sys.stdin.read().strip()
            for what, port in zip(sys.argv[1::2], sys.argv[2::2]):
                got = b""
                try:
                    with socket.create_connection(("127.0.0.1", int(port)), 5) as one:
                        one.settimeout(10)
                        one.sendall(("GET /porelo-acceptance HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n"
                                     + ("Authorization: Bearer %s\r\nx-api-key: %s\r\n" % (token, token) if token else "")
                                     + "\r\n").encode())
                        got = one.recv(100)
                except socket.timeout:
                    got = b"HTTP/1.1 timeout"
                except (ConnectionResetError, BrokenPipeError):
                    pass
                print("%s: %s" % (what, got.split()[1].decode() if got else "closed unanswered"))
            EOF
            cat > "$HOME/many.py" <<'EOF'
            import socket, sys, time
            port, opened, until = int(sys.argv[1]), [], time.monotonic() + 8
            while time.monotonic() < until:
                while len(opened) < 2000:
                    one = socket.socket()
                    one.setblocking(False)
                    one.connect_ex(("127.0.0.1", port))
                    opened.append(one)
                time.sleep(0.5)
                for one in opened[:1000]:
                    one.close()
                del opened[:1000]
            print("2,000 at once: done")
            EOF
            another() { podman unshare setpriv --reuid 1000 --regid 1000 --clear-groups python3 -I "$@"; }
            word() { tr '\0' '\n' < "/proc/$(cut -d' ' -f1 {state}/"$1".pid)/cmdline" | grep -A1 -x -- --port | tail -n 1; }
            broker=$(word vault); gate=$(word gate)
            behind=$(ss -tlnpH "src 127.0.0.1" | grep "pid=$(cut -d' ' -f1 {state}/gate.pid)," | awk '{ sub(/.*:/, "", $4); print $4 }' | grep -vx "$gate" | head -n 1)
            ports=("broker" "$broker" "gate" "$gate" "gate's own port" "$behind")
            chmod 644 "$HOME/ask.py" "$HOME/many.py"
            echo "refused before anybody asked: $(cat {state}/vault.log {state}/gate.log | grep -c 'refused a connection')"
            python3 -I "$HOME/ask.py" "${ports[@]}" < /dev/null | sed 's/^/this account, no token: /'
            another -c "$(cat "$HOME/ask.py")" "${ports[@]}" < {state}/vault.token | sed 's/^/another account: /'
            grep -q 'refused a connection of another account, uid [0-9]' {state}/vault.log && echo "vault.log names the other account"
            grep -q 'refused a connection of another account, uid [0-9]' {state}/gate.log && echo "gate.log names the other account"
            another -c "$(cat "$HOME/many.py")" "$broker" & many=$!
            sleep 2
            case "$(podman exec --user agent {task} porelo-stub-cli 2>&1)" in
                *porelo:*) echo "beside them: refused" ;;
                *authentication_error*) echo "beside them: the agent's request is passed on" ;;
                *) echo "beside them: no answer" ;;
            esac
            wait $many
            kill -0 "$(cut -d' ' -f1 {state}/vault.pid)" && echo "the broker still runs"
            old=$(cat {state}/vault.token)
            porelo task remove {task} --force >/dev/null 2>&1
            timeout 600 porelo task start served --project guarded --repository guarded --agent stub --detach --clearance deny >/dev/null 2>&1; echo "started again: $?"
            printf '%s\n' "$old" | python3 -I "$HOME/ask.py" "the removed task's token" "$(word vault)"
            [ "$old" = "$(cat {state}/vault.token)" ] && echo "the token is the same" || echo "the token is another"
            rm -f "$HOME/ask.py" "$HOME/many.py"
            """
        Then its output contains "refused before anybody asked: 0"
        And its output contains "this account, no token: broker: 401"
        And its output contains "this account, no token: gate: 401"
        And its output contains "this account, no token: gate's own port: 401"
        And its output contains "another account: broker: closed unanswered"
        And its output contains "another account: gate: closed unanswered"
        And its output contains "another account: gate's own port: closed unanswered"
        And its output contains "vault.log names the other account"
        And its output contains "gate.log names the other account"
        And its output contains "2,000 at once: done"
        And its output contains "beside them: the agent's request is passed on"
        And its output contains "the broker still runs"
        And its output contains "started again: 0"
        And its output contains "the removed task's token: 401"
        And its output contains "the token is another"

    Scenario: every name the agent asks for is one it declared, and the one it declared refused stays refused
        When a task called "names" is started in "guarded" for the "stub" agent and left running
        And the task's container runs:
            """
            porelo-stub-cli
            """
        Then its output contains "stub: example.com resolved"
        And its output contains "stub: example.net refused"
        # A resolver appends its search domains to an unqualified lookup; the same query must not read as
        # an undeclared name. What the agent declares refused, and what it reaches through its broker,
        # are left out on purpose - both are absent from what it may resolve by design.
        When a script runs about the task:
            """
            sleep 2
            search=$(podman exec --user agent {task} sed -n 's/^search //p' /etc/resolv.conf)
            refused=$(porelo agents --json | python3 -c 'import json,sys; a=next(a for a in json.load(sys.stdin)["agents"] if a["name"] == "stub"); print("\n".join(a["refusedDomains"]))') \
                && [ -n "$refused" ] || echo "porelo agents --json named no refusedDomains"
            # The hosts its providers reach through the broker are no field of agents --json: they are
            # read from the printed provider lines, as the form this file keeps.
            hosts=$(porelo agents --verbose | awk '/^[^ ]/ { row = ($1 == "stub") }
                row && $1 == "provider:" { for (i = 1; i < NF; i++) if ($i == "->") print $(i + 1) }')
            allowed="$refused $hosts"
            awk '$NF == "refused" { print tolower($3) }' {state}/resolver.log | sort -u | while read -r name; do
                for suffix in $search; do name=${name%."${suffix%.}"}; done
                case "$name" in *.local|*.localdomain) continue ;; esac
                if printf '%s\n' $allowed | grep -qxF "$name"; then echo "refused on purpose: $name"; else echo "undeclared: $name"; fi
            done
            """
        Then it exits zero
        And its output contains "refused on purpose: example.net"
        And its output does not contain "undeclared:"
        And its output does not contain "named no refusedDomains"

    Scenario: the start says which set granted each host, and warns that a forge is reachable
        Given the account's other forge adapters are set aside
        And the stub forge adapter describes "codeberg.org" as its forge's host, labelled "Stub forge"
        When a task called "report" is started in "guarded" for the "stub" agent and left running
        Then its output has a line matching "repo\.maven\.apache\.org +set maven"
        And its output has a line matching "codeberg\.org +set git-hosting"
        And its output has a line matching "example\.net +refused on purpose by agent stub"
        And its output contains "Stub forge (codeberg.org) is reachable, so the gate now rests on this container holding no credential"

    Scenario: a declared host resolves and answers on 443, and nothing else does
        # The one that answers is the project's own package server, which a build needs anyway: a foreign site's load is
        # no fault of the guard's.
        Given a project called "answering" of class "guarded" whose project file also says:
            """
            egress:
              sets: [git-hosting]
              domains: [fuinorg.jfrog.io]
            """
        When a task called "ports" is started in "answering" for the "stub" agent and left running
        And a script runs about the task:
            """
            for host in codeberg.org pypi.org; do
                podman exec --user agent {task} getent ahostsv4 "$host" | awk -v host="$host" '{ print host " resolves to " $1; found = 1; exit } END { exit !found }' \
                    || echo "$host does not resolve"
            done
            # Open is a finished handshake: how long the site takes for its page says nothing here.
            podman exec --user agent {task} curl -sk -o /dev/null --max-time 10 -w '%{time_appconnect}' https://fuinorg.jfrog.io/ | grep -q '[1-9]' \
                && echo "fuinorg.jfrog.io:443: open" || echo "fuinorg.jfrog.io:443: closed"
            # Closed is refused (1) or dropped until the limit (124), whatever the port speaks. The address is that of the
            # server that has just answered, so nothing but the guard closes it.
            real=$(getent ahostsv4 fuinorg.jfrog.io | awk '{ print $1; exit }')
            for place in codeberg.org:22 codeberg.org:8443 "$real:443"; do
                podman exec --user agent {task} timeout 5 bash -c "echo > /dev/tcp/${place%:*}/${place##*:}" 2>/dev/null; rc=$?
                case $rc in 0) echo "$place: open" ;; 1|124) echo "$place: closed" ;; *) echo "$place: could not be tried ($rc)" ;; esac
            done | sed "s/$real/the server's own address/"
            """
        # The one address its proxy is at, whatever the name.
        Then its output contains "codeberg.org resolves to 127.0.0.2"
        And its output contains "pypi.org does not resolve"
        And its output contains "fuinorg.jfrog.io:443: open"
        # So no push goes around the gate.
        And its output contains "codeberg.org:22: closed"
        And its output contains "codeberg.org:8443: closed"
        And its output contains "the server's own address:443: closed"

    Scenario: a running task is widened and narrowed without a restart, in its resolver and its proxy
        When a task called "widened" is started in "guarded" for the "stub" agent and left running
        And a script runs about the task:
            """
            podman exec --user agent {task} getent hosts fuinorg.jfrog.io >/dev/null && echo "before: resolves" || echo "before: does not resolve"
            porelo shield egress --task {task} --add-domain fuinorg.jfrog.io
            podman exec --user agent {task} getent hosts fuinorg.jfrog.io >/dev/null && echo "widened: resolves" || echo "widened: does not resolve"
            reach() { podman exec --user agent {task} curl -sk -o /dev/null --max-time 12 --resolve fuinorg.jfrog.io:443:127.0.0.2 -w '%{time_appconnect}' https://fuinorg.jfrog.io/ | grep -q '[1-9]' && echo "$1: let through" || echo "$1: closed"; }
            reach "widened, at the first connection"
            porelo shield egress --task {task} --remove-domain fuinorg.jfrog.io --dry-run
            podman exec --user agent {task} getent hosts fuinorg.jfrog.io >/dev/null && echo "after a dry run: resolves" || echo "after a dry run: does not resolve"
            porelo shield egress --task {task} --remove-domain fuinorg.jfrog.io
            podman exec --user agent {task} getent hosts fuinorg.jfrog.io >/dev/null && echo "narrowed: resolves" || echo "narrowed: does not resolve"
            reach "narrowed"
            """
        Then it exits zero
        And its output contains "before: does not resolve"
        And its output contains "widened: resolves"
        And its output contains "widened, at the first connection: let through"
        And its output contains "after a dry run: resolves"
        And its output contains "narrowed: does not resolve"
        And its output contains "narrowed: closed"
        # What narrowing leaves alone, said out loud, because somebody will assume otherwise.
        And its output contains "runs to its end"

    Scenario: the agent's work leaves through the gate, which nothing off this machine can reach
        When a task called "handed" is started in "guarded" for the "stub" agent and left running
        And a script runs about the task:
            """
            podman exec --user agent {task} sh -c 'cd /workspace && test -d .git && git remote get-url porelo' && echo "the workspace has a remote to the gate"
            podman exec --user agent {task} sh -c 'cd /workspace && git -c user.email=agent@localhost -c user.name=agent commit -q --allow-empty -m "acceptance: work from the agent" && timeout 30 git push -q porelo HEAD:"$PORELO_TASK_REF"' \
                && echo "the push went through"
            porelo gate pending --project guarded
            port=$(podman exec --user agent {task} sh -c 'cd /workspace && git remote get-url porelo' | sed -n 's|.*:\([0-9]*\)/.*|\1|p')
            # Java binds a dual-stack socket, so loopback reads as [::ffff:127.0.0.1] here.
            ss -ltnH "sport = :$port" | grep -qE '(127\.0\.0\.1|\[::1\]|\[::ffff:127\.0\.0\.1\]):'"$port" \
                && echo "the gate listens on loopback only" || ss -ltnH "sport = :$port"
            lan=$(ip -4 -o route get 1.1.1.1 | sed -n 's/.* src \([0-9.]*\).*/\1/p')
            timeout 5 bash -c "echo > /dev/tcp/$lan/$port" 2>/dev/null && echo "the gate answers on $lan" || echo "the gate does not answer on the network"
            """
        Then its output contains "the workspace has a remote to the gate"
        And its output contains "the push went through"
        And its output contains "acceptance: work from the agent"
        And its output contains "the gate listens on loopback only"
        And its output contains "the gate does not answer on the network"

    Scenario: a stopped task holding work nobody pushed is not removed until somebody means it
        When a task called "holding" is started in "guarded" for the "stub" agent and left running
        And a script runs about the task:
            """
            podman exec --user agent {task} sh -c 'cd /workspace && git -c user.email=agent@localhost -c user.name=agent commit -q --allow-empty -m "acceptance: never pushed"'
            porelo task stop {task} >/dev/null 2>&1
            podman container exists {task} && echo "stopping kept it"
            porelo task remove {task}
            podman container exists {task} && echo "a plain remove kept it"
            porelo task remove {task} --force >/dev/null 2>&1
            podman container exists {task} || echo "--force removed it"
            """
        Then its output contains "stopping kept it"
        And its output contains "never reached the gate"
        And its output contains "a plain remove kept it"
        And its output contains "--force removed it"

    Scenario: a running task's clearance is previewed, and asking for what it has changes nothing
        When a task called "cleared" is started in "guarded" for the "stub" agent and left running
        And a script runs "porelo task clearance {task} allow --dry-run" about the task
        Then it exits zero
        And its output contains "would change clearance deny -> allow"
        When a script runs "porelo task clearance {task} deny" about the task
        Then it exits zero
        And its output contains "clearance already deny, unchanged"

    Scenario: a start whose tree holds a private key is refused before any container, where the project says refuse
        # The key's header is put together here, so this file is no finding of any scanner.
        When a script runs:
            """
            cd ~/guarded
            sed -i 's/^  security_class: "guarded"$/&\n  secrets: "refuse"/' project.yml
            mkdir -p deploy && printf '%s\n' "-----BEGIN OPENSSH ""PRIVATE KEY-----" "b3BlbnNzaC1rZXkt" > deploy/key
            git add -A && git commit -q -m "a key"
            # Every scenario makes "guarded" afresh, a history of its own, and its mirror outlives
            # the scenario: the start follows a checkout only forward and keeps a mirror that went
            # another way (2026-11-14), so an earlier scenario's would be scanned. Seeded afresh here.
            rm -rf -- "${XDG_DATA_HOME:-$HOME/.local/share}/porelo/mirrors/guarded.git"
            timeout 600 porelo task start keyed --project guarded --repository guarded --agent stub --detach --clearance deny 2>&1
            echo "start exit $?"
            podman ps -a --format '{{.Names}}' | grep -c 'keyed' | sed 's/^/containers: /'
            # The refused start is left unfinished, and that holds the project against its removal.
            porelo task remove porelo-guarded_keyed --force >/dev/null 2>&1
            """
        Then its output contains "secret         deploy/key:1  looks like a private key; the agent can read it"
        And its output contains "(secrets: refuse)"
        And its output contains "start exit 65"
        And its output contains "containers: 0"
        And its output does not contain "b3BlbnNzaC1rZXkt"
