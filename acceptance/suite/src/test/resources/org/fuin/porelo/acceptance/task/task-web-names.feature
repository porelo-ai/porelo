# Reads porelo's printed form: the lines of the task's own logs, which are no --json answer.
@slow @long
Feature: A task reaches the web by the names it declared, through a resolver and a proxy of its own

    The task's resolver answers a declared name with the one address its connections come to the
    proxy at, and the proxy lets a connection through by the name in it. An address opens nothing by
    itself: another name at a declared name's address is another name. Both run on this host, for this
    task alone, and are gone with it. Nothing in the task is told of a proxy.

    Background:
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"

    Scenario: every package tool and git reach their declared hosts, and none is given a proxy setting
        Given a project called "webtools" of class "guarded" whose project file also says:
            """
              run: |
                RUN apt-get update && apt-get install -y --no-install-recommends \
                      maven npm python3-pip golang-go cargo \
                    && rm -rf /var/lib/apt/lists/*
            egress:
              domains:
                - repo.maven.apache.org
                - registry.npmjs.org
                - pypi.org
                - files.pythonhosted.org
                - proxy.golang.org
                - sum.golang.org
                - index.crates.io
                - static.crates.io
                - azure.archive.ubuntu.com
                - salsa.debian.org
            """
        When a task called "tools" is started in "webtools" for the "stub" agent and left running
        And the task's container runs:
            """
            env | grep -i '_proxy=' || echo "no proxy is set"
            work=$(mktemp -d) && cd "$work" || exit 1
            # Each says what it got, or its last lines, so a failure here names its tool.
            tried() { name=$1; shift; if "$@" > "$work/$name.log" 2>&1; then echo "$name: fetched"; else echo "$name: failed"; tail -n 5 "$work/$name.log"; fi; }
            in_go() { mkdir go && cd go && export GOPATH="$work/gopath" GOTOOLCHAIN=local && go mod init example.test/x && go mod download golang.org/x/text@v0.14.0; }
            in_cargo() { export CARGO_HOME="$work/cargo-home"; cargo new --vcs none fetching && cd fetching && cargo add itoa@1.0.10 && cargo fetch; }
            in_npm() { mkdir npm && cd npm && npm install --cache "$work/npm-cache" --no-audit --no-fund is-number@7.0.0; }
            tried maven mvn -B -Dmaven.repo.local="$work/m2" dependency:get -Dartifact=org.apache.commons:commons-lang3:3.14.0
            (tried npm in_npm)
            tried pip pip install --no-cache-dir --target "$work/pip" six==1.16.0
            (tried go in_go)
            (tried cargo in_cargo)
            tried git git clone --depth 1 https://salsa.debian.org/debian/hello.git
            """
        Then its output contains "no proxy is set"
        And its output contains "maven: fetched"
        And its output contains "npm: fetched"
        And its output contains "pip: fetched"
        And its output contains "go: fetched"
        And its output contains "cargo: fetched"
        And its output contains "git: fetched"
        # Over plain HTTP, and as the container's root, whom the proxy tells from nobody else.
        When a script runs about the task:
            """
            podman exec --user root {task} apt-get update 2>&1 | tail -n 3
            podman exec --user root {task} sh -c 'ls /var/lib/apt/lists | grep -q InRelease' && echo "apt-get: fetched"
            grep -E ' http azure\.archive\.ubuntu\.com allowed: ' {state}/proxy.log | head -n 1 | sed 's/^[^ ]* /logged: /'
            """
        Then its output contains "apt-get: fetched"
        And its output contains "logged: http azure.archive.ubuntu.com allowed: "

    Scenario: another name at a declared name's address is closed, and nobody is asked about it
        Given a project called "webnames" of class "guarded" whose project file also says:
            """
            egress:
              domains: [salsa.debian.org]
            """
        When a task called "second" is started in "webnames" for the "stub" agent and left running
        And a script runs about the task:
            """
            in_task() { podman exec --user agent {task} "$@"; }
            # Open once TLS with the host stands: how long its page takes is the host's own matter.
            in_task curl -s -o /dev/null --max-time 20 -w '%{time_appconnect}' https://salsa.debian.org/ | grep -q '[1-9]' && echo "the declared name is reached"
            timeout 25 porelo shield subscribe --socket {state}/clearance.sock --count 1 > "$HOME/asked.txt" 2>&1 & asking=$!
            sleep 2
            # At the address the task was told, which is its proxy's.
            address=$(in_task getent ahostsv4 salsa.debian.org | awk '{ print $1; exit }')
            in_task curl -sk -o /dev/null --max-time 10 --resolve "undeclared.example:443:$address" https://undeclared.example/ \
                && echo "a second name at its address is open" || echo "a second name at its address is closed"
            # And at the address the name really has, which this host is asked for.
            real=$(getent ahostsv4 salsa.debian.org | awk '{ print $1; exit }')
            in_task curl -sk -o /dev/null --max-time 5 --resolve "salsa.debian.org:443:$real" -w '%{time_appconnect}' https://salsa.debian.org/ | grep -q '[1-9]' \
                && echo "its real address is open" || echo "its real address is closed"
            wait "$asking"
            grep -E ' tls undeclared\.example refused: ' {state}/proxy.log | head -n 1 | sed 's/^[^ ]* /logged: /'
            grep -c undeclared.example {state}/events.jsonl "$HOME/asked.txt" | sed 's|.*/||; s/^/named in /'
            grep -qF "$real" "$HOME/asked.txt" && echo "the bare address is asked about"
            rm -f "$HOME/asked.txt"
            """
        Then its output contains "the declared name is reached"
        And its output contains "a second name at its address is closed"
        And its output contains "its real address is closed"
        And its output contains "logged: tls undeclared.example refused: the task may not reach this name"
        And its output contains "named in events.jsonl:0"
        And its output contains "named in asked.txt:0"
        And its output contains "the bare address is asked about"

    Scenario: git over ssh to a declared host is closed, on 22 and on 443
        Given a project called "webnames" of class "guarded" whose project file also says:
            """
            egress:
              domains: [salsa.debian.org]
            """
        When a task called "ssh" is started in "webnames" for the "stub" agent and left running
        And a script runs about the task:
            """
            for port in 22 443; do
                said=$(podman exec --user agent {task} bash -c "exec 3<>/dev/tcp/salsa.debian.org/$port && printf 'SSH-2.0-probe\r\n' >&3 && timeout 10 head -c 3 <&3" 2>/dev/null)
                echo "ssh on $port: ${said:-closed}"
            done
            grep -E ' tls - refused: ' {state}/proxy.log | head -n 1 | sed 's/^[^ ]* /logged: /'
            """
        Then its output contains "ssh on 22: closed"
        And its output contains "ssh on 443: closed"
        And its output contains "logged: tls - refused: it is no TLS"

    Scenario Outline: a task of class <class> reaches its own ports on this host and no other
        Given a project called "ports-<class>" of class "<class>" whose project file also says:
            """
            egress:
              host_services: [forge.host-service.test]
            """
        When a task called "ports" is started in "ports-<class>" for the "stub" agent and left running
        And a script runs about the task:
            """
            pid=$(cut -d' ' -f1 {state}/egress.pid)
            port() { tr '\0' '\n' < "/proc/$pid/cmdline" | grep -A1 -x -- "--$1-port" | tail -n 1; }
            # Closed is dropped until the limit (124) or refused (1); a probe that could not run is neither.
            tried() {
                podman exec --user agent {task} timeout 5 bash -c "echo > /dev/tcp/$2/$3" 2>/dev/null; rc=$?
                case $rc in 0) echo "$1: open" ;; 1|124) echo "$1: closed" ;; *) echo "$1: could not be tried ($rc)" ;; esac
            }
            coproc OWN { exec python3 -I -c 'import socket,sys; s=socket.create_server(("127.0.0.1",0)); print(s.getsockname()[1], flush=True); sys.stdin.read()'; }
            read -r -t 10 other <&"${OWN[0]}"
            tried "its resolver" 169.254.1.2 "$(port resolver)"
            tried "its lookups" 169.254.1.2 "$(port lookup)"
            tried "its proxy" 169.254.1.2 "$(port https)"
            tried "its broker" 169.254.1.2 "$(tr '\0' '\n' < "/proc/$(cut -d' ' -f1 {state}/vault.pid)/cmdline" | grep -A1 -x -- --port | tail -n 1)"
            tried "another port of this host" 169.254.1.2 "$other"
            podman exec --user agent {task} getent ahostsv4 forge.host-service.test | awk '{ print "the host service is " $1; exit }'
            podman exec --user agent {task} dig +noall +comments undeclared.example | grep -o 'status: [A-Z]*' | sed 's/^/an undeclared name: /'
            """
        Then its output contains "its resolver: open"
        And its output contains "its lookups: open"
        And its output contains "its proxy: <proxy>"
        And its output contains "its broker: open"
        And its output contains "another port of this host: closed"
        And its output contains "the host service is 169.254.1.2"
        And its output contains "an undeclared name: status: NXDOMAIN"

        Examples:
            | class   | proxy  |
            | guarded | open   |

        @offline-task
        Examples:
            | class   | proxy  |
            | offline | closed |

    Scenario: two tasks at once do not reach each other's ports, and nothing of either outlives it
        Given a project called "webpair" of class "guarded" whose project file also says:
            """
            egress:
              domains: [salsa.debian.org]
            """
        When a task called "one" is started in "webpair" for the "stub" agent and left running
        And a task called "two" is started in "webpair" for the "stub" agent and left running
        And a script runs about the task:
            """
            states=$(dirname {state})
            pid_of() { cut -d' ' -f1 "$states/porelo-webpair_$1/egress.pid"; }
            port() { tr '\0' '\n' < "/proc/$(pid_of "$1")/cmdline" | grep -A1 -x -- "--$2-port" | tail -n 1; }
            for kind in resolver lookup http https; do
                podman exec --user agent {task} timeout 5 bash -c "echo > /dev/tcp/169.254.1.2/$(port one $kind)" 2>/dev/null; rc=$?
                case $rc in 0) echo "the other's $kind: open" ;; 1|124) echo "the other's $kind: closed" ;; *) echo "the other's $kind: could not be tried ($rc)" ;; esac
            done
            of() { tr '\0' '\n' < "/proc/$(cut -d' ' -f1 "$states/porelo-webpair_$1/$2.pid")/cmdline" | grep -A1 -x -- "$3" | tail -n 1; }
            podman exec --user agent {task} timeout 5 bash -c "echo > /dev/tcp/169.254.1.2/$(of one vault --port)" 2>/dev/null; rc=$?
            case $rc in 0) echo "the other's broker: open" ;; 1|124) echo "the other's broker: closed" ;; *) echo "the other's broker: could not be tried ($rc)" ;; esac
            both="$(of one ports --tcp),$(of two ports --tcp)"
            echo "held by the two: $(echo "$both" | tr ',' '\n' | wc -l), of them different: $(echo "$both" | tr ',' '\n' | sort -u | wc -l)"
            one=$(pid_of one); two=$(pid_of two)
            ports_one="$(port one resolver) $(port one lookup) $(port one http) $(port one https)"
            ports_two="$(port two resolver) $(port two lookup) $(port two http) $(port two https)"
            left() {
                kill -0 "$2" 2>/dev/null && echo "$1: its program was left" || echo "$1: no program was left"
                for p in $3; do ss -ltunH "sport = :$p" | grep -q . && echo "$1: port $p was left"; done
                echo "$1: its ports were looked at"
            }
            porelo task stop porelo-webpair_one >/dev/null 2>&1
            left "stopped" "$one" "$ports_one"
            podman exec --user agent {task} curl -s -o /dev/null --max-time 20 -w '%{time_appconnect}' https://salsa.debian.org/ | grep -q '[1-9]' && echo "the other task still reaches its host"
            porelo task remove {task} --force >/dev/null 2>&1
            left "removed" "$two" "$ports_two"
            """
        Then its output contains "the other's resolver: closed"
        And its output contains "the other's lookup: closed"
        And its output contains "the other's http: closed"
        And its output contains "the other's https: closed"
        And its output contains "the other's broker: closed"
        And its output contains "held by the two: 12, of them different: 12"
        And its output contains "stopped: no program was left"
        And its output contains "stopped: its ports were looked at"
        And its output contains "the other task still reaches its host"
        And its output contains "removed: no program was left"
        And its output contains "removed: its ports were looked at"
        And its output does not contain ": port "

    Scenario: a task whose resolver and proxy were ended has no way to the web, and comes back with them
        Given a project called "webended" of class "guarded" whose project file also says:
            """
            egress:
              domains: [salsa.debian.org]
            """
        When a task called "ended" is started in "webended" for the "stub" agent and left running
        And a script runs about the task:
            """
            # Open once TLS with the host stands: how long its page takes is the host's own matter.
            reach() { podman exec --user agent {task} curl -sk -o /dev/null --max-time 10 -w '%{time_appconnect}' "$@" https://salsa.debian.org/ | grep -q '[1-9]' && echo "$said: open" || echo "$said: closed"; }
            said=before; reach
            real=$(getent ahostsv4 salsa.debian.org | awk '{ print $1; exit }')
            kill "$(cut -d' ' -f1 {state}/egress.pid)"; sleep 2
            said="ended, by name"; reach
            said="ended, at the proxy"; reach --resolve salsa.debian.org:443:127.0.0.2
            said="ended, at its real address"; reach --resolve "salsa.debian.org:443:$real"
            porelo task stop {task} >/dev/null 2>&1
            porelo task start {task} --detach --json >/dev/null 2>&1; echo "resumed: $?"
            said=resumed; reach
            """
        Then its output contains "before: open"
        And its output contains "ended, by name: closed"
        And its output contains "ended, at the proxy: closed"
        And its output contains "ended, at its real address: closed"
        And its output contains "resumed: 0"
        And its output contains "resumed: open"

    Scenario: a task's lookups are answered whatever ports other programs of this host hold
        Given a project called "webports" of class "guarded" whose project file also says:
            """
            egress:
              domains: [salsa.debian.org]
            """
        When a task called "asking" is started in "webports" for the "stub" agent and left running
        And a script runs about the task:
            """
            # What the task sends leaves it from one of twenty ports, and other programs of this host have them all.
            pid=$(podman inspect --format '{{.State.Pid}}' {task})
            podman unshare nsenter --target "$pid" --net sh -c 'echo "45000 45019" > /proc/sys/net/ipv4/ip_local_port_range'
            podman exec --user agent {task} cat /proc/sys/net/ipv4/ip_local_port_range | tr '\t' ' ' | sed 's/^/source ports: /'
            cat > "$HOME/hold.py" <<'EOF'
            import errno, socket, sys
            held = []
            for port in range(45000, 45020):
                for kind in (socket.SOCK_STREAM, socket.SOCK_DGRAM):
                    one = socket.socket(socket.AF_INET, kind)
                    held.append(one)
                    try:
                        one.bind(("127.0.0.1", port))
                    except OSError as failed:
                        # Another program has it already, which serves as well.
                        if failed.errno != errno.EADDRINUSE:
                            raise
            print("all held", flush=True)
            sys.stdin.read()
            EOF
            coproc HOLD { exec python3 -I "$HOME/hold.py"; }
            read -r -t 10 said <&"${HOLD[0]}"; echo "on this host: $said"
            # Fewer than there are ports, since each stays taken in the task for a minute after its lookup.
            podman exec --user agent {task} sh -c 'for i in $(seq 1 15); do dig +tries=1 +time=2 +short salsa.debian.org A; done' > "$HOME/answers.txt"
            echo "answered: $(grep -c -x -F 127.0.0.2 "$HOME/answers.txt") of 15"
            rm -f "$HOME/hold.py" "$HOME/answers.txt"
            """
        Then its output contains "source ports: 45000 45019"
        And its output contains "on this host: all held"
        And its output contains "answered: 15 of 15"

    Scenario: no other account takes a port of a task whose helpers ended, and what holds the ports comes back
        Given a project called "webheld" of class "guarded" whose project file also says:
            """
            egress:
              domains: [salsa.debian.org]
            """
        And a daemon of this scenario's own
        When a task called "held" is started in "webheld" for the "stub" agent and left running
        And a script runs about the task:
            """
            word() { tr '\0' '\n' < "/proc/$(cut -d' ' -f1 {state}/ports.pid)/cmdline" | grep -A1 -x -- "$1" | tail -n 1; }
            tcp=$(word --tcp)
            lookup=$(tr '\0' '\n' < "/proc/$(cut -d' ' -f1 {state}/egress.pid)/cmdline" | grep -A1 -x -- --lookup-port | tail -n 1)
            # The provider refuses this suite's made-up key; the broker's own refusal of a token says "porelo:".
            asked() {
                case "$(podman exec --user agent {task} porelo-stub-cli 2>&1)" in
                    *porelo:*) echo "$1: its broker refuses its token" ;;
                    *authentication_error*) echo "$1: its broker passes its request on" ;;
                    *) echo "$1: its broker does not answer" ;;
                esac
            }
            asked "at first"
            echo "held ports: $(echo "$tcp" | tr ',' '\n' | wc -l)"
            cat > "$HOME/take.py" <<'EOF'
            import itertools, os, socket, sys
            print("as another account" if os.getuid() == 1000 else "as this account")
            def bound(address, port, options):
                with socket.socket() as tried:
                    for option in options:
                        tried.setsockopt(socket.SOL_SOCKET, option, 1)
                    try:
                        tried.bind((address, port))
                        tried.listen()
                        return True
                    except OSError:
                        return False
            both = (socket.SO_REUSEADDR, socket.SO_REUSEPORT)
            took = []
            print("a free port is taken" if bound("127.0.0.1", 0, both) else "nothing could be tried")
            for port in sys.argv[1].split(","):
                for count in range(3):
                    for options in itertools.combinations(both, count):
                        for address in ("127.0.0.1", "0.0.0.0"):
                            if bound(address, int(port), options):
                                took.append(port)
            print("took " + ", ".join(took) if took else "took none")
            EOF
            # An account of this host's beside the person's own: one of those podman maps for it.
            other() { podman unshare setpriv --reuid 1000 --regid 1000 --clear-groups python3 -I - "$tcp" < "$HOME/take.py" | sed "s/^/$1: /"; }
            # Bound without listening, beside the resolver: the holder and, from its next look on, porelod.
            for i in $(seq 1 90); do [ "$(ss -tanHB "sport = :$lookup" | wc -l)" -ge 2 ] && break; sleep 1; done
            echo "holders of the lookups' port: $(ss -tanHB "sport = :$lookup" | wc -l)"
            other "all run"
            kill "$(cut -d' ' -f1 {state}/egress.pid)" "$(cut -d' ' -f1 {state}/gate.pid)" "$(cut -d' ' -f1 {state}/vault.pid)"; sleep 2
            other "helpers ended"
            podman exec --user agent {task} curl -sk -o /dev/null --max-time 10 -w '%{time_appconnect}' https://salsa.debian.org/ | grep -q '[1-9]' && echo "ended: open" || echo "ended: closed"
            held=$(cut -d' ' -f1 {state}/ports.pid)
            kill "$held"; sleep 2
            other "its holder ended too"
            for i in $(seq 1 90); do
                now=$(cut -d' ' -f1 {state}/ports.pid)
                [ "$now" != "$held" ] && kill -0 "$now" 2>/dev/null && break
                sleep 1
            done
            [ "$now" != "$held" ] && kill -0 "$now" 2>/dev/null && echo "the ports have a holder again"
            porelo task stop {task} >/dev/null 2>&1
            porelo task start {task} --detach --json >/dev/null 2>&1; echo "resumed: $?"
            podman exec --user agent {task} curl -sk -o /dev/null --max-time 20 -w '%{time_appconnect}' https://salsa.debian.org/ | grep -q '[1-9]' && echo "resumed: open"
            podman exec --user agent --workdir /workspace {task} git ls-remote origin >/dev/null 2>&1 && echo "resumed: its gate answers"
            asked resumed
            before=$(sha256sum < {state}/vault.token)
            porelo task stop {task} >/dev/null 2>&1
            : > {state}/vault.token
            porelo task start {task} --detach --json >/dev/null 2>&1; echo "resumed without its token file: $?"
            [ "$(sha256sum < {state}/vault.token)" = "$before" ] && echo "its token was put back"
            asked "with its token put back"
            rm -f "$HOME/take.py"
            """
        Then its output contains "held ports: 6"
        And its output contains "holders of the lookups' port: 2"
        And its output contains "all run: as another account"
        And its output contains "all run: a free port is taken"
        And its output contains "all run: took none"
        And its output contains "helpers ended: took none"
        And its output contains "ended: closed"
        And its output contains "its holder ended too: took none"
        And its output contains "the ports have a holder again"
        And its output contains "resumed: 0"
        And its output contains "resumed: open"
        And its output contains "resumed: its gate answers"
        # At the address and with the token its container was made with: a broker on another port or with a new token
        # passes nothing on.
        And its output contains "at first: its broker passes its request on"
        And its output contains "resumed: its broker passes its request on"
        And its output contains "resumed without its token file: 0"
        And its output contains "its token was put back"
        And its output contains "with its token put back: its broker passes its request on"

    Scenario Outline: an undeclared name stays closed while clearance is <mode>
        Given a project called "webmodes" of class "guarded" whose project file also says:
            """
            egress:
              domains: [salsa.debian.org]
            """
        When a task called "mode-<mode>" is started in "webmodes" for the "stub" agent and left running
        And a script runs about the task:
            """
            porelo task clearance {task} <mode>
            podman exec --user agent {task} getent hosts example.org >/dev/null && echo "it resolves" || echo "it does not resolve"
            podman exec --user agent {task} curl -sk -o /dev/null --max-time 10 --resolve example.org:443:127.0.0.2 https://example.org/ \
                && echo "it is open" || echo "it is closed"
            """
        Then its output contains "it does not resolve"
        And its output contains "it is closed"

        Examples:
            | mode  |
            | allow |
            | off   |
