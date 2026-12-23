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
            finished() {
                porelo task remove porelo-default_probe --force > /dev/null 2>&1
                porelo project default remove "$repo" > /dev/null 2>&1
                rm -rf -- "${XDG_DATA_HOME:-$HOME/.local/share}/porelo/mirrors/default/$repo.git" "$base"
            }
            trap finished EXIT
            git init -q --initial-branch=main "$app"
            git -C "$app" config user.name T
            git -C "$app" config user.email t@example.org
            echo one > "$app/README.md"
            git -C "$app" add README.md
            git -C "$app" commit -q -m first
            porelo --version
            # at_terminal <how>: runs a command at a terminal as a person does, then ends it that way
            at_terminal() {
                (cd "$app" && python3 -I - "$1" <<'EOF'
            import os, pty, re, select, subprocess, sys, time
            how = sys.argv[1]
            def helpers():
                # This account's alone: another account of the machine may run a task of the same name.
                rows = subprocess.run(["ps", "-u", str(os.getuid()), "-o", "pid,args", "--no-headers", "-ww"], capture_output=True, text=True).stdout.splitlines()
                found = {}
                for row in rows:
                    pid, args = row.split(None, 1)
                    said = re.search(r"/porelo\S* (vault serve|vault relay|gate serve|shield watch)\b", args)
                    if said and "default_probe" in args and "systemd-run" not in args:
                        found[said.group(1)] = pid
                return found
            def starting():
                return subprocess.run(["pgrep", "-u", str(os.getuid()), "-f", "porelo task start probe --agent stub$"], capture_output=True).returncode == 0
            def shell_ended():
                return os.waitid(os.P_PID, child, os.WEXITED | os.WNOHANG | os.WNOWAIT) is not None
            def porelo(*arguments):
                return subprocess.run(["porelo", "task", *arguments], capture_output=True, text=True, stdin=subprocess.DEVNULL)
            # A task brought back starts its helpers again, from the command that brings it back.
            if how in ("attach", "resume"):
                porelo("start", "probe", "--agent", "stub", "--detach", "--no-input")
                porelo("stop", "porelo-default_probe")
                print(how, "helpers of the stopped task:", len(helpers()))
            typed = "porelo task attach porelo-default_probe" if how == "attach" else "porelo task start probe --agent stub"
            child, terminal = pty.fork()
            if child == 0:
                # As 'ssh -t HOST COMMAND' runs it: the shell has no job control and ends with the command.
                if how in ("remote", "resume"):
                    os.execvp("sh", ["sh", "-c", typed + "; true"])
                os.execvp("bash", ["bash", "--norc", "-i"])
            seen = b""
            gone = False
            answered = False
            def read_for(seconds, until):
                global seen, gone, answered
                end = time.monotonic() + seconds
                while time.monotonic() < end and not gone and not until():
                    if select.select([terminal], [], [], 0.2)[0]:
                        try:
                            seen += os.read(terminal, 65536)
                        except OSError:
                            gone = True
                    # Where an ecosystem adapter knows the repository, the start offers a porelo.yml first.
                    if not answered and b"and start in 'default'? [Y/n]" in seen:
                        answered = True
                        os.write(terminal, b"n\n")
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
            read_for(180, lambda: len(helpers()) >= 4 and b"\x1b[?1049h" in seen)
            before = helpers()
            if how in ("detach", "remote", "resume"):
                os.write(terminal, b"\x02d")
                read_for(20, lambda: b"detached  porelo-default_probe" in seen)
                print(how, "said detached:", b"detached  porelo-default_probe" in seen)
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
            if len(before) < 4 or lost:
                print(seen.decode(errors="replace")[-1500:])
            # What ends a task finds its helpers by the process ids they recorded.
            porelo("stop", "porelo-default_probe")
            print(how, "after the stop:", ", ".join(sorted(helpers())) or "none")
            EOF
                )
                porelo task remove porelo-default_probe --force > /dev/null 2>&1
            }
            for how in close detach remote attach resume interrupt; do
                at_terminal "$how"
            done
            true
            """
        Then it exits zero
        And its output contains "close lost none of 4"
        And its output contains "detach lost none of 4"
        And its output contains "remote lost none of 4"
        And its output contains "attach lost none of 4"
        And its output contains "resume lost none of 4"
        And its output contains "resume helpers of the stopped task: 0"
        And its output contains "close after the stop: none"
        And its output contains "detach after the stop: none"
        And its output contains "remote after the stop: none"
        And its output contains "resume after the stop: none"
        And its output contains "attach after the stop: none"
        And its output contains "interrupt helpers before: True left: none"
