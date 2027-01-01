@slow
Feature: A task's virtual screen, seen and driven through a command and no port

    A project whose settings ask for a view gives each task a virtual screen from its start on. The agent starts the
    program it develops there, takes pictures of it and clicks on it. 'porelo task view TASK --stdio' joins a viewer to
    the same screen: whoever can run it as the account sees the screen, and nothing on the machine listens for it. The
    window used here is xev, which prints each click and key that reached it.

    Background:
        Given the suite runs as an unprivileged user
        And the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"

    # Standard runtime only: a view is refused under gVisor, whose screen this machine cannot reach.
    @standard-runtime
    Scenario: a person's click and umlaut and the agent's own reach a window on the task's screen, and no port listens
        Given a project called "viewed" of class "offline" whose project file also says:
            """
            view: {}
            """
        And a script runs:
            """
            cat > "$HOME/view-client.py" <<'PYTHON'
            # Speaks RFB to 'porelo task view': clicks at 200,200, presses one key and holds the view for some seconds.
            import struct, subprocess, sys, time
            view = subprocess.Popen(["porelo", "task", "view", sys.argv[1], "--stdio"],
                                    stdin=subprocess.PIPE, stdout=subprocess.PIPE)
            def read(count):
                data = b""
                while len(data) < count:
                    more = view.stdout.read(count - len(data))
                    if not more:
                        sys.exit("the view closed")
                    data += more
                return data
            def write(data):
                view.stdin.write(data)
                view.stdin.flush()
            assert read(4) == b"RFB "
            read(8)
            write(b"RFB 003.008\n")
            assert 1 in read(read(1)[0])
            write(b"\1")
            assert read(4) == b"\0\0\0\0"
            write(b"\1")
            width, height = struct.unpack(">HH", read(4))
            read(16)
            read(struct.unpack(">I", read(4))[0])
            print("the screen is", width, "by", height, flush=True)
            for buttons in (0, 1, 0):
                write(struct.pack(">BBHH", 5, buttons, 200, 200))
            for down in (1, 0):
                write(struct.pack(">BBxxI", 4, down, 0xe4))
            print("the view is open", flush=True)
            time.sleep(float(sys.argv[2]))
            view.stdin.close()
            print("the view ended with", view.wait(20), flush=True)
            PYTHON
            """
        When a task is started in "viewed" for the "stub" agent and left running
        And the task's container runs:
            """
            echo "display $DISPLAY"
            setsid nohup xev -name probe -geometry 600x500+0+0 > /tmp/probe.txt 2>&1 < /dev/null &
            i=0
            until xdotool search --onlyvisible --name probe > /dev/null 2>&1; do i=$((i+1)); [ $i -lt 100 ] || exit 1; sleep 0.1; done
            xdotool search --onlyvisible --name probe windowfocus --sync
            echo "the window is there"
            """
        Then its output contains "display :7"
        And its output contains "the window is there"
        # The agent alone, with no view open.
        When the task's container runs:
            """
            : > /tmp/probe.txt
            xdotool mousemove 210 210 click 1
            xdotool type "zoë"
            sleep 1
            grep -aq ButtonPress /tmp/probe.txt && echo "the agent's click arrived"
            grep -aq ediaeresis /tmp/probe.txt && echo "the agent's text arrived"
            import -window root /tmp/screen.png && head -c 8 /tmp/screen.png | od -An -c | head -1
            : > /tmp/probe.txt
            """
        Then its output contains "the agent's click arrived"
        And its output contains "the agent's text arrived"
        And its output contains "P   N   G"
        # A person's view: its click and an umlaut as its first key, while no program of this account listens
        # on a new port. Another account's tasks may start on this machine meanwhile.
        When a script runs about the task:
            """
            listeners() { ss -ltnHe | grep -w "uid:$(id -u)" | awk '{print $4}' | LC_ALL=C sort -u; }
            listeners > "$HOME/view-before.txt"
            grep -q . "$HOME/view-before.txt" && echo "the task's own listeners are seen"
            setsid nohup python3 -I "$HOME/view-client.py" {task} 40 > "$HOME/view-out.txt" 2>&1 < /dev/null &
            for i in $(seq 100); do grep -q "the view is open" "$HOME/view-out.txt" && break; sleep 0.2; done
            cat "$HOME/view-out.txt"
            listeners | LC_ALL=C comm -13 "$HOME/view-before.txt" - | sed 's/^/new listener: /'
            porelo task list --json | python3 -c 'import json,sys; print("the row says", [t.get("view") for t in json.load(sys.stdin)["tasks"] if t["name"] == sys.argv[1]])' {task}
            porelo task view {task} --stdio < /dev/null 2>&1; echo "a second view exits $?"
            """
        Then its output contains "the view is open"
        And its output contains "the task's own listeners are seen"
        And its output does not contain "new listener"
        And its output contains "the row says [{'open': True}]"
        And its output contains "is already open"
        And its output contains "a second view exits 69"
        When the task's container runs:
            """
            sleep 1
            grep -aq ButtonPress /tmp/probe.txt && echo "the person's click arrived"
            grep -aq adiaeresis /tmp/probe.txt && echo "the person's umlaut arrived"
            """
        Then its output contains "the person's click arrived"
        And its output contains "the person's umlaut arrived"
        # The agent's click, text and picture while the person's view is open.
        When the task's container runs:
            """
            : > /tmp/probe.txt
            xdotool mousemove 220 220 click 1
            xdotool type "zoë"
            sleep 1
            grep -aq ButtonPress /tmp/probe.txt && echo "the agent's click arrived beside the person"
            grep -aq ediaeresis /tmp/probe.txt && echo "the agent's text arrived beside the person"
            import -window root /tmp/beside.png && head -c 8 /tmp/beside.png | od -An -c | head -1
            """
        Then its output contains "the agent's click arrived beside the person"
        And its output contains "the agent's text arrived beside the person"
        And its output contains "P   N   G"
        # Killed, the command leaves nothing in the task, and the next view opens.
        When a script runs about the task:
            """
            podman exec {task} sh -c 'cat /proc/[0-9]*/cmdline 2>/dev/null' | grep -aq UNIX-CONNECT && echo "a relay runs"
            pid=$(pgrep -u "$(id -u)" -f "[p]orelo task view "{task}" --stdio" | head -1)
            kill -9 "$pid"
            for i in $(seq 50); do podman exec {task} sh -c 'cat /proc/[0-9]*/cmdline 2>/dev/null' | grep -aq UNIX-CONNECT || { echo "no relay is left"; break; }; sleep 0.2; done
            python3 -I "$HOME/view-client.py" {task} 0
            """
        Then its output contains "a relay runs"
        And its output contains "no relay is left"
        And its output contains "the view ended with 0"
        # A stop ends the screen's programs, and the return starts them again.
        When a script runs about the task:
            """
            porelo task stop {task} > /dev/null && porelo task start {task} --detach > /dev/null
            """
        Then it exits zero
        When a script runs about the task:
            """
            python3 -I "$HOME/view-client.py" {task} 0
            rm -f "$HOME/view-client.py" "$HOME/view-out.txt" "$HOME/view-before.txt"
            """
        Then its output contains "the view ended with 0"

    Scenario: a task whose project asks for no view has neither a screen nor its programs, and a view is refused
        Given a project called "unviewed" of class "offline" with a file in it
        When a task is started in "unviewed" for the "stub" agent and left running
        And the task's container runs:
            """
            echo "display '$DISPLAY'"
            for each in Xvnc openbox xdotool import; do command -v $each; done
            echo "looked"
            """
        Then its output contains "display ''"
        And its output does not contain "/bin/"
        And its output contains "looked"
        When a script runs "porelo task view {task} --stdio < /dev/null 2>&1; echo view-exit-$?" about the task
        Then its output contains "no view was opened"
        And its output contains "view-exit-69"

    # Standard runtime only: a view is refused under gVisor, whose screen this machine cannot reach.
    @standard-runtime
    Scenario: a task on Alpine starts with a screen and its browser
        Given a project called "viewalpine" of class "offline" whose project file also says:
            """
            image:
              from: "alpine:3.22"
            view:
              browser: true
            """
        When a task is started in "viewalpine" for the "stub" agent and left running
        And the task's container runs:
            """
            for each in bash Xvnc openbox xdotool import chromium; do command -v $each > /dev/null || echo "missing: $each"; done
            echo "display '$DISPLAY' of $(id -un) on $(. /etc/os-release; echo $ID)"
            xdpyinfo > /dev/null && echo "the screen answers"
            """
        Then its output contains "' of agent on alpine"
        And its output does not contain "display ''"
        And its output does not contain "missing:"
        And its output contains "the screen answers"
