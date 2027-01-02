# Reads porelo's printed form: the refusals of a start and a resume, and doctor's line of the network block.
@slow @long
Feature: What leaves a task's network interface is stopped, whatever program runs its container

    The rules stand on the task's network interface, so they hold alike for a program that uses this
    host's own network stack and for one that brings its own and hands its packets straight to the
    interface. The same steps run with both. The tasks here have no agent; podman's own setting in
    the account names the program, and Porelo has no option for it.

    Scenario Outline: a bare address is closed, recorded and asked about once with <program>, and open once a person allows it
        Given a project called "netheld-<program>" of class "guarded" whose project file also says:
            """
            egress:
              domains: [fuinorg.jfrog.io]
            """
        And the image of a task without an agent in "netheld-<program>" is built
        And podman runs this account's containers with <program>
        When a task called "held" is started in "netheld-<program>" without an agent and left running
        And a script runs about the task:
            """
            podman inspect --format '{{.OCIRuntime}}' {task} | sed 's|.*/||; s/^/run by: /'
            events={state}/events.jsonl
            # The address of the name the task declared: by itself it opens nothing.
            bare=$(getent ahostsv4 fuinorg.jfrog.io | awk '{ print $1; exit }')
            [ -n "$bare" ] || echo "this host finds no address of fuinorg.jfrog.io"
            # What the start's own probe tried is in the record too; nothing else may be.
            sleep 5
            python3 -I - "$events" {state}/probe-windows <<'PYTHON'
            import json, os, sys
            lines = [json.loads(line) for line in open(sys.argv[1])] if os.path.exists(sys.argv[1]) else []
            tried = {(f[1], f[2]) for f in (line.rstrip("\n").split("\t") for line in open(sys.argv[2])) if len(f) == 5}
            left = [line for line in lines if (line["destination"], str(line["port"])) not in tried]
            print("a quiet task's record: " + (json.dumps(left) if left else "empty"))
            PYTHON
            reach() { podman exec --user agent {task} timeout 5 bash -c "echo > /dev/tcp/$bare/443" 2>/dev/null; rc=$?
                case $rc in 0) echo "$1: open" ;; 1|124) echo "$1: closed" ;; *) echo "$1: could not be tried ($rc)" ;; esac; }
            timeout 30 porelo shield subscribe --socket {state}/clearance.sock > "$HOME/asked.txt" 2>&1 & asking=$!
            sleep 2
            since=$(date +%s)
            reach "the first attempt"
            reach "the second attempt"
            sleep 2
            grep -q "\"destination\":\"$bare\",\"port\":443" "$events" && echo "the record names the address"
            daemon_python > "$HOME/answer.py"
            cat >> "$HOME/answer.py" <<'PYTHON'
            import sys
            asked = [json.loads(line) for line in open(sys.argv[2]) if line.startswith("{")]
            keys = [event["key"] for event in asked
                    if event.get("destination") == sys.argv[3] and event.get("key") and not event.get("verdict")]
            print("questions about it: %d" % len(keys))
            answer = daemon_ask("Clearance/Verdict", {"key": keys[0], "address": sys.argv[3], "allow": True}, sys.argv[1])
            print("the answer was taken" if "error" not in answer else answer)
            PYTHON
            python3 -I "$HOME/answer.py" {state}/clearance.sock "$HOME/asked.txt" "$bare"
            sleep 2
            reach "after Allow"
            journalctl --user -t porelo-steps --since "@$since" -o cat --no-pager | grep -F " task="{task}" wait-clearance " > "$HOME/waits.txt"
            echo "lines of the wait for the answer: $(grep -c . "$HOME/waits.txt"), answered: $(grep -c "end result=ok" "$HOME/waits.txt")"
            rm -f "$HOME/waits.txt"
            kill "$asking" 2>/dev/null; rm -f "$HOME/asked.txt" "$HOME/answer.py"
            in_task() { podman exec --user agent {task} "$@"; }
            # Open once TLS with the host stands: how long its page takes is the host's own matter.
            in_task curl -s -o /dev/null --max-time 20 -w '%{time_appconnect}' https://fuinorg.jfrog.io/ | grep -q '[1-9]' && echo "a declared name: open" || echo "a declared name: closed"
            in_task getent hosts example.org > /dev/null && echo "an undeclared name resolves" || echo "an undeclared name does not resolve"
            in_task curl -sk -o /dev/null --max-time 10 --resolve example.org:443:127.0.0.2 https://example.org/ \
                && echo "an undeclared name: open" || echo "an undeclared name: closed"
            coproc OWN { exec python3 -I -c 'import socket,sys; s=socket.create_server(("127.0.0.1",0)); print(s.getsockname()[1], flush=True); sys.stdin.read()'; }
            read -r -t 10 other <&"${OWN[0]}"
            port=$(tr '\0' '\n' < "/proc/$(cut -d' ' -f1 {state}/egress.pid)/cmdline" | grep -A1 -x -- --https-port | tail -n 1)
            for place in "its proxy:$port" "another port of this host:$other"; do
                in_task timeout 5 bash -c "echo > /dev/tcp/169.254.1.2/${place##*:}" 2>/dev/null; rc=$?
                case $rc in 0) echo "${place%:*}: open" ;; 1|124) echo "${place%:*}: closed" ;; *) echo "${place%:*}: could not be tried ($rc)" ;; esac
            done
            """
        Then its output contains "run by: <program>"
        And its output contains "a quiet task's record: empty"
        And its output contains "the first attempt: closed"
        And its output contains "the second attempt: closed"
        And its output contains "the record names the address"
        And its output contains "questions about it: 1"
        And its output contains "the answer was taken"
        And its output contains "after Allow: open"
        And its output contains "lines of the wait for the answer: 2, answered: 1"
        And its output contains "a declared name: open"
        And its output contains "an undeclared name does not resolve"
        And its output contains "an undeclared name: closed"
        And its output contains "its proxy: open"
        And its output contains "another port of this host: closed"

        Examples:
            | program |
            | runsc   |

        # Standard runtime only: the example names the machine's own program.
        @standard-runtime
        Examples:
            | program |
            | crun    |

    Scenario Outline: rules that let everything through start and resume nothing with <program>, and doctor names them
        Given a project called "netopen-<program>" of class "guarded" with a file in it
        And the image of a task without an agent in "netopen-<program>" is built
        And podman runs this account's containers with <program>
        When a task called "open" is started in "netopen-<program>" without an agent and left running
        # A hook of the test's own, sorted after Porelo's firewall hook, accepts every frame. A start,
        # a resume and doctor compare the loaded rules first. The trap removes the hook and its
        # directory however the script ends.
        And a script runs about the task:
            """
            hooks="${XDG_CONFIG_HOME:-$HOME/.config}/containers/oci/hooks.d"
            dir="${XDG_STATE_HOME:-$HOME/.local/state}/porelo-acceptance-open-interface"
            trap 'rm -f "$hooks/zz-acceptance-open-interface.json"; rm -rf "$dir"' EXIT
            porelo task stop {task} > /dev/null 2>&1
            told=$(porelo task start {task} --detach 2>&1); rc=$?
            [ "$rc" = 0 ] || printf '%s\n' "$told"
            echo "resumed as prepared: $rc"
            porelo task stop {task} > /dev/null 2>&1
            mkdir -p "$hooks" "$dir"
            cat > "$dir/open-interface" <<'HOOK'
            #!/bin/sh
            pid=$(sed -n 's/.*"pid": *\([0-9][0-9]*\).*/\1/p')
            exec nsenter --target "$pid" --net nft insert rule netdev porelo egress accept
            HOOK
            chmod 755 "$dir/open-interface"
            cat > "$hooks/zz-acceptance-open-interface.json" <<JSON
            {"version":"1.0.0","hook":{"path":"$dir/open-interface","args":["open-interface"],"timeout":30},
             "when":{"annotations":{"org\\\\.fuin\\\\.porelo\\\\.sidecar":".*porelo-(netopen-<program>_|doctor-).*"}},
             "stages":["createRuntime"]}
            JSON
            porelo task start {task} --detach > "$dir/resumed.txt" 2>&1; echo "resumed with open rules: $?"
            cat "$dir/resumed.txt"
            podman ps --format '{{.Names}}' | grep -qx {task} && echo "it runs" || echo "it does not run"
            porelo task start fresh --project netopen-<program> --repository netopen-<program> --no-agent --detach > "$dir/started.txt" 2>&1
            echo "started with open rules: $?"
            cat "$dir/started.txt"
            porelo doctor | grep -E '^network block '
            for name in $(podman ps -a --format '{{.Names}}' | grep "^porelo-netopen-<program>_fresh"); do
                porelo task remove "$name" --force > /dev/null 2>&1
            done
            """
        Then its output contains "resumed as prepared: 0"
        And its output contains "resumed with open rules: 70"
        And its output contains "differ: not decided: accept"
        And its output contains "it does not run"
        And its output contains "started with open rules: 70"
        And its output has a line matching "network block .*the rules loaded in a throwaway task from .* not decided: accept.*"

        Examples:
            | program |
            | runsc   |

        # Standard runtime only: the example names the machine's own program.
        @standard-runtime
        Examples:
            | program |
            | crun    |

    Scenario Outline: a resolver nothing answered from is not taken for closed with <program>, unless Porelo's own rules refused the query
        Given a project called "netcount-<program>" of class "guarded" with a file in it
        And the image of a task without an agent in "netcount-<program>" is built
        And podman runs this account's containers with <program>
        When a task called "counted" is started in "netcount-<program>" without an agent and left running
        # A hook of the test's own loads a table beside Porelo's that drops every query over UDP before
        # Porelo's rules see it, as a query lost on its way would be: no answer comes, and none was
        # refused by the rules. The trap removes the hook and its directory however the script ends.
        And a script runs about the task:
            """
            hooks="${XDG_CONFIG_HOME:-$HOME/.config}/containers/oci/hooks.d"
            dir="${XDG_STATE_HOME:-$HOME/.local/state}/porelo-acceptance-lost-query"
            trap 'rm -f "$hooks/zz-acceptance-lost-query.json"; rm -rf "$dir"' EXIT
            # The script's own shell carries its text, this name included.
            helpers() { pgrep --ignore-ancestors -u "$(id -u)" -f 'porelo-netcount-<program>_' > /dev/null; }
            helpers && echo "a running task's helpers are seen"
            pid=$(podman inspect --format '{{.State.Pid}}' {task})
            podman unshare nsenter --target "$pid" --net nft list set netdev porelo asked_udp | tr -d '\n' \
                | grep -oE 'counter packets [0-9]+' | awk '{ if ($3 < 1 || $3 > 20) bad = 1; n++ } END { print (n && !bad) ? "a refused query is a packet, not thousands" : "counted otherwise" }'
            porelo task stop {task} > /dev/null 2>&1
            told=$(porelo task start {task} --detach 2>&1); rc=$?
            [ "$rc" = 0 ] || printf '%s\n' "$told"
            echo "resumed as prepared: $rc"
            porelo task stop {task} > /dev/null 2>&1
            mkdir -p "$hooks" "$dir"
            cat > "$dir/lost-query" <<'HOOK'
            #!/bin/sh
            pid=$(sed -n 's/.*"pid": *\([0-9][0-9]*\).*/\1/p')
            link=$(sed -n '3,$s/^ *\([^:]*\):.*/\1/p' "/proc/$pid/net/dev" | grep -vx lo | head -n 1)
            printf 'table netdev lost {\n chain c {\n type filter hook egress device "%s" priority -500; policy accept;\n ip daddr != 169.254.1.2 udp dport 53 drop\n }\n}\n' "$link" \
                | nsenter --target "$pid" --net nft --file -
            HOOK
            chmod 755 "$dir/lost-query"
            cat > "$hooks/zz-acceptance-lost-query.json" <<JSON
            {"version":"1.0.0","hook":{"path":"$dir/lost-query","args":["lost-query"],"timeout":30},
             "when":{"annotations":{"org\\\\.fuin\\\\.porelo\\\\.sidecar":".*porelo-(netcount-<program>_|doctor-).*"}},
             "stages":["createRuntime"]}
            JSON
            porelo task start {task} --detach > "$dir/resumed.txt" 2>&1; echo "resumed with the query lost: $?"
            sed 's/^/resume: /' "$dir/resumed.txt"
            podman ps --format '{{.Names}}' | grep -qx {task} && echo "it runs" || echo "it does not run"
            porelo task start fresh --project netcount-<program> --repository netcount-<program> --no-agent --detach > "$dir/started.txt" 2>&1
            echo "started with the query lost: $?"
            sed 's/^/start: /' "$dir/started.txt"
            podman ps -a --format '{{.Names}}' | grep "^porelo-netcount-<program>_fresh" || echo "no container of the refused start is left"
            helpers && echo "a helper is left" || echo "no helper of either is left"
            porelo doctor | grep -E '^network block '
            """
        Then its output contains "a running task's helpers are seen"
        And its output contains "a refused query is a packet, not thousands"
        And its output contains "resumed as prepared: 0"
        And its output contains "resumed with the query lost: 69"
        And its output has a line matching "resume: .*the firewall counted no refused query to .*:53 over udp.*"
        And its output contains "it does not run"
        And its output contains "started with the query lost: 69"
        And its output has a line matching "start: .*the firewall counted no refused query to .*:53 over udp.*"
        And its output contains "no container of the refused start is left"
        And its output contains "no helper of either is left"
        And its output has a line matching "network block .*the firewall counted no refused query to .*:53 over udp.*"

        Examples:
            | program |
            | runsc   |

        # Standard runtime only: the example names the machine's own program.
        @standard-runtime
        Examples:
            | program |
            | crun    |
