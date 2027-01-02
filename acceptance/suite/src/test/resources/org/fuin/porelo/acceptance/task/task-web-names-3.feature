# Reads porelo's printed form: the lines of the task's own logs, which are no --json answer.
@slow @long
Feature: A task reaches the web by the names it declared, through a resolver and a proxy of its own (part 3)

    The task's resolver answers a declared name with the one address its connections come to the
    proxy at, and the proxy lets a connection through by the name in it. An address opens nothing by
    itself: another name at a declared name's address is another name. Both run on this host, for this
    task alone, and are gone with it. Nothing in the task is told of a proxy.

    Background:
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"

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
            # gVisor takes them from a range of its own, set inside; elsewhere nothing in the task may write there.
            podman exec --user root {task} sh -c 'echo "45000 45019" > /proc/sys/net/ipv4/ip_local_port_range' 2>/dev/null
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
              domains: [fuinorg.jfrog.io]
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
            podman exec --user agent {task} curl -sk -o /dev/null --max-time 10 -w '%{time_appconnect}' https://fuinorg.jfrog.io/ | grep -q '[1-9]' && echo "ended: open" || echo "ended: closed"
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
            told=$(porelo task start {task} --detach --json 2>&1); rc=$?
            [ "$rc" = 0 ] || printf '%s\n' "$told"
            echo "resumed: $rc"
            podman exec --user agent {task} curl -sk -o /dev/null --max-time 20 -w '%{time_appconnect}' https://fuinorg.jfrog.io/ | grep -q '[1-9]' && echo "resumed: open"
            podman exec --user agent --workdir /workspace {task} git ls-remote origin >/dev/null 2>&1 && echo "resumed: its gate answers"
            asked resumed
            before=$(sha256sum < {state}/vault.token)
            porelo task stop {task} >/dev/null 2>&1
            : > {state}/vault.token
            told=$(porelo task start {task} --detach --json 2>&1); rc=$?
            [ "$rc" = 0 ] || printf '%s\n' "$told"
            echo "resumed without its token file: $rc"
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
