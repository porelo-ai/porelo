# Reads porelo's printed form: the status page's ended line; endedBy and agentEnded are --json fields.
@slow @memory-limit
Feature: A task whose agent the kernel ended for memory says so and names the limit

    A task's container is held to limits.memory. Past it the kernel ends the agent and the container stays up, so
    without the reason a person sees only a task whose agent is gone. Porelo reads the reason from the kernel's own
    counts, which only a real kernel can show to mean what Porelo takes them for.

    The stub holds at most 768 MiB, and its task may take 256 MiB with as much swap: the limit reached is the task's
    own, never the account's or the machine's.

    Background:
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a project called "hungry" of class "guarded" whose project file also says:
            """
            limits:
              memory: 256m
            """

    Scenario: an agent that takes more than its task's limit is said to have reached it, until the task's next run
        Given a daemon of this scenario's own
        When a script runs:
            """
            cat > ~/hungry-reason.sh <<'SH'
            reason() {
                porelo task status porelo-hungry_big --json | python3 -c '
            import json, sys
            task = json.load(sys.stdin)
            print(sys.argv[1], "endedBy:", task.get("endedBy"), "error:", (task.get("agentEnded") or {}).get("error"))' "$1"
            }
            SH
            . ~/hungry-reason.sh
            timeout 600 porelo task start big --project hungry --repository hungry --agent stub --clearance deny \
                -P 'stub takes memory' >/dev/null 2>&1; echo "the start ended with $?"
            porelo task status porelo-hungry_big | grep -o 'its memory limit of 256m was reached' | sed 's/^/the page: /'
            reason ended
            """
        Then its output contains "the page: its memory limit of 256m was reached"
        And its output contains "ended endedBy: memory_limit error: its memory limit of 256m was reached"
        When the daemon crashes and systemd restarts it
        And a script runs:
            """
            . ~/hungry-reason.sh
            reason restarted
            porelo task stop porelo-hungry_big >/dev/null 2>&1
            reason stopped
            timeout 600 porelo task start big --project hungry --repository hungry --agent stub --clearance deny \
                -P 'say hello and stop' >/dev/null 2>&1; echo "the next start ended with $?"
            reason next
            rm -f ~/hungry-reason.sh
            porelo task remove porelo-hungry_big --force >/dev/null 2>&1
            true
            """
        Then its output contains "restarted endedBy: memory_limit error: its memory limit of 256m was reached"
        And its output contains "stopped endedBy: memory_limit error: its memory limit of 256m was reached"
        And its output contains "the next start ended with 0"
        And its output contains "next endedBy: None"

    # The machine's own kernel ends one program and the run goes on. Under gVisor all memory of the task is one program's,
    # so the whole task ends and says why.
    Scenario: a program past the limit ends alone and a stop later names no memory, or the whole task ends with it under gVisor
        When a script runs:
            """
            porelo task start small --project hungry --repository hungry --agent stub --clearance deny \
                -P 'stub sleeps 600' >/dev/null 2>&1 &
            c=porelo-hungry_small
            for i in $(seq 300); do programs_of "$c" | grep -q 'sleep 600' && break; sleep 1; done
            programs_of "$c" | grep -q 'sleep 600' && echo "the run is under way"
            # The kernel can end a second program before the memory is free: it finds these first, not the agent.
            podman exec "$c" sh -c 'echo 1000 > /proc/self/oom_score_adj; head -c 805306368 /dev/zero | tail -n 1 >/dev/null'; echo "the program ended with $?" > ~/hungry-program
            porelo task status "$c" >/dev/null 2>&1
            sleep 15
            by() { porelo task status "$c" --json | python3 -c 'import json,sys; print(json.load(sys.stdin).get("endedBy"))'; }
            case "$(podman inspect --format '{{.OCIRuntime}}' "$c")" in
                *runsc)
                    podman inspect --format '{{.State.Running}}' "$c" | grep -qx false && [ "$(by)" = memory_limit ] \
                        && echo "the limit ended what it ends under this runtime" ;;
                *)
                    grep -qx 'the program ended with 137' ~/hungry-program && programs_of "$c" | grep -q 'sleep 600' \
                        && porelo task stop "$c" >/dev/null 2>&1 && [ "$(by)" = None ] \
                        && echo "the limit ended what it ends under this runtime" ;;
            esac
            echo "$(cat ~/hungry-program), endedBy: $(by)"; rm -f ~/hungry-program
            wait
            porelo task remove "$c" --force >/dev/null 2>&1
            true
            """
        Then its output contains "the run is under way"
        And its output contains "the limit ended what it ends under this runtime"

    Scenario: a task's processes are held to its limit, and the task goes on
        Given a project called "crowded" of class "guarded" whose project file also says:
            """
            limits:
              pids: 300
            """
        When a task called "many" is started in "crowded" for the "stub" agent and left running
        And a script runs about the task:
            """
            podman exec --interactive --user agent {task} python3 -I - <<'PYTHON'
            import os, signal
            children = []
            try:
                while len(children) < 600:
                    child = os.fork()
                    if child == 0:
                        signal.pause()
                        os._exit(0)
                    children.append(child)
                print("no limit was met")
            except OSError as error:
                print("refused below the limit" if len(children) < 300 else "refused too late", error.errno)
            for child in children:
                os.kill(child, signal.SIGTERM)
                os.waitpid(child, 0)
            PYTHON
            podman exec --user agent {task} echo "the task goes on"
            """
        Then its output contains "refused below the limit 11"
        And its output contains "the task goes on"

    # Under gVisor the limit ends the whole task and not the agent alone; what is said of it is the same.
    Scenario: an offline task that reached its limit says so, keeps its files and leaves the task beside it alone
        Given a project called "starved" of class "offline" whose project file also says:
            """
            limits:
              memory: 256m
            """
        And a daemon of this scenario's own
        When a script runs:
            """
            begin() { timeout 600 porelo task start "$@" --project starved --repository starved --agent stub --clearance deny; }
            begin beside --attach shell --detach >/dev/null 2>&1; echo "the one beside started with $?"
            begin big -P 'say hello and stop' >/dev/null 2>&1; echo "the first run ended with $?"
            c=porelo-starved_big
            podman exec --user agent "$c" sh -c 'echo kept > /workspace/kept; echo kept > /home/agent/kept'
            porelo task stop "$c" >/dev/null 2>&1
            begin big -P 'stub takes memory' >/dev/null 2>&1
            porelo task status "$c" | grep -o 'its memory limit of 256m was reached' | sed 's/^/the page: /'
            porelo task status "$c" --json \
                | python3 -c 'import json,sys; print("endedBy:", json.load(sys.stdin).get("endedBy"))'
            podman exec porelo-starved_beside echo "the one beside goes on"
            porelo task stop "$c" >/dev/null 2>&1
            begin big -P 'say hello and stop' >/dev/null 2>&1; echo "the next run ended with $?"
            podman exec --user agent "$c" cat /workspace/kept /home/agent/kept | sort | uniq -c
            porelo task remove "$c" --force >/dev/null 2>&1
            porelo task remove porelo-starved_beside --force >/dev/null 2>&1
            true
            """
        Then its output contains "the one beside started with 0"
        And its output contains "the first run ended with 0"
        And its output contains "the page: its memory limit of 256m was reached"
        And its output contains "endedBy: memory_limit"
        And its output contains "the one beside goes on"
        And its output contains "the next run ended with 0"
        And its output contains "2 kept"
