# Reads porelo's printed form: the status page's activity and ended lines.
@slow
Feature: A task left running, and what it holds

    The last stage of every agent repository asks this of its own agent with a real credential. This
    asks it of the stub with a fake one, so that the steps are proven here, on every run that has a
    machine, before three repositories depend on them.

    The credential is fake and set by this suite's own configuration, never an account's: what is
    proven is that the value is searched for and not found, and a fake value is as findable as a real
    one. The kit removes what the scenario made whether it passed or not: the local project and its checkout,
    and the scenario's own vault - the account's is never touched.

    Scenario: the credential reaches neither the task's container nor anything it logged
        Given the suite runs as an unprivileged user
        And the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a project called "live" of class "guarded" with a file in it
        When a task is started in "live" for the "stub" agent and left running
        Then the task's container environment does not contain the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        And no log the task left contains the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        When the task's container runs:
            """
            echo "handed in: ${PORELO_ACCEPTANCE_MODEL}"
            """
        Then it exits zero
        And its output contains "handed in: stub-model"
        # The stub's CLI posts to the provider through the socket it was given; that request is the broker's to log.
        When the task's container runs:
            """
            porelo-stub-cli
            """
        Then the task's broker saw a request
        And no log the task left contains the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        # A relay that entered a task waits until its starter confirmed the run it entered. One nobody releases -
        # here its input ends at once - listens on nothing, records nothing and ends non-zero.
        When a script runs:
            """
            dir=$(mktemp -d)
            porelo vault relay --listen 18433 --pid 1 --pid-started 2026-01-01T00:00:00Z \
                --socket "$dir/none.sock" --pid-file "$dir/relay.pid" </dev/null 2>&1; echo "exit $?"
            [ -e "$dir/relay.pid" ] || echo "no relay record"
            """
        Then its output contains "exit 69"
        And its output contains "nothing was opened"
        And its output contains "no relay record"
        And no log the task left contains the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        # The task's own relay, released by its starter on rootless podman, still serves.
        When the task's container runs:
            """
            porelo-stub-cli
            """
        Then the task's broker saw a request
        # The broker holds the real credential: it cannot be core-dumped or read by a debugger of the same user. Its own
        # entries under /proc then belong to root, which is how the kernel shows a process that is not dumpable.
        When a script runs:
            """
            brokers=0; dumpable=0
            for pid in $(pgrep -u "$(id -u)" -f '[p]orelo vault serve'); do
              brokers=$((brokers + 1))
              [ "$(stat -c %U "/proc/$pid/environ")" = root ] || dumpable=$((dumpable + 1))
            done
            echo "brokers running: $brokers, dumpable: $dumpable"
            """
        Then its output does not contain "brokers running: 0,"
        And its output contains "dumpable: 0"

    Scenario: an agent whose provider refused it says so, with the provider's words, and is not called idle
        # The operator's run: the provider answered 402, the agent ended, and the task said "idle", then "working".
        # The stub's last act is one call to its provider, which refuses the fake key; the stub reads that answer
        # as the end of its run.
        Given the suite runs as an unprivileged user
        And the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a project called "refused" of class "guarded" with a file in it
        When a script runs:
            """
            timeout 900 porelo task start asked --project refused --repository refused --agent stub -P 'say hello' \
                --detach --clearance deny >/dev/null 2>&1; echo "start exit $?"
            for i in $(seq 1 45); do
              said=$(porelo task status porelo-refused_asked 2>&1)
              echo "$said" | grep -q '^ended' && break
              sleep 2
            done
            echo "$said" | grep -E '^(activity|ended) '
            """
        Then its output contains "start exit 0"
        And its output has a line matching "activity +ended"
        And its output has a line matching "ended +with an error at .*: the provider - .+"
