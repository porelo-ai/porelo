@slow
Feature: A port of a task, on this machine's loopback only

    Whoever builds a web interface in a task has to see it before approving it. 'porelo task port' makes a server
    listening in a running task answer on this machine's 127.0.0.1 and ::1, and on no other address, until the command
    ends. It says first that a page opened from it runs the agent's code in the person's browser, past the task's
    egress policy, and every forward opened and closed is a line in ports.log naming who ran it, the task and both ends.
    Only the account that opened the forward is carried; a connection another account opens is closed and journaled.

    # Standard runtime only: gVisor keeps a task's loopback to itself, so no port of it is opened.
    @standard-runtime
    Scenario: a server in a task answers on the forwarded loopback port and nowhere else, and the journal names both ends
        Given the suite runs as an unprivileged user
        And the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a project called "webport" of class "guarded" with a file in it
        When a task is started in "webport" for the "stub" agent and left running
        And the task's container runs:
            """
            mkdir -p /tmp/served && echo "served from the task" > /tmp/served/marker.txt
            setsid nohup python3 -m http.server 8080 --directory /tmp/served >/dev/null 2>&1 < /dev/null &
            echo "server started"
            """
        Then its output contains "server started"
        # Nothing answers on the machine before the forward is opened.
        When a script runs:
            """
            curl -fsS --max-time 5 http://127.0.0.1:18080/marker.txt || echo "nothing before the forward"
            """
        Then its output contains "nothing before the forward"
        When a script runs about the task:
            """
            out="$HOME/task-port-out.txt"
            setsid nohup porelo task port {task} 8080 --local 18080 > "$out" 2>&1 < /dev/null &
            echo "forward started"
            """
        Then its output contains "forward started"
        And within 60 seconds this script exits zero:
            """
            curl -fsS --max-time 5 http://127.0.0.1:18080/marker.txt | grep -q "served from the task" &&
            curl -fsS --max-time 5 'http://[::1]:18080/marker.txt' | grep -q "served from the task" &&
            echo "answered on both loopback addresses"
            """
        And its output contains "answered on both loopback addresses"
        # One way, into the task: the host's loopback as the task sees it, 169.254.1.2, does not carry the task
        # to the forward's port, which listens on the very loopback pasta maps that address to.
        When the task's container runs:
            """
            if command -v curl >/dev/null 2>&1; then
                curl -fsS --max-time 5 http://169.254.1.2:18080/marker.txt >/dev/null 2>&1 && reached=yes
            else
                python3 -c "import urllib.request; urllib.request.urlopen('http://169.254.1.2:18080/marker.txt', timeout=5)" >/dev/null 2>&1 && reached=yes
            fi
            if [ "$reached" = yes ]; then echo "the task reached the forward"; else echo "the task cannot reach the forward"; fi
            """
        Then its output contains "the task cannot reach the forward"
        And its output does not contain "the task reached the forward"
        # The machine's own addresses other than loopback refuse the port, and nothing listens on the wildcard.
        When a script runs:
            """
            for addr in $(ip -o addr show scope global | awk '{print $4}' | cut -d/ -f1); do
                case "$addr" in *:*) url="http://[$addr]:18080/marker.txt" ;; *) url="http://$addr:18080/marker.txt" ;; esac
                if curl -fsS --max-time 5 "$url" >/dev/null 2>&1; then echo "answered on $addr"; else echo "refused on $addr"; fi
            done
            ss -ltnH 'sport = :18080' | awk '{print $4}' | LC_ALL=C sort | tr '\n' ' ' | sed 's/^/listening: /'; echo
            """
        Then its output contains "refused on "
        And its output does not contain "answered on "
        And its output contains "listening: 127.0.0.1:18080 [::1]:18080"
        # The warning before the address, and the journal names the task, who ran it and both ends.
        When a script runs about the task:
            """
            out="$HOME/task-port-out.txt"
            awk '/^warning /{w=NR} /^forward /{f=NR} END{if (w && f && w < f) print "warned first"}' "$out"
            grep -q "runs the agent's code in your browser" "$out" && echo "says what a page can do"
            journal="${XDG_STATE_HOME:-$HOME/.local/state}/porelo/ports.log"
            grep -F " opened user=$(id -un) " "$journal" | grep -F " task="{task}" task-port=8080 local=127.0.0.1:18080,[::1]:18080 " >/dev/null && echo "journaled opened"
            grep -F " refused " "$journal" | grep -qF " task="{task}" " || echo "refused none of the opening account's connections"
            """
        Then its output contains "warned first"
        And its output contains "says what a page can do"
        And its output contains "journaled opened"
        # The kernel names this account as the owner of its own connections, on 127.0.0.1 and on ::1.
        And its output contains "refused none of the opening account's connections"
        When a script runs "porelo task port {task} 8080 --stop" about the task
        Then it exits zero
        And within 30 seconds this script about the task exits zero:
            """
            ! curl -fsS --max-time 5 http://127.0.0.1:18080/marker.txt >/dev/null 2>&1 &&
            grep -F " closed user=$(id -un) " "${XDG_STATE_HOME:-$HOME/.local/state}/porelo/ports.log" | grep -qF " task="{task}" task-port=8080 " &&
            echo "closed and journaled"
            """
        And its output contains "closed and journaled"
        And a script runs "rm -f $HOME/task-port-out.txt"
