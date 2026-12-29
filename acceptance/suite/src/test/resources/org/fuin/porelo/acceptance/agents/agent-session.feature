@slow @long
Feature: A task that comes back continues the conversation it was having

    Where an agent declares how it names its sessions, Porelo records the one a task's agent was running -
    from an unattended run's records, or from an attached agent's own session files when the task stops -
    and starting the task again continues it, and says so. Removing the task forgets it. The stub is the
    agent here: it names a session per run and keeps its first prompt in it, and, given '--resume' with a
    session it kept, says it continued it and what that first prompt was.

    Background:
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"

    Scenario: an unattended run started again continues its session, and a removed task starts fresh
        Given a project called "cont" of class "guarded" with a file in it
        When a task called "talk" nobody is watching is started in "cont" for the "stub" agent and ends within 120 seconds
        Then porelo says task "talk" of "cont" last said "stub: finished"
        And porelo says task "talk" of "cont" has a session to continue
        When a script runs "porelo task stop porelo-cont_talk"
        And a task called "talk" nobody is watching is started in "cont" for the "stub" agent and ends within 120 seconds
        Then porelo says task "talk" of "cont" last said "stub: continued, remembering hello"
        # Removing the task forgets its session: a new task of the same name has nothing to continue.
        When a script runs "porelo task remove porelo-cont_talk --force"
        And a task called "talk" nobody is watching is started in "cont" for the "stub" agent and ends within 120 seconds
        Then porelo says task "talk" of "cont" last said "stub: finished"
        And a script runs "porelo task remove porelo-cont_talk --force"

    Scenario: an attached agent stopped and started again continues its session
        Given a project called "back" of class "guarded" with a file in it
        And a terminal on the machine
        When I run "porelo task start attended --project back --repository back --agent stub --clearance deny"
        Then the "stub" agent in task "attended" of "back" reaches work without being asked anything
        When a script runs "porelo task stop porelo-back_attended"
        Then porelo says task "attended" of "back" has a session to continue
        Given a terminal on the machine
        When I run "porelo task start attended --project back --repository back --agent stub --clearance deny"
        Then the screen of task "attended" of "back" shows "stub: continuing"
        And a script runs "porelo task remove porelo-back_attended --force"

    Scenario: a task stopped and started again is the same container, with a file outside its workspace
        Given a project called "same" of class "guarded" with a file in it
        When a task called "kept" is started in "same" for the "stub" agent and left running
        And a script runs about the task:
            """
            set -e
            before=$(podman container inspect --format '{{.Id}}' {task})
            podman exec --user agent {task} sh -c 'echo kept-marker > /home/agent/kept.txt'
            porelo task stop {task}
            test "$(podman container inspect --format '{{.State.Running}}' {task})" = false
            porelo task start {task} --detach --clearance deny
            after=$(podman container inspect --format '{{.Id}}' {task})
            if [ "$before" = "$after" ]; then echo "the same container"; fi
            podman exec --user agent {task} cat /home/agent/kept.txt
            """
        Then it exits zero
        And its output contains "the same container"
        And its output contains "kept-marker"
        And a script runs "porelo task remove {task} --force" about the task

    Scenario: an attended session asked for at once runs its prompt with nobody attached and a message wakes it
        # What a window asks of a host's daemon when it opens an attended task on its prompt: the session starts in
        # the task's own screen as a first attach would start it, and the call answers once it stands.
        Given a project called "opened" of class "guarded" with a file in it
        And a daemon of this scenario's own
        When a script runs:
            """
            reply=$(ask_daemon 600 TaskControl/Start '{"task":"atonce","project":"opened","agent":"stub","repository":"opened","mode":"AGENT","prompt":"say hello","openSession":true,"clearance":"deny"}' 2>/dev/null)
            container=$(printf '%s' "$reply" | grep -oE '"container":"[^"]*"' | head -1 | cut -d'"' -f4)
            echo "started: ${container:-nothing}"
            printf '%s' "$reply" | grep -oE '"exitCode":[0-9]+' | head -1 | sed 's/^/answered: /'
            """
        Then its output contains "started: porelo-opened_atonce"
        And its output contains 'answered: "exitCode":0'
        And the screen of task "atonce" of "opened" shows "stub: opened on say hello"
        And the screen of task "atonce" of "opened" shows "stub: at work, nothing asked"
        When a script runs "printf 'echo marker' | porelo talk tell porelo-opened_atonce"
        Then it exits zero
        And its output contains "woken     its agent, at its prompt"
        # A person writes in the agent's input when the next message arrives: it is handed over beside their text,
        # which neither gains a character nor is sent. The pause is what Porelo keeps after a wake.
        When a script runs:
            """
            keys() { podman exec --user root porelo-opened_atonce tmux -S /run/porelo-tmux/tmux "$@"; }
            taken() { podman exec --user agent porelo-opened_atonce cat /home/agent/.porelo-stub-taken; }
            before=$(taken | wc -l)
            sleep 12
            keys send-keys -t porelo -l 'half a sen'
            printf 'echo again' | porelo talk tell porelo-opened_atonce
            echo "handed over: $(($(taken | wc -l) - before))"
            keys capture-pane -p -t porelo | grep . | tail -n 1 | sed 's/^/its input: [/; s/ *$/]/'
            """
        Then its output contains "handed over: 1"
        And its output contains "its input: [half a sen]"
        When a script runs "podman container inspect --format 'running={{.State.Running}}' porelo-opened_atonce"
        Then its output contains "running=true"
        And a script runs "porelo task remove porelo-opened_atonce --force"
