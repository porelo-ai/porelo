# Reads porelo's printed form: the status page's file line.
@slow
Feature: A file handed to a running task, and one a person takes out

    Something the work needs and git must not hold - a build log, a screenshot, a specification - is handed to a
    running task with 'porelo task give'. It appears whole in /porelo/files, which holds nothing else, readable by the
    agent and not its to change; it never lands in the work; and every hand-in is written down, also after the task
    is gone. The other way only a person takes a file, one at a time with 'porelo task take-out', once they accept
    that it comes from an agent.

    Scenario: a file handed in is read whole in /porelo/files, cannot be changed by the agent, and is written down
        Given the suite runs as an unprivileged user
        And the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a project called "handin" of class "guarded" with a file in it
        When a task is started in "handin" for the "stub" agent and left running
        # There before anything is handed in, and empty; and the guide its agent is given names it.
        And the task's container runs:
            """
            ls -A /porelo/files | wc -l | sed 's/^/files before: /'
            grep -q 'build-<commit>.txt' /run/porelo/guide/README.md && echo "the guide names the builds"
            echo more >> /run/porelo/guide/README.md 2>/dev/null || echo "the guide is not the agent's to change"
            """
        Then its output contains "files before: 0"
        And its output contains "the guide names the builds"
        And its output contains "the guide is not the agent's to change"
        When a script runs about the task:
            """
            dir=$(mktemp -d)
            yes 'the build failed here' | head -c 5000000 > "$dir/build.log"
            porelo task give {task} "$dir/build.log"; echo "give exit $?"
            porelo task give {task} "$dir/build.log" --as ../escape; echo "escape exit $?"
            rm -rf "$dir"
            """
        Then its output contains "give exit 0"
        And its output contains "given     "
        And its output contains "escape exit 65"
        When the task's container runs:
            """
            echo "task sha256 $(sha256sum /porelo/files/build.log | cut -c1-64)"
            stat -c 'owner %U mode %a' /porelo/files/build.log
            rm -f /porelo/files/build.log 2>/dev/null; test -e /porelo/files/build.log && echo "still there"
            cd /workspace && git status --porcelain | wc -l | sed 's/^/work changed: /'
            """
        Then its output contains "owner root mode 644"
        And its output contains "still there"
        And its output contains "work changed: 0"
        And its output contains "task sha256 2cbca959b926a368a22ed78204ea084ab8b7d9caae53fc4b20a6b457c2d77725"
        When a script runs about the task:
            """
            porelo task status {task} | grep '^file '
            porelo task take-back {task} build.log; echo "take-back exit $?"
            porelo task files {task}
            """
        Then its output contains "/porelo/files/build.log  5000000 bytes"
        And its output contains "take-back exit 0"
        And its output has a line matching ".*given .*5000000 .*build.log"
        And its output has a line matching ".*taken back .*build.log"
        When the task's container runs:
            """
            ls -A /porelo/files | wc -l | sed 's/^/files after: /'
            """
        Then its output contains "files after: 0"

    Scenario: a person takes the same bytes out of a running and a stopped task, and nothing without accepting the reminder
        Given the suite runs as an unprivileged user
        And the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a project called "takeout" of class "guarded" with a file in it
        When a task is started in "takeout" for the "stub" agent and left running
        And a script runs about the task:
            """
            dir=$(mktemp -d)
            podman exec --user agent {task} sh -c 'head -c 3000000 /dev/urandom > /workspace/report.bin'
            want=$(podman exec --user agent {task} sha256sum /workspace/report.bin | cut -c1-64)
            same() { test "$(sha256sum "$1" | cut -c1-64)" = "$want" && echo "$2: the same $(stat -c '%s bytes, mode %a' "$1")"; }
            porelo task take-out {task} /workspace/report.bin "$dir" < /dev/null; echo "not accepted: exit $?"
            ls -A "$dir" | wc -l | sed 's/^/files without accepting: /'
            porelo task take-out {task} /workspace/report.bin "$dir" --accept-reminder; echo "running: exit $?"
            same "$dir/report.bin" running
            porelo task stop {task} > /dev/null 2>&1
            porelo task take-out {task} /workspace/report.bin "$dir/again" --accept-reminder; echo "stopped: exit $?"
            same "$dir/again" stopped
            echo "it runs afterwards: $(podman container inspect --format '{{.State.Running}}' {task})"
            rm -rf "$dir"
            """
        Then its output contains "not accepted: exit 65"
        And its output contains "files without accepting: 0"
        And its output contains "running: exit 0"
        And its output contains "running: the same 3000000 bytes, mode 600"
        And its output contains "stopped: exit 0"
        And its output contains "stopped: the same 3000000 bytes, mode 600"
        And its output contains "it runs afterwards: false"

    Scenario: a file the task's own porelo-mcp fetched comes in over the task's socket alone and names its address
        Given the suite runs as an unprivileged user
        And the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a project called "fetching" of class "guarded" whose project file also says:
            """
            mcp:
              methods: ["List"]
              agents:
                stub:
            """
        And a daemon of this scenario's own
        And the scenario's vault is open to its daemon
        When a task called "plain" is started in "fetching" through the daemon for the stub agent and left running
        And a script runs:
            """
            { daemon_python; cat <<'PY'; } | python3 - porelo-fetching_plain
            import base64, glob, hashlib, subprocess, sys
            runtime = os.environ.get("XDG_RUNTIME_DIR", "/run/user/%d" % os.getuid())
            sockets = glob.glob(os.path.join(runtime, "**", sys.argv[1] + ".daemon.sock"), recursive=True)
            print("sockets:", len(sockets))
            if not sockets:
                sys.exit(subprocess.run(["podman", "ps", "-a", "--filter", "name=" + sys.argv[1]]).returncode or 1)
            whole = b"a fetched line\n" * 1000
            def part(start, end, name="notes.txt", source="https://files.example/files/7/notes.txt", at=sockets[0]):
                return daemon_ask("TaskFiles/HandInFetched", {
                    "name": name, "bytes": len(whole), "sha256": hashlib.sha256(whole).hexdigest(),
                    "offset": start, "part": base64.b64encode(whole[start:end]).decode(), "from": source}, at=at)
            print("described to the person:", "/TaskFiles/HandInFetched" in daemon_paths())
            print("asked by the person:", part(0, 7000, at=None).get("error"))
            refused = part(0, len(whole), "user.txt", "https://user@files.example/files/7")
            print("with a user:", refused.get("error"), json.dumps(refused.get("parameters")))
            first = part(0, 7000)
            print("first part:", first.get("received"), "file" in first)
            last = part(7000, len(whole))
            print("last part:", last.get("received"), last.get("file", {}).get("from"))
            PY
            porelo task files porelo-fetching_plain
            podman exec --user agent porelo-fetching_plain sh -c '
                ls -A /porelo/files | sed "s/^/in the task: /"
                echo "lines read: $(grep -c "a fetched line" /porelo/files/notes.txt)"
                echo more 2>/dev/null >> /porelo/files/notes.txt || echo "not the agent to change"
                rm -f /porelo/files/notes.txt 2>/dev/null; test -e /porelo/files/notes.txt && echo "still there"'
            """
        Then its output contains "sockets: 1"
        And its output contains "described to the person: False"
        And its output contains "asked by the person: MethodNotFound"
        And its output contains "with a user: InvalidParameter"
        And its output contains "first part: 7000 False"
        And its output contains "last part: 15000 https://files.example/files/7/notes.txt"
        And its output contains "fetched from https://files.example/files/7/notes.txt"
        And its output contains "in the task: notes.txt"
        And its output does not contain "in the task: user.txt"
        And its output contains "lines read: 1000"
        And its output contains "not the agent to change"
        And its output contains "still there"
