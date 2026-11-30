@slow
Feature: A person tries another task's waiting work in a task without an agent

    A task started with --no-agent at another task's waiting push, pinned to the commit that was reviewed, has that
    push's head as its read-only workspace and the project's container setup, but no agent, no MCP endpoint and no
    right. The person runs a build or the tests in it with the existing attach and reads their output there; the gate
    takes no push from it, no agent can be started in it, and stop ends it.

    Background:
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "anthropic" of kind "api-key"
        And a daemon of this scenario's own

    Scenario: a task without an agent at the reviewed commit of a waiting push runs a command there and can push nothing
        Given a project called "tryout" of class "guarded" with a file in it
        When a task called "author" is started in "tryout" for the "stub" agent and left running
        And the task "author" in "tryout" pushes work whose stub review comments
        And the task "trier" is started in "tryout" without an agent at the waiting push of "author" pinned to its pushed commit
        Then it exits zero
        And its JSON answer names the commit "author" pushed, mode SHELL and no agent
        # Attach by the answer's task as it stands: the task's shell comes up in the workspace. Attach holds its
        # session until the person leaves it, so the terminal is ended after a few seconds and the task goes on.
        When a script runs about the task:
            """
            timeout 15 script -qec "porelo task attach {task}" /dev/null < /dev/null > "$HOME/attach-sequence.txt" 2>&1
            grep -a -q "agent@" "$HOME/attach-sequence.txt" && grep -a -q "/workspace" "$HOME/attach-sequence.txt"
            """
        Then it exits zero
        And the task's workspace stands on the commit "author" pushed
        # The person's command: a build or the tests in the waiting work, with its output and exit as they come.
        When a script runs "podman exec --user agent {task} sh -c 'cd /workspace && git log -1 --format=%H && ls'" about the task
        Then it exits zero
        # No agent and nothing that would serve one: no agent process, no provider or MCP socket.
        When a script runs "podman exec --user agent {task} sh -c 'ps -eo comm; ls /run/porelo 2>/dev/null'" about the task
        Then it exits zero
        # The listing ran: ps names its own column, so an empty answer cannot pass for no agent.
        And its output contains "COMMAND"
        And its output does not contain "stub"
        And its output does not contain "mcp"
        And its output does not contain "provider"
        And a push from the task straight to its gate is refused
        When a script runs "porelo task status {task} --json" about the task
        Then it exits zero
        And its output contains "\"noAgent\":true"
        When a script runs "porelo task start trier --project tryout --repository tryout --attach agent --detach"
        Then it exits non-zero
        And its output contains "NoAgent: task"
        When a script runs "porelo task stop {task}" about the task
        Then it exits zero
        When a script runs "porelo task remove {task}" about the task
        Then it exits zero

    Scenario: a start without an agent at a push that moved since the commit named is refused before anything is made
        Given a project called "trymoved" of class "guarded" with a file in it
        When a task called "author" is started in "trymoved" for the "stub" agent and left running
        And the task "author" in "trymoved" pushes work whose stub review comments
        And the task "late" is started in "trymoved" without an agent at the waiting push of "author" pinned to another commit
        Then it exits non-zero
        And its output contains "MovedSinceReview"
        When a script runs "porelo task list; podman ps -a --format '{{.Names}}'"
        Then its output does not contain "trymoved_late"
