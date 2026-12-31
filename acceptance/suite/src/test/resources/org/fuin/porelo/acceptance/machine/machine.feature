# Reads porelo's facts as --json fields: the started task from porelo task start --detach --json.
Feature: The commands a machine answers about itself

    Every group's entry point, and the commands that take no group. A command that vanished,
    was renamed, or stopped parsing its own options shows up here before anybody types it.

    Scenario Outline: every command group answers for itself
        When a script runs "porelo <group> --help"
        Then it exits zero
        And its output contains "<mentions>"

        Examples:
            | group  | mentions  |
            | task   | run       |
            | shield | egress    |
            | vault  | login     |
            | gate   | pending   |
            | daemon | connect   |

    Scenario Outline: every top-level command answers for itself
        When a script runs "porelo <command> --help"
        Then it exits zero

        Examples:
            | command    |
            | agents     |
            | providers  |
            | completion |
            | projects   |
            | setup    |
            | doctor   |
            | panic    |
            | keep     |

    Scenario: doctor reports whether this machine can run a task
        # The deploy and other scenarios' scripts write into Porelo's data under the account's own umask, and doctor
        # rightly fails on that.
        When a script runs "porelo tighten"
        Then it exits zero
        When a script runs "porelo doctor"
        Then it exits zero
        And its output contains "hooks registered"
        And its output contains "podman"

    Scenario: doctor starts no KeePassXC that only comes first in the path
        # The program gets the master password, so whoever may write a folder of the path must not choose it.
        When a script runs:
            """
            first=$(mktemp -d)
            printf '#!/bin/sh\necho started >> "%s/marker"\n' "$first" > "$first/keepassxc-cli"
            chmod 755 "$first/keepassxc-cli"
            PATH="$first:$PATH" keepassxc-cli && echo "found first: $(cat "$first/marker")"
            rm "$first/marker"
            PATH="$first:$PATH" porelo doctor > "$first/said" 2>&1
            grep -o keepassxc-extension "$first/said" | head -1
            [ -e "$first/marker" ] && echo "it was started" || echo "it was left alone"
            """
        Then its output contains "found first: started"
        And its output contains "keepassxc-extension"
        And its output contains "it was left alone"

    Scenario: panic says what it would stop without stopping anything
        When a script runs "porelo panic --dry-run"
        Then it exits zero

    Scenario: agents lists what is installed
        When a script runs "porelo agents"
        Then it exits zero

    Scenario: an unknown command is answered with what does exist
        When a script runs "porelo nonsense"
        Then it exits non-zero
        And its output contains "has no command called"

    Scenario: a command typed in the wrong place is found where it lives
        When a script runs "porelo unlock"
        Then it exits non-zero
        And its output contains "vault unlock"

    Scenario: setup registers the hooks for this account, and says they touch no other container
        # Run on a machine that is already set up, so it rewrites what is there; never --uninstall, which
        # would take the firewall from every task after it.
        When a script runs "porelo setup"
        Then it exits zero
        And its output contains "installed"
        And its output contains "50-porelo.conf"
        And its output contains "only fire for containers carrying Porelo's own annotation"
        # Where the account has the user unit it is started; where it has none - an account running a build from source, as
        # a CI leg's extra accounts do - it says so and how, and the rest goes on.
        And its output has a line matching "daemon +(already running|started, and starts with this account from now on|not started: .+ - start it in this account's own session with 'systemctl --user enable --now porelod')"

    Scenario: setup on an account with no vault leaves it for a terminal and says how, and doctor names it
        # What a wizard meets on a machine just prepared, run the way a script runs it: with no terminal. Only the
        # vault is new here; the hooks and the daemon are this account's, and running setup again changes neither.
        When a script runs:
            """
            export PORELO_VAULT="$(mktemp -d)/vault.bin"
            porelo setup
            porelo doctor | grep -E '^vault '
            """
        Then it exits zero
        And its output has a line matching "vault +none yet; it needs a passphrase typed at a terminal .*ssh -t.*"
        And its output contains "Not ready yet"
        And its output contains "there is no vault here yet"

    Scenario: the providers say whether the credential each needs is stored, without showing it
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        When a script runs "porelo providers"
        Then it exits zero
        And its output contains "stored as 'provider-a' (api-key)"
        And its output does not contain the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        When a script runs "porelo vault lock"
        And a script runs "porelo providers"
        Then its output contains "unknown - vault locked"

    Scenario Outline: a completion script is given for a shell that has one, and refused for one that has not
        When a script runs "porelo completion <shell>"
        Then its output contains "<says>"

        Examples:
            | shell | says                                |
            | bash  | complete -F _porelo_completions porelo |
            | zsh   | #compdef porelo                      |
            | fish  | no completion script for 'fish'     |

    # Guards the daemon being reachable from the network: whatever can reach its socket can start tasks and spend the
    # vault's credentials, so it listens on its owner-only socket and on no port. Asked of the daemon's own unit only: a
    # task's brokers and its gate listen on this host's loopback too, outside that unit. The daemon is not dumpable, so ss
    # cannot name its pid; the kernel still names the control group each socket was made in, and the unit has its own.
    Scenario: the daemon listens on its own socket and on no network port
        # A machine where nothing asked for the daemon yet runs none: the scenario starts its own, as a rented leg needs.
        Given a daemon of this scenario's own
        When a script runs:
            """
            unit=porelo-acceptance-porelod
            answer=$(ask_daemon 30 Machine/Process 2>&1)
            pid=$(printf '%s' "$answer" | grep -oE '"pid": *[0-9]+' | grep -oE '[0-9]+$')
            main=$(systemctl --user show -p MainPID --value "$unit")
            [ -n "$pid" ] && [ "$pid" = "$main" ] || { echo "the socket's process is not the unit's ($main): $answer"; exit 1; }
            group=$(systemctl --user show -p ControlGroup --value "$unit")
            listeners=$(ss -ltunH --cgroup)
            all=$(printf '%s\n' "$listeners" | grep -c .)
            named=$(printf '%s\n' "$listeners" | grep -c ' cgroup:/')
            [ "$all" -gt 0 ] && [ "$named" = "$all" ] || { echo "ss names the control group of $named of $all listeners"; exit 1; }
            printf '%s\n' "$listeners" | awk -v g="cgroup:$group" '
              { for (i = 1; i <= NF; i++) if ($i == g || index($i, g "/") == 1) { n++; print } }
              END { print "network listeners: " n + 0 }'
            """
        Then its output contains "network listeners: 0"

    # Guards what a client is told before it relies on a daemon: over podman, on a machine prepared for tasks, the
    # daemon names every function of its contract and every protection, and doctor prints its answer as it gave it.
    # Nothing is started.
    Scenario: the daemon says which functions it offers and which protections it keeps for a task
        Given a daemon of this scenario's own
        When a script runs:
            """
            answer=$(ask_daemon 60 TaskControl/Describe 2>&1)
            for word in TaskControl TaskFiles TaskReports TaskHistory TaskCertificates TaskCare Projects Egress Vault \
                Gate Agents Messaging Machine Events keeps_work_over_stop no_new_privileges capabilities_dropped \
                private_network reaping_init memory_limit processor_limit process_limit egress_enforced \
                credentials_outside gate; do
                printf '%s' "$answer" | grep -q "\"$word\"" || { echo "not named: $word in $answer"; exit 1; }
            done
            # Named only where a label is in force: an account's own install under AppArmor has none.
            enforced=$(cat /sys/fs/selinux/enforce 2>/dev/null)
            if [ "$enforced" = 1 ] || porelo doctor --color never | grep -Eq '^apparmor profile +installed'; then
                printf '%s' "$answer" | grep -q '"security_label"' || { echo "not named: security_label"; exit 1; }
            elif printf '%s' "$answer" | grep -q '"security_label"'; then
                echo "named without a label in force: security_label"; exit 1
            fi
            echo "every function and protection named"
            porelo doctor --color never | grep -E '^(functions|protections) '
            """
        Then it exits zero
        And its output contains "every function and protection named"
        And its output has a line matching "functions +TaskControl, .*TaskFiles, .*, Events"
        And its output has a line matching "protections +keeps_work_over_stop, .*, gate"

    # Guards the copy a core dump makes: the daemon reads the vault, so a dump of it, or a debugger of the same user
    # attached, holds credentials. Its entries under /proc then belong to root, which is how the kernel shows a process
    # that is not dumpable.
    Scenario: the daemon cannot be core-dumped or read by a debugger of its own user
        Given a daemon of this scenario's own
        When a script runs:
            """
            pid=$(systemctl --user show -p MainPID --value porelo-acceptance-porelod)
            [ "${pid:-0}" != 0 ] || { echo "the unit runs no daemon"; exit 1; }
            echo "the daemon's environment belongs to $(stat -c %U "/proc/$pid/environ")"
            """
        Then its output contains "the daemon's environment belongs to root"

    # Guards the remote use another repository's interface is built on: a daemon on another machine reached through
    # ssh, by the bridge (one session, one connection) and by a forwarded socket, with nothing set up on the far side.
    # The hop is a real one, to this machine's own sshd, with a key made for it and taken out again.
    @slow
    Scenario: a client over ssh watches the tasks through the bridge and lists them through a forwarded socket
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a project called "hop" of class "guarded" with a file in it
        And a daemon of this scenario's own
        When a script runs:
            """
            dir=$(mktemp -d); mark="porelo-acceptance-hop-$$"; watch=""; forward=""; task=""
            sock="${XDG_RUNTIME_DIR:-/run/user/$(id -u)}/porelo/porelod.sock"
            porelo=$(command -v porelo)
            cleanup() {
              exec 3>&-
              [ -n "$watch" ] && kill "$watch" 2>/dev/null
              [ -n "$forward" ] && kill "$forward" 2>/dev/null
              # Started through a function in the background, $! is the subshell, not the ssh it ran: ended by what it
              # serves, or it holds this step's output open after everything else is done.
              pkill -f -- "$dir/forwarded.sock" 2>/dev/null
              sed -i "/ $mark\$/d" ~/.ssh/authorized_keys
              [ -n "$task" ] && porelo task remove "$task" --force >/dev/null 2>&1
              rm -rf "$dir"
            }
            trap cleanup EXIT
            ssh-keygen -q -t ed25519 -N '' -C "$mark" -f "$dir/key" || exit 1
            mkdir -p ~/.ssh && chmod 700 ~/.ssh
            echo "from=\"127.0.0.1,::1\" $(cat "$dir/key.pub")" >> ~/.ssh/authorized_keys
            hop() {
              ssh -i "$dir/key" -o BatchMode=yes -o IdentitiesOnly=yes -o StrictHostKeyChecking=no \
                  -o UserKnownHostsFile=/dev/null -o LogLevel=ERROR "$@"
            }
            # The bridge: a watch held open over one ssh session while a task comes and goes on this machine.
            mkfifo "$dir/asked"
            hop localhost "$porelo daemon connect --socket '$sock'" < "$dir/asked" > "$dir/watched" 2>&1 &
            watch=$!
            # Held open by this shell, so the bridge's standard input does not end before the watch is done with.
            exec 3> "$dir/asked"
            printf '%s\r\n' 'POST /TaskControl/Watch HTTP/1.1' 'Host: localhost' 'Content-Type: application/json' \
                'Accept: text/event-stream' 'Connection: close' 'Content-Length: 2' '' >&3
            printf '{}' >&3
            timeout 600 porelo task start --project hop --repository hop --agent stub --detach --json --clearance deny > "$dir/started" 2> "$dir/said"
            task=$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["task"])' "$dir/started")
            [ -n "$task" ] || { echo "no task started"; cat "$dir/started"; tail -5 "$dir/said"; exit 1; }
            for i in $(seq 60); do grep -qF "\"$task\"" "$dir/watched" && break; sleep 1; done
            grep -qF "\"$task\"" "$dir/watched" && echo "the watch over ssh saw the task start"
            porelo task remove "$task" --force >/dev/null 2>&1
            last() { grep '^data: ' "$dir/watched" | tail -1; }
            for i in $(seq 60); do last | grep -qF "\"$task\"" || break; sleep 1; done
            last | grep -q '"tasks"' && ! last | grep -qF "\"$task\"" && echo "the watch over ssh saw it go"
            # The client killed while the watch is silent: the bridge on the far side ends with it.
            bridge() { pgrep -u "$(id -u)" -f -- "^[^ ]*porelo daemon connect --socket $sock\$"; }
            far=$(bridge)
            [ -n "$far" ] || echo "no bridge found on the far side"
            pkill -P "$watch"
            for i in $(seq 5); do [ -n "$(bridge)" ] || break; sleep 1; done
            [ -n "$far" ] && [ -z "$(bridge)" ] && echo "the bridge ended with its client"
            # The forward: the daemon's socket put on a path of the client's own, and asked there. Under an enforcing
            # SELinux it is sshd that connects to the daemon's labelled socket, which the policy module lets it do.
            hop -N -o ExitOnForwardFailure=yes -L "$dir/forwarded.sock:$sock" localhost </dev/null >"$dir/forward.log" 2>&1 &
            forward=$!
            for i in $(seq 100); do [ -S "$dir/forwarded.sock" ] && break; sleep 0.1; done
            # The local end exists before ssh can carry a connection through it: on a leg running two accounts at
            # once, the first one was reset. Asked again, but never past a daemon that went away and came back -
            # that would be a crash this hides.
            before=$(systemctl --user show -p MainPID --value porelo-acceptance-porelod)
            for i in $(seq 5); do
                curl -sS --max-time 30 --unix-socket "$dir/forwarded.sock" -H 'Content-Type: application/json' \
                    --data-binary '{}' http://localhost/TaskControl/List 2>>"$dir/forward.log" \
                    | grep -q '"tasks"' && { answered=yes; break; }
                sleep 2
            done
            after=$(systemctl --user show -p MainPID --value porelo-acceptance-porelod)
            if [ "${answered:-}" = yes ] && [ "$before" = "$after" ]; then
                echo "the forwarded socket answered the listing"
            else
                echo "daemon $before then $after"; cat "$dir/forward.log"
                journalctl --user -u porelo-acceptance-porelod -n 20 --no-pager
            fi
            """
        Then its output contains "the watch over ssh saw the task start"
        And its output contains "the watch over ssh saw it go"
        And its output contains "the bridge ended with its client"
        And its output contains "the forwarded socket answered the listing"
