# Reads porelo's printed form: the lines of the task's own logs, which are no --json answer.
@slow @long
Feature: A task reaches the web by the names it declared, through a resolver and a proxy of its own (part 2)

    The task's resolver answers a declared name with the one address its connections come to the
    proxy at, and the proxy lets a connection through by the name in it. An address opens nothing by
    itself: another name at a declared name's address is another name. Both run on this host, for this
    task alone, and are gone with it. Nothing in the task is told of a proxy.

    Background:
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"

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

        Examples:
            | class   | proxy  |
            | offline | closed |

    Scenario: two tasks at once do not reach each other's ports, and nothing of either outlives it
        Given a project called "webpair" of class "guarded" whose project file also says:
            """
            egress:
              domains: [fuinorg.jfrog.io]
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
            podman exec --user agent {task} curl -s -o /dev/null --max-time 20 -w '%{time_appconnect}' https://fuinorg.jfrog.io/ | grep -q '[1-9]' && echo "the other task still reaches its host"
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
              domains: [fuinorg.jfrog.io]
            """
        When a task called "ended" is started in "webended" for the "stub" agent and left running
        And a script runs about the task:
            """
            # Open once TLS with the host stands: how long its page takes is the host's own matter.
            reach() { podman exec --user agent {task} curl -sk -o /dev/null --max-time 10 -w '%{time_appconnect}' "$@" https://fuinorg.jfrog.io/ | grep -q '[1-9]' && echo "$said: open" || echo "$said: closed"; }
            said=before; reach
            real=$(getent ahostsv4 fuinorg.jfrog.io | awk '{ print $1; exit }')
            kill "$(cut -d' ' -f1 {state}/egress.pid)"; sleep 2
            said="ended, by name"; reach
            said="ended, at the proxy"; reach --resolve fuinorg.jfrog.io:443:127.0.0.2
            said="ended, at its real address"; reach --resolve "fuinorg.jfrog.io:443:$real"
            porelo task stop {task} >/dev/null 2>&1
            told=$(porelo task start {task} --detach --json 2>&1); rc=$?
            [ "$rc" = 0 ] || printf '%s\n' "$told"
            echo "resumed: $rc"
            said=resumed; reach
            """
        Then its output contains "before: open"
        And its output contains "ended, by name: closed"
        And its output contains "ended, at the proxy: closed"
        And its output contains "ended, at its real address: closed"
        And its output contains "resumed: 0"
        And its output contains "resumed: open"
