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
              domains: [salsa.debian.org]
            """
        And podman runs this account's containers with <program>
        When a task called "held" is started in "netheld-<program>" without an agent and left running
        And a script runs about the task:
            """
            podman inspect --format '{{.OCIRuntime}}' {task} | sed 's|.*/||; s/^/run by: /'
            events={state}/events.jsonl
            # What the start's own probe tried is in the record too; nothing else may be.
            sleep 5
            python3 -I - "$events" {state}/probe-windows <<'PYTHON'
            import json, os, sys
            lines = [json.loads(line) for line in open(sys.argv[1])] if os.path.exists(sys.argv[1]) else []
            tried = {(f[1], f[2]) for f in (line.rstrip("\n").split("\t") for line in open(sys.argv[2])) if len(f) == 5}
            left = [line for line in lines if (line["destination"], str(line["port"])) not in tried]
            print("a quiet task's record: " + (json.dumps(left) if left else "empty"))
            PYTHON
            reach() { podman exec --user agent {task} timeout 5 bash -c 'echo > /dev/tcp/1.1.1.1/443' 2>/dev/null; rc=$?
                case $rc in 0) echo "$1: open" ;; 1|124) echo "$1: closed" ;; *) echo "$1: could not be tried ($rc)" ;; esac; }
            timeout 30 porelo shield subscribe --socket {state}/clearance.sock > "$HOME/asked.txt" 2>&1 & asking=$!
            sleep 2
            reach "the first attempt"
            reach "the second attempt"
            sleep 2
            grep -q '"destination":"1.1.1.1","port":443' "$events" && echo "the record names the address"
            daemon_python > "$HOME/answer.py"
            cat >> "$HOME/answer.py" <<'PYTHON'
            import sys
            asked = [json.loads(line) for line in open(sys.argv[2]) if line.startswith("{")]
            keys = [event["key"] for event in asked
                    if event.get("destination") == "1.1.1.1" and event.get("key") and not event.get("verdict")]
            print("questions about it: %d" % len(keys))
            answer = daemon_ask("Clearance/Verdict", {"key": keys[0], "address": "1.1.1.1", "allow": True}, sys.argv[1])
            print("the answer was taken" if "error" not in answer else answer)
            PYTHON
            python3 -I "$HOME/answer.py" {state}/clearance.sock "$HOME/asked.txt"
            sleep 2
            reach "after Allow"
            kill "$asking" 2>/dev/null; rm -f "$HOME/asked.txt" "$HOME/answer.py"
            in_task() { podman exec --user agent {task} "$@"; }
            # Open once TLS with the host stands: how long its page takes is the host's own matter.
            in_task curl -s -o /dev/null --max-time 20 -w '%{time_appconnect}' https://salsa.debian.org/ | grep -q '[1-9]' && echo "a declared name: open" || echo "a declared name: closed"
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
        And its output contains "a declared name: open"
        And its output contains "an undeclared name does not resolve"
        And its output contains "an undeclared name: closed"
        And its output contains "its proxy: open"
        And its output contains "another port of this host: closed"

        Examples:
            | program |
            | crun    |
            | runsc   |

    Scenario Outline: rules that let everything through start and resume nothing with <program>, and the probe finds them
        Given a project called "netopen-<program>" of class "guarded" with a file in it
        And podman runs this account's containers with <program>
        When a task called "open" is started in "netopen-<program>" without an agent and left running
        # A hook of the test's own, sorted after Porelo's firewall hook, accepts every frame. A start
        # and a resume compare the loaded rules first; doctor's throwaway task is only probed. The trap
        # removes the hook and its directory however the script ends.
        And a script runs about the task:
            """
            hooks="${XDG_CONFIG_HOME:-$HOME/.config}/containers/oci/hooks.d"
            dir="${XDG_STATE_HOME:-$HOME/.local/state}/porelo-acceptance-open-interface"
            trap 'rm -f "$hooks/zz-acceptance-open-interface.json"; rm -rf "$dir"' EXIT
            porelo task stop {task} > /dev/null 2>&1
            porelo task start {task} --detach > /dev/null 2>&1; echo "resumed as prepared: $?"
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
        And its output has a line matching "network block .*a throwaway task from .* reached .*"

        Examples:
            | program |
            | crun    |
            | runsc   |
