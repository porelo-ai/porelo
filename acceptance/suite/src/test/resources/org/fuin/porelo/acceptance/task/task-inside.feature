# Reads porelo's facts as --json fields: the stub's trailer from porelo agents --json.
@slow @offline-task
Feature: Being inside a task, the way a person is
    # --agent is named because this machine may have more than one installed. CI builds and installs
    # only the stub, so the scenarios passed there without it and could never pass on a machine that
    # also carries a real agent - which is every machine a person develops on. Which agent is in the
    # image is irrelevant to everything below; being silent about it was a hidden dependency on the
    # CI environment's roster.

    These drive a real container: they build an image, start a task, and type into the shell it
    opens. Minutes rather than seconds, and tagged so an ordinary run can leave them out.

    What makes them worth the time is that nothing else can see any of it. The workspace, the
    prompt, what a bare push does and what leaving the shell decides are all things that exist only
    once somebody is inside.

    Every scenario removes its task at the end. It did not have to before the lifecycle cut: every
    run made its own container and leaving the shell removed it. Now there is one container per
    project and task and it is kept when you leave, so a scenario that does not clean up hands the
    next one a task that is already running - which 'start' refuses, correctly, and which reads as
    a hang while the harness waits for a prompt that will never come.

    Scenario: the workspace holds the project, not just a .git directory
        Given a project called "accept" with a file in it
        And a terminal on the machine
        When I run "porelo task start shell --project accept --repository accept --agent stub --attach shell"
        And I wait for the shell inside the container
        And I run "ls -A /workspace"
        Then the terminal shows "README.md"
        And the terminal shows ".git"
        # No search domain of the host: it named the place the task runs in, and multiplied every lookup.
        When I run "echo search-lines-$(grep -c '^search' /etc/resolv.conf)"
        Then the terminal shows "search-lines-0"
        When I run "exit"
        Then the terminal shows "ready$"
        And a script runs "porelo task remove porelo-accept_shell --force"

    Scenario: the prompt inside a task says which task it is
        Given a project called "accept" with a file in it
        And a terminal on the machine
        When I run "porelo task start shell --project accept --repository accept --agent stub --attach shell"
        And I wait for the shell inside the container
        Then the terminal shows "porelo[accept/shell]"
        When I run "exit"
        Then the terminal shows "ready$"
        And a script runs "porelo task remove porelo-accept_shell --force"

    Scenario: a bare push inside a task reaches the gate, not a branch in the mirror
        Given a project called "accept" with a file in it
        And a terminal on the machine
        When I run "porelo task start shell --project accept --repository accept --agent stub --attach shell"
        And I wait for the shell inside the container
        And I run "cd /workspace && echo work > NEW.md && git add -A && git commit -q -m work && git push"
        Then the terminal shows "refs/porelo/incoming"
        # The gate advertises no incoming ref: a pull takes the branch the task started from.
        When I run "git pull -q && echo pulled-$((1+1))"
        Then the terminal shows "pulled-2"
        When I run "exit"
        Then the terminal shows "ready$"
        # Rejected, not left behind: a new task called shell is refused while work of an earlier one waits at the gate.
        And a script runs:
            """
            reviewed=$(porelo gate review shell --project accept --repository accept | sed -n 's/^reviewed  //p')
            porelo gate reject shell --project accept --repository accept --commit "$reviewed"
            """
        And a script runs "porelo task remove porelo-accept_shell --force"

    # The trailer is the agent's to print and Porelo's one commit-msg hook's to apply; the agent's command is
    # read from 'porelo agents --verbose', so nothing here names what the stub prints.
    Scenario: a commit inside a task carries its agent's trailer and no co-author line
        Given a project called "accept" with a file in it
        And a terminal on the machine
        When I run "porelo task start shell --project accept --repository accept --agent stub --attach shell"
        And I wait for the shell inside the container
        And I run "cd /workspace && echo work > NEW.md && git add -A && git commit -q -m work -m 'Co-Authored-By: Someone <someone@example.invalid>' && echo committed-$((1+1))"
        Then the terminal shows "committed-2"
        # The stub's trailer command, as 'porelo agents --json' declares it, run in the task: what it prints is
        # what the commit must end with.
        When a script runs:
            """
            words=$(porelo agents --json | python3 -c 'import json,sys; a=next(a for a in json.load(sys.stdin)["agents"] if a["name"] == "stub"); print(" ".join(a["trailer"] or []))')
            [ -n "$words" ] || echo "no trailer command is shown"
            want=$(podman exec --user agent -w /workspace porelo-accept_shell $words /dev/null) || echo "the trailer command failed"
            got=$(podman exec --user agent -w /workspace porelo-accept_shell git log -1 --format='%(trailers:only,unfold)') || echo "git log failed"
            [ -n "$want" ] && [ "$got" = "$want" ] && echo "the commit carries the trailer its agent prints"
            message=$(podman exec --user agent -w /workspace porelo-accept_shell git log -1 --format=%B) || echo "git log failed"
            printf '%s\n' "$message" | grep -qi '^co-authored-by:' && echo "a co-author line is left"
            """
        Then its output contains "the commit carries the trailer its agent prints"
        And its output does not contain "failed"
        And its output does not contain "a co-author line is left"
        And its output does not contain "no trailer command is shown"
        When I run "exit"
        Then the terminal shows "ready$"
        And a script runs "porelo task remove porelo-accept_shell --force"

    # --rm, because that is what the scenario is about. Keeping became the DEFAULT at the lifecycle
    # cut, so without it nothing was ever going to be removed, there was nothing to refuse, and the
    # message this asserts had no reason to be printed. The scenario has been silently describing
    # pre-cut behaviour ever since - which nobody could notice, because it runs nowhere.
    Scenario: leaving a shell with work in it keeps the task rather than discarding it
        Given a project called "accept" with a file in it
        And a terminal on the machine
        When I run "porelo task start shell --project accept --repository accept --agent stub --attach shell --rm"
        And I wait for the shell inside the container
        And I run "echo uncommitted >> /workspace/README.md"
        And I run "exit"
        Then the terminal shows "never reached the gate"
        And a script runs "porelo task remove porelo-accept_shell --force"

    Scenario: a task and its image build size their workers from the CPU limit
        Given a project called "cpu-bound" of class "offline" whose project file also says:
            """
            image:
              from: "ubuntu:24.04"
              run: |
                RUN nproc > /build-nproc
            limits:
              cpus: 1
            """
        And a terminal on the machine
        When I run "porelo task start shell --project cpu-bound --repository cpu-bound --agent stub --attach shell"
        And I wait for the shell inside the container
        And I run "printf 'task nproc %s\n' \"$(nproc)\"; printf 'build nproc %s\n' \"$(cat /build-nproc)\""
        Then the terminal shows "task nproc 1"
        And the terminal shows "build nproc 1"
        When I run "exit"
        Then the terminal shows "ready$"
        And a script runs "porelo task remove porelo-cpu-bound_shell --force"
