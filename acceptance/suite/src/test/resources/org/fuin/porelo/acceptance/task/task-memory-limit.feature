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

    Scenario: a task a person stopped names no memory though a program in it was ended for it before
        When a script runs:
            """
            porelo task start small --project hungry --repository hungry --agent stub --clearance deny \
                -P 'stub sleeps 600' >/dev/null 2>&1 &
            c=porelo-hungry_small
            for i in $(seq 300); do podman top "$c" args 2>/dev/null | grep -q 'sleep 600' && break; sleep 1; done
            podman top "$c" args 2>/dev/null | grep -q 'sleep 600' && echo "the run is under way"
            # The kernel can end a second program before the memory is free: it finds these first, not the agent.
            podman exec "$c" sh -c 'echo 1000 > /proc/self/oom_score_adj; head -c 805306368 /dev/zero | tail -n 1 >/dev/null'; echo "the program ended with $?"
            porelo task status "$c" >/dev/null 2>&1
            sleep 15
            podman top "$c" args 2>/dev/null | grep -q 'sleep 600' && echo "the run goes on"
            porelo task stop "$c" >/dev/null 2>&1; echo "the stop ended with $?"
            wait $!; echo "the run ended with $?"
            porelo task status "$c" --json \
                | python3 -c 'import json,sys; print("stopped endedBy:", json.load(sys.stdin).get("endedBy"))'
            porelo task remove "$c" --force >/dev/null 2>&1
            true
            """
        Then its output contains "the run is under way"
        And its output contains "the program ended with 137"
        And its output contains "the run goes on"
        And its output contains "the stop ended with 0"
        And its output contains "stopped endedBy: None"

    # Under gVisor the limit ends the whole task and not the agent alone; what is said of it is the same.
    @offline-task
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
