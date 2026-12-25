@slow @long
Feature: Porelo shows an agent waiting for a person, read by the agent's own declaration

    An agent declares what waiting for a person looks like in its own output; Porelo reads the screen tmux
    draws in an attached task, and the records an unattended run wrote, and says what that declaration
    finds - as a reading, never as a fact, and never by a rule of its own. The stub is the agent here: it
    declares its trust question, and with '.porelo-stub-asks' in its workspace it asks it. The steps ask
    Porelo, never the screen: an agent repository proves its own declaration the same way.

    Background:
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"

    Scenario: an attached agent that puts a question to the person is shown waiting
        Given a project called "waits" of class "guarded" with a file in it
        And a script runs:
            """
            cd ~/waits && touch .porelo-stub-asks && git add -A && git commit -q -m 'ask first'
            """
        And a terminal on the machine
        When I run "porelo task start attended --project waits --repository waits --agent stub --clearance deny"
        Then porelo shows the "stub" agent in task "attended" of "waits" waiting for a person
        And a script runs "porelo task remove porelo-waits_attended --force"

    Scenario: an attached agent at work is shown not waiting, and stays so
        Given a project called "works" of class "guarded" with a file in it
        And a terminal on the machine
        When I run "porelo task start attended --project works --repository works --agent stub --clearance deny"
        Then the "stub" agent in task "attended" of "works" reaches work without being asked anything
        And porelo shows the "stub" agent in task "attended" of "works" not waiting for a person
        And a script runs "porelo task remove porelo-works_attended --force"

    Scenario: an attached agent that answered rests at its prompt and is said to
        # The stub's at_rest is its ready line with no step of work under it: having answered the line typed, it
        # waits for the next.
        Given a project called "rests" of class "guarded" with a file in it
        And a terminal on the machine
        When I run "porelo task start attended --project rests --repository rests --agent stub --clearance deny"
        Then the "stub" agent in task "attended" of "rests" reaches work without being asked anything
        When I enter "lantern"
        Then the screen of task "attended" of "rests" shows "stub: noted lantern"
        And porelo shows the "stub" agent in task "attended" of "rests" at rest
        And a script runs "porelo task remove porelo-rests_attended --force"

    # A step every 30 seconds: the stub pushes at every tenth step, and a push waiting at the gate
    # rightly reads as waiting, so its first push must come long after this scenario's bound.
    Scenario: an attached agent at work is said to be working, never at rest
        Given a project called "busy" of class "guarded" with a file in it
        And a script runs:
            """
            cd ~/busy && echo 30 > .porelo-stub-works && git add -A && git commit -q -m 'work until stopped'
            """
        And a terminal on the machine
        When I run "porelo task start attended --project busy --repository busy --agent stub --clearance deny"
        Then the "stub" agent in task "attended" of "busy" reaches work without being asked anything
        And porelo shows the "stub" agent in task "attended" of "busy" working
        And a script runs "porelo task remove porelo-busy_attended --force"

    Scenario: the begin and the end of an agent's question are written to the account's journal, once each
        Given a daemon of this scenario's own
        And a project called "asks" of class "guarded" with a file in it
        And a script runs:
            """
            cd ~/asks && touch .porelo-stub-asks && git add -A && git commit -q -m 'ask first'
            date +%s > ~/asks.since
            """
        And a terminal on the machine
        When I run "porelo task start attended --project asks --repository asks --agent stub --clearance deny"
        Then porelo shows the "stub" agent in task "attended" of "asks" waiting for a person
        When a script runs:
            """
            journal() { journalctl --user -t porelo-steps --since "@$(cat ~/asks.since)" -o cat --no-pager; }
            asked() { journal | grep -F " event=agent-question task=porelo-asks_attended "; }
            until_said() { for i in $(seq 40); do asked | grep -q "$1" && break; sleep 0.5; done; }
            until_said waiting
            # Several looks more, each of which finds the same question.
            sleep 10
            asked | sed 's/^/while it asks: /'
            echo "lines while it asks: $(asked | wc -l)"
            porelo task remove porelo-asks_attended --force >/dev/null 2>&1
            until_said over
            sleep 4
            asked | tail -n 1 | sed 's/^/after the removal: /'
            echo "lines after the removal: $(asked | wc -l)"
            journal | grep -i "trust" && echo "a line says too much"
            rm ~/asks.since
            """
        Then its output has a line matching "while it asks: [0-9-]+T[0-9:]+[.][0-9]{3}Z porelod\[[0-9]+\] event=agent-question task=porelo-asks_attended waiting"
        And its output has a line matching "lines while it asks: 1"
        And its output has a line matching "after the removal: .* porelod\[[0-9]+\] event=agent-question task=porelo-asks_attended over"
        And its output has a line matching "lines after the removal: 2"
        And its output does not contain "a line says too much"

    Scenario: an agent that comes to rest is written to the account's journal once, with no question
        Given a daemon of this scenario's own
        And a project called "settles" of class "guarded" with a file in it
        And a script runs:
            """
            date +%s > ~/settles.since
            """
        And a terminal on the machine
        When I run "porelo task start attended --project settles --repository settles --agent stub --clearance deny"
        Then the "stub" agent in task "attended" of "settles" reaches work without being asked anything
        When a script runs:
            """
            said() { journalctl --user -t porelo-steps --since "@$(cat ~/settles.since)" -o cat --no-pager |
                grep " event=agent-$1 task=porelo-settles_attended "; }
            for i in $(seq 40); do said activity | grep -q "at rest$" && break; sleep 0.5; done
            sleep 10
            echo "at rest: $(said activity | grep -c 'at rest$')"
            porelo task remove porelo-settles_attended --force >/dev/null 2>&1
            for i in $(seq 40); do said activity | grep -q "dead$" && break; sleep 0.5; done
            said activity | tail -n 1 | sed 's/^/last: /'
            echo "questions: $(said question | wc -l)"
            rm ~/settles.since
            """
        Then its output has a line matching "at rest: 1"
        And its output has a line matching "last: .* porelod\[[0-9]+\] event=agent-activity task=porelo-settles_attended dead"
        And its output has a line matching "questions: 0"

    Scenario: what a finished unattended run said last is shown without opening its log
        Given a project called "ran" of class "guarded" with a file in it
        When a task called "run" nobody is watching is started in "ran" for the "stub" agent and ends within 120 seconds
        Then porelo says task "run" of "ran" last said "stub: finished"
