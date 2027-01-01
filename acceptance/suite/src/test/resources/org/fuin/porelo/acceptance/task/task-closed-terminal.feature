# Reads the processes of the machine, since a helper that is gone is what a person meets as a push that fails.
@slow @long
Feature: A task keeps its helpers when the terminal it was started at is closed

    Background:
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a daemon of this scenario's own
        And the scenario's vault is open to its daemon

    Scenario: the helpers of a task outlive the terminal, and end with an interrupted start
        When a script runs:
            """
            base=$(mktemp -d)
            repo="closed$(basename "$base" | tr 'A-Z' 'a-z' | tr -dc 'a-z0-9')"
            app="$base/$repo"
            task="porelo-${repo}_probe"
            folder="${XDG_CONFIG_HOME:-$HOME/.config}/porelo/projects/$repo"
            finished() {
                porelo task remove "$task" --force > /dev/null 2>&1
                porelo project remove "$repo" --force > /dev/null 2>&1
                rm -rf -- "$base"
            }
            trap finished EXIT
            git init -q --initial-branch=main "$app"
            git -C "$app" config user.name T
            git -C "$app" config user.email t@example.org
            echo one > "$app/README.md"
            git -C "$app" add README.md
            git -C "$app" commit -q -m first
            (umask 077; mkdir -p "$folder")
            {
                printf '%s\n' 'project:' "  name: \"$repo\"" '  security_class: "guarded"' "  upstream: \"$app\""
                project_runtime
                printf '%s\n' 'image:' '  from: "ubuntu:24.04"'
            } > "$folder/project.yml"
            porelo --version
            # at_terminal <how>: runs a command at a terminal as a person does, then ends it that way
            at_terminal() {
                (cd "$app" && python3 -I - "$1" "$repo" "$task" <<'EOF'
            import os, pty, re, select, subprocess, sys, time
            how, project, task = sys.argv[1:]
            start = ["start", "probe", "--project", project, "--repository", project, "--agent", "stub"]
            def helpers():
                # This account's alone: another account of the machine may run a task of the same name.
                rows = subprocess.run(["ps", "-u", str(os.getuid()), "-o", "pid,args", "--no-headers", "-ww"], capture_output=True, text=True).stdout.splitlines()
                found = {}
                for row in rows:
                    pid, args = row.split(None, 1)
                    said = re.search(r"/porelo\S* (vault serve|gate serve|shield watch)\b", args)
                    if said and project + "_probe" in args and "systemd-run" not in args:
                        found[said.group(1)] = pid
                return found
            def starting():
                return subprocess.run(["pgrep", "-u", str(os.getuid()), "-f", "porelo task " + " ".join(start) + "$"], capture_output=True).returncode == 0
            def shell_ended():
                return os.waitid(os.P_PID, child, os.WEXITED | os.WNOHANG | os.WNOWAIT) is not None
            def porelo(*arguments):
                return subprocess.run(["porelo", "task", *arguments], capture_output=True, text=True, stdin=subprocess.DEVNULL)
            # A task brought back starts its helpers again, from the command that brings it back.
            if how in ("attach", "resume"):
                porelo(*start, "--detach", "--no-input")
                porelo("stop", task)
                print(how, "helpers of the stopped task:", len(helpers()))
            typed = "porelo task " + ("attach " + task if how == "attach" else " ".join(start))
            child, terminal = pty.fork()
            if child == 0:
                # As 'ssh -t HOST COMMAND' runs it: the shell has no job control and ends with the command.
                if how in ("remote", "resume"):
                    os.execvp("sh", ["sh", "-c", typed + "; true"])
                os.execvp("bash", ["bash", "--norc", "-i"])
            seen = b""
            gone = False
            def read_for(seconds, until):
                global seen, gone
                end = time.monotonic() + seconds
                while time.monotonic() < end and not gone and not until():
                    if select.select([terminal], [], [], 0.2)[0]:
                        try:
                            seen += os.read(terminal, 65536)
                        except OSError:
                            gone = True
            if how not in ("remote", "resume"):
                os.write(terminal, typed.encode() + b"\n")
            if how == "attach":
                read_for(60, lambda: b"Start it and attach?" in seen)
                os.write(terminal, b"y\n")
            if how == "interrupt":
                read_for(180, lambda: len(helpers()) >= 1)
                before = helpers()
                os.write(terminal, b"\x03")
                read_for(60, lambda: not starting())
                print(how, "helpers before:", len(before) > 0, "left:", ", ".join(sorted(helpers())) or "none")
                os.close(terminal)
                sys.exit(0)
            read_for(180, lambda: len(helpers()) >= 3 and b"\x1b[?1049h" in seen)
            before = helpers()
            if how in ("detach", "remote", "resume"):
                os.write(terminal, b"\x02d")
                read_for(20, lambda: b"detached  " + task.encode() in seen)
                print(how, "said detached:", b"detached  " + task.encode() in seen)
            if how in ("remote", "resume"):
                read_for(20, shell_ended)
            os.close(terminal)
            # The whole time is needed only where none is lost.
            end = time.monotonic() + 8
            while time.monotonic() < end and helpers():
                time.sleep(0.3)
            after = helpers()
            lost = sorted(each for each in before if after.get(each) != before[each])
            print(how, "lost", ", ".join(lost) or "none", "of", len(before))
            if len(before) < 3 or lost:
                print(seen.decode(errors="replace")[-1500:])
            # What ends a task finds its helpers by the process ids they recorded.
            porelo("stop", task)
            print(how, "after the stop:", ", ".join(sorted(helpers())) or "none")
            EOF
                )
                podman container exists "$task" && echo "$1 $(runtime_held "$task")"
                porelo task remove "$task" --force > /dev/null 2>&1
            }
            for how in close detach remote attach resume interrupt; do
                at_terminal "$how"
            done
            true
            """
        Then it exits zero
        And its output contains "close lost none of 3"
        And its output contains "detach lost none of 3"
        And its output contains "remote lost none of 3"
        And its output contains "attach lost none of 3"
        And its output contains "resume lost none of 3"
        And its output contains "resume helpers of the stopped task: 0"
        And its output contains "close after the stop: none"
        And its output contains "detach after the stop: none"
        And its output contains "remote after the stop: none"
        And its output contains "resume after the stop: none"
        And its output contains "attach after the stop: none"
        And its output contains "interrupt helpers before: True left: none"
        And its output contains "close runs under the run's runtime"
        And its output contains "detach runs under the run's runtime"
        And its output contains "remote runs under the run's runtime"
        And its output contains "attach runs under the run's runtime"
        And its output contains "resume runs under the run's runtime"
