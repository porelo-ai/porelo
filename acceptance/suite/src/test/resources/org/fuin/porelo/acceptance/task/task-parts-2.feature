# Reads porelo's printed form: the start's refusal; that no row lists a task is a --json field.
@slow @long
Feature: What a task holds is what its start names, through its own endpoint, at its gate and in its messages (part 2)

    A start names the parts of a task: its workspace, the project's services and its
    rights. The rights decide what the task's own MCP endpoint carries beyond reading, which waiting push it reads,
    and whether it pushes; a task started through an endpoint holds at most what its parent holds; a task that reads
    another task's work sends nothing but to its review. Each task here runs the stub agent; what it does through its
    endpoint it does from inside its container, with the token its guide names. A project whose file has an `mcp`
    section gives its tasks an endpoint only through the daemon, so its tasks are started there.

    # The task row in List and Watch always carries the same four members, each written out (a start naming none as
    # the default set). A start naming no part gets own work, the project's services, push and reply.
    # readOnly, allRepositories and noGate stay as the choice of the workspace.
    Scenario: a start naming no part shows the default set, and one without a gate shows no workspace and no right
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a project called "partless" of class "guarded" with a file in it
        And a daemon of this scenario's own
        When a task called "plain" is started in "partless" for the stub agent naming no part and left running
        Then the daemon lists the task "plain" of "partless" with these parts:
            | workspace       | own         |
            | rights          | push, reply |
            | projectServices | true        |
            | readLanded      | []          |
        When a task called "ungated" is started in "partless" for the stub agent with the options "--no-gate" and left running
        Then the daemon lists the task "ungated" of "partless" with these parts:
            | workspace | none |
            | rights    |      |

    # --role and --reads are gone. A start that breaks one of Porelo's own start rules is refused; the command line
    # exits 64 with "porelo: StartRuleBroken: <rule> (<detail>)".
    Scenario Outline: a start by hand refuses the options that are gone and a push without its own work
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a project called "partless" of class "guarded" with a file in it
        When a script runs 'porelo task start refused --project partless --repository partless --agent stub --detach --clearance deny <options>; echo "exit $?"'
        Then its output contains "<said>"
        And its output contains "exit <exit>"
        When a script runs "podman ps -a --format '{{.Names}}'"
        Then its output does not contain "partless_refused"

        Examples:
            | options                     | said                                                | exit |
            | --role reviewer             | '--role' is not an option of 'porelo task start'    | 64   |
            | --reads author              | '--reads' is not an option of 'porelo task start'   | 64   |
            | --right push --read-only    | porelo: StartRuleBroken: pushWithoutOwnWork         | 64   |

    # `porelo task start --right <name>` (repeatable; any `--right` replaces the default rights).
    Scenario: a task at its own work started with reply alone has its push refused at its gate
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a project called "partless" of class "guarded" with a file in it
        And a daemon of this scenario's own
        When a task called "replier" is started in "partless" for the stub agent with the options "--right reply" and left running
        Then the daemon lists the task "replier" of "partless" with these parts:
            | workspace | own   |
            | rights    | reply |
        And a push from the task is refused
        When a script runs "porelo gate pending --project partless"
        Then its output does not contain "replier"

    # A message such a task hands to any recipient but its own review is refused before it reaches a transport's
    # queue, a moderation or a budget, and the task is told why, naming the rule. A task at its own work is enrolled
    # and sends as today.
    Scenario: a task that reads another task's waiting push sends nothing to a peer, while a task at its own work does
        Given the suite runs as an unprivileged user
        And the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a message transport "parked" that keeps every message waiting is installed
        And a project called "sender" of class "guarded" whose project file also says:
            """
            mail:
              peers:
                outside:
                  address: "parked:waiting"
                  mode: allow
            """
        And a daemon of this scenario's own
        And the scenario's vault is open to its daemon
        # Certified, so the daemon signs what it sends: an unsigned message is held for a person.
        When a certified task is started in "sender" for the stub agent and left running
        And a script runs about the task:
            """
            podman exec --user agent {task} sh -c 'cd /workspace && echo sent >> README.md && git add README.md && git -c user.email=agent@localhost -c user.name=agent commit -qm "acceptance: work another task reads" && timeout 30 git push -q porelo HEAD:"$PORELO_TASK_REF"'
            """
        Then it exits zero
        When the task's agent hands its mailbox a message to "outside" saying "own work goes out"
        And a script runs "porelo talk pass {task}" about the task
        Then within 60 seconds this script about the task exits zero:
            """
            grep -qs '"event":"queued".*"peer":"outside","detail":"parked"' "${XDG_STATE_HOME:-$HOME/.local/state}/porelo/mail/"{task}"/record/log.jsonl"
            """
        # The transport's send defers, so the message waits in its queue instead of being held for a person; what
        # the queue, the hold and the talk log hold is shown if it does not.
        And within 60 seconds this script about the task exits zero:
            """
            d="${XDG_STATE_HOME:-$HOME/.local/state}/porelo/mail/"{task}; ls -R "$d/queue" "$d/hold" 2>&1; porelo talk log {task} 2>&1 | tail -4
            ls "$d/queue/parked/deferred/" 2>/dev/null | grep -q '\.json$'
            """
        When the task "reader" is started in "sender" at the waiting push of "sender" for the stub agent with the rights "reply" and left running
        And the task's agent hands its mailbox a message to "outside" saying "reading work stays here"
        And a script runs "porelo talk pass {task}" about the task
        Then within 60 seconds this script about the task exits zero:
            """
            podman exec --user agent {task} sh -c 'cat /run/porelo/mail/inbox/new/* /run/porelo/mail/inbox/cur/* 2>/dev/null' | grep -q readsAnothersWork
            """
        When a script runs about the task:
            """
            q="${XDG_STATE_HOME:-$HOME/.local/state}/porelo/mail/"{task}"/queue"
            if grep -rqs 'reading work stays here' "$q"; then echo "the reader's message is queued"; fi
            if grep -qs '"event":"queued"' "${q%/queue}/record/log.jsonl"; then echo "the reader's message is queued"; fi
            find "$q" -type f 2>/dev/null | sed 's/^/queued: /'
            """
        Then its output does not contain "the reader's message is queued"
        And its output does not contain "queued: "
        When a script runs:
            """
            for t in $(podman ps -a --format '{{.Names}}' | grep '^porelo-sender_'); do porelo task remove "$t" --force > /dev/null 2>&1; done
            places="${XDG_STATE_HOME:-$HOME/.local/state}/porelo/organization-projects"
            rm -f "$places/sender.json" "$places/sender.git"
            true
            """
