# Reads porelo's printed form: the start's refusal; that no row lists a task is a --json field.
@slow @long
Feature: What a task holds is what its start names, through its own endpoint, at its gate and in its messages (part 1)

    A start names the parts of a task: its workspace, the project's services and its
    rights. The rights decide what the task's own MCP endpoint carries beyond reading, which waiting push it reads,
    and whether it pushes; a task started through an endpoint holds at most what its parent holds; a task that reads
    another task's work sends nothing but to its review. Each task here runs the stub agent; what it does through its
    endpoint it does from inside its container, with the token its guide names. A project whose file has an `mcp`
    section gives its tasks an endpoint only through the daemon, so its tasks are started there.

    # What a task does through its own endpoint is decided per task: it carries Start, Stop, Done and Report only
    # where the task's recorded rights hold start, stop, done and report. A method the task's rights lack answers as
    # one the endpoint does not have.
    Scenario: a task holding report and not start reports its result and cannot start a task through its endpoint
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a project called "parted" of class "guarded" whose project file also says:
            """
            limits:
              reports: 1
            mcp:
              methods: ["List", "Pending", "Review", "Start", "Report"]
              agents:
                stub:
              tasks: 2
              minutes: 5
            """
        And a daemon of this scenario's own
        And the scenario's vault is open to its daemon
        # A task name's reports outlive its task, numbered on: an earlier run's file would start this one's at 2.
        When a script runs:
            """
            rm -f -- "${XDG_STATE_HOME:-$HOME/.local/state}/porelo/work/porelo-parted_reporter.reports"
            """
        Then it exits zero
        When a task called "reporter" is started in "parted" through the daemon for the stub agent with the rights "report" and left running
        Then the daemon lists the task "reporter" of "parted" with these parts:
            | workspace | own    |
            | rights    | report |
        And the own endpoint of the task "reporter" offers "List, Pending, Review, Report" and not "Start"
        # Report takes the socket's own task, which its container names: "{container}" stands for it.
        When the task "reporter" calls "Report" on its own endpoint with:
            """
            {"task": "{container}", "kind": "status", "text": "The stub reported its result."}
            """
        Then its output has a line matching '.*"seq" *: *1\b.*'
        When a script runs "porelo task reports {task}" about the task
        Then it exits zero
        And its output contains "The stub reported its result."
        When the task "reporter" calls "Start" on its own endpoint with:
            """
            {"project": "parted", "repository": "parted", "task": "unstarted", "agent": "stub",
             "prompt": "never run", "minutes": 1}
            """
        Then its output mentions one of "No tool 'Start', MethodNotFound"
        When a script runs "porelo task list --json"
        Then its JSON answer has no entry in "tasks" whose "name" is "porelo-parted_unstarted"

    # A task started through a task's endpoint gets at most the workspace, equipment and rights of the task that
    # starts it; a start asking more is refused StartRuleBroken with the rule exceedsParent, naming what exceeds.
    Scenario: a task holding start starts a child with fewer rights and is refused one with more
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a project called "parted" of class "guarded" whose project file also says:
            """
            limits:
              reports: 1
            mcp:
              methods: ["List", "Pending", "Review", "Start", "Report"]
              agents:
                stub:
              tasks: 2
              minutes: 5
            """
        And a daemon of this scenario's own
        And the scenario's vault is open to its daemon
        When a task called "starter" is started in "parted" through the daemon for the stub agent with the rights "push, reply, start" and left running
        Then the own endpoint of the task "starter" offers "List, Pending, Review, Start" and not "Report"
        When the task "starter" calls "Start" on its own endpoint with:
            """
            {"project": "parted", "repository": "parted", "task": "fewer", "agent": "stub",
             "prompt": "a child holding less than its parent", "minutes": 1, "rights": ["reply"]}
            """
        Then its output has a line matching '.*"exitCode" *: *0\b.*'
        And the daemon lists the task "fewer" of "parted" with these parts:
            | workspace       | own    |
            | rights          | reply  |
            | projectServices | true   |
        When the task "starter" calls "Start" on its own endpoint with:
            """
            {"project": "parted", "repository": "parted", "task": "wider", "agent": "stub",
             "prompt": "a child holding more than its parent", "minutes": 1,
             "rights": ["push", "reply", "start", "stop"]}
            """
        Then its output contains "StartRuleBroken"
        And its output contains "exceedsParent"
        And its output contains "rights stop"
        When a script runs "porelo task list --json"
        Then its JSON answer has no entry in "tasks" whose "name" is "porelo-parted_wider"

    # Pending, Review and ReviewPage answer a task only for the push that is its place: the pushing task for its
    # own. Every other waiting push of the project is absent from Pending and refused by the other two as no such
    # push.
    Scenario: a task at its own push reads its own waiting push through Pending and not another task's
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a project called "parted" of class "guarded" whose project file also says:
            """
            mcp:
              methods: ["List", "Pending", "Review"]
              agents:
                stub:
              tasks: 2
              minutes: 5
            """
        And a daemon of this scenario's own
        And the scenario's vault is open to its daemon
        When a task called "author" is started in "parted" through the daemon for the stub agent and left running
        And a task called "bystander" is started in "parted" through the daemon for the stub agent and left running
        And the task "author" pushes a change to its gate
        And the task "bystander" pushes a change to its gate
        # Both wait at the gate, as a person sees it.
        When a script runs "porelo gate pending --project parted"
        Then its output has a line matching "author +\S+ +[0-9a-f]+ +acceptance: the change of author( +gvisor)?"
        And its output has a line matching "bystander +\S+ +[0-9a-f]+ +acceptance: the change of bystander( +gvisor)?"
        When the task "author" calls "Pending" on its own endpoint with:
            """
            {"project": "parted"}
            """
        Then its output has a line matching '.*"name" *: *"author".*'
        And its output contains "acceptance: the change of author"
        And its output does not contain "bystander"
        When the task "author" calls "Review" on its own endpoint with:
            """
            {"project": "parted", "name": "author"}
            """
        Then its output contains "acceptance: the change of author"
        When the task "author" calls "Review" on its own endpoint with:
            """
            {"project": "parted", "name": "bystander"}
            """
        Then its output contains "NoSuchPush"
        And its output does not contain "acceptance: the change of bystander"

    # Start's fromLanded names a task whose work was approved: the new one's workspace starts at that commit, its
    # review shows its own change alone, and both hold after the first task is removed.
    Scenario: a task started on another one's landed work has it in its workspace and is reviewed for its own change
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a project called "chained" of class "guarded" with a file in it
        And a daemon of this scenario's own
        And the scenario's vault is open to its daemon
        When a task called "first" is started in "chained" through the daemon for the stub agent and left running
        And the task "first" pushes a change to its gate
        And a script runs:
            """
            reviewed=$(porelo gate review first --project chained | sed -n 's/^reviewed  //p')
            porelo gate approve first --project chained --commit "$reviewed" --upstream ~/chained --branch porelo/first \
                >/dev/null 2>&1; echo "approve exit $?"
            porelo task remove porelo-chained_first --force >/dev/null 2>&1; echo "removed exit $?"
            """
        Then its output contains "approve exit 0"
        And its output contains "removed exit 0"
        When a task called "second" is started in "chained" through the daemon for the stub agent on the landed work of "first" and left running
        Then its output has a line matching '.*"baseCommit" *: *"[0-9a-f]{40}".*'
        And its output has a line matching '.*"baseBehind(Why)?" *:.*'
        When a script runs "podman exec --user agent {task} git -C /workspace log -1 --format=%s" about the task
        Then its output contains "acceptance: the change of first"
        When the task "second" pushes a change to its gate
        And a script runs "porelo gate review second --project chained"
        Then its output contains "acceptance: the change of second"
        And its output does not contain "acceptance: the change of first"
