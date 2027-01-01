@slow
Feature: The steps of a start stand in the account's journal

    Whoever looks for where a start's time goes reads its steps from the journal: one line when a step begins and one
    when it ends, by the command and by the daemon alike, with nothing in them but the task's name.

    Background:
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a project called "steplines" of class "guarded" with a file in it

    Scenario: a start by the command and one by the daemon each leave every step's beginning and end
        Given a daemon of this scenario's own
        When a script runs:
            """
            since=$(date +%s)
            # The journal takes a line a moment after it was handed over.
            lines() { for i in $(seq 20); do said=$(journalctl --user -t porelo-steps --since "@$since" -o cat --no-pager | grep -F " task=$1 ");
                printf '%s\n' "$said" | grep -q "$2" && break; sleep 0.5; done; printf '%s\n' "$said"; }
            porelo task start cli --project steplines --repository steplines --agent stub --clearance deny \
                --prompt "marker-prompt" >/dev/null 2>&1
            lines porelo-steplines_cli "start-agent end" | sed 's/^/command: /'
            porelo task start again --project steplines --repository steplines --agent stub --clearance deny \
                --prompt "marker-prompt" >/dev/null 2>&1
            lines porelo-steplines_again "start-agent end" > ~/step-again.lines
            sed 's/^/again: /' ~/step-again.lines
            # A part stands between the two lines of the image, whose own are the first and the last.
            sed -n '/ start-image start/,/ start-image end /p' ~/step-again.lines | grep -c " image-[a-z]* end " | sed 's/^/parts within the image: /'
            grep -c " image-[a-z]* end " ~/step-again.lines | sed 's/^/parts in all: /'
            rm -f ~/step-again.lines
            porelo task remove porelo-steplines_again --force >/dev/null 2>&1
            ask_daemon 600 TaskControl/Start '{"task":"window","project":"steplines","agent":"stub","repository":"steplines","clearance":"deny","keep":true}' >/dev/null 2>&1
            lines porelo-steplines_window "start-task end" | sed 's/^/daemon: /'
            # Written before the start has read its project, so it names no task.
            journalctl --user -t porelo-steps --since "@$since" -o cat --no-pager | grep -F " porelod[" | grep -F " task=- start-request " | sed 's/^/daemon, unnamed: /'
            porelo task stop porelo-steplines_window >/dev/null 2>&1
            again=$(date +%s); sleep 1
            ask_daemon 600 TaskControl/Start '{"task":"window","project":"steplines","agent":"stub","repository":"steplines","clearance":"deny","keep":true}' >/dev/null 2>&1
            for i in $(seq 20); do back=$(journalctl --user -t porelo-steps --since "@$again" -o cat --no-pager | grep -F " task=porelo-steplines_window start-"); printf '%s\n' "$back" | grep -q "start-task end" && break; sleep 0.5; done
            printf '%s\n' "$back" | sed 's/^/brought back: /'
            journalctl --user -t porelo-steps --since "@$since" -o cat --no-pager | grep -E "marker-prompt|$HOME|\.git" && echo "a line says too much"
            porelo task remove porelo-steplines_cli --force >/dev/null 2>&1
            porelo task remove porelo-steplines_window --force >/dev/null 2>&1
            lines porelo-steplines_window "start-helpers end" | grep -c "start-helpers end" | sed 's/^/after the removal: /'
            """
        Then its output has a line matching "command: [0-9-]+T[0-9:]+[.][0-9]{3}Z porelo\[[0-9]+\] step=[0-9]+ task=porelo-steplines_cli start-source end result=ok ms=[0-9]+"
        And its output has a line matching "command: .* porelo\[[0-9]+\] step=[0-9]+ task=porelo-steplines_cli start-image start"
        And its output has a line matching "command: .* porelo\[[0-9]+\] step=[0-9]+ task=porelo-steplines_cli start-image end result=ok ms=[0-9]+"
        And its output has a line matching "command: .* porelo\[[0-9]+\] step=[0-9]+ task=porelo-steplines_cli image-base end result=ok cache=(all|some|none) ms=[0-9]+"
        And its output has a line matching "command: .* porelo\[[0-9]+\] step=[0-9]+ task=porelo-steplines_cli image-prepare end result=ok ms=[0-9]+"
        And its output has a line matching "again: .* task=porelo-steplines_again image-base end result=ok cache=all ms=[0-9]+"
        And its output has a line matching "command: .* porelo\[[0-9]+\] step=[0-9]+ task=porelo-steplines_cli image-packages end result=ok cache=(all|some|none) ms=[0-9]+"
        And its output has a line matching "command: .* porelo\[[0-9]+\] step=[0-9]+ task=porelo-steplines_cli image-agent end result=ok cache=(all|some|none) ms=[0-9]+"
        And its output has a line matching "command: .* porelo\[[0-9]+\] step=[0-9]+ task=porelo-steplines_cli image-end end result=ok cache=(all|some|none) ms=[0-9]+"
        And its output has a line matching "again: .* task=porelo-steplines_again image-packages end result=ok cache=all ms=[0-9]+"
        And its output has a line matching "again: .* task=porelo-steplines_again image-agent end result=ok cache=all ms=[0-9]+"
        And its output has a line matching "again: .* task=porelo-steplines_again image-end end result=ok cache=all ms=[0-9]+"
        And its output contains "parts within the image: 5"
        And its output contains "parts in all: 5"
        And its output does not contain "image-other"
        And its output has a line matching "command: .* porelo\[[0-9]+\] step=[0-9]+ task=porelo-steplines_cli start-container end result=ok ms=[0-9]+"
        And its output has a line matching "command: .* porelo\[[0-9]+\] step=[0-9]+ task=porelo-steplines_cli start-agent end result=ok ms=[0-9]+"
        And its output has a line matching "daemon: .* porelod\[[0-9]+\] step=[0-9]+ task=porelo-steplines_window start-checks end result=ok ms=[0-9]+"
        And its output has a line matching "daemon: .* porelod\[[0-9]+\] step=[0-9]+ task=porelo-steplines_window start-helpers end result=ok ms=[0-9]+"
        And its output has a line matching "command: .* porelo\[[0-9]+\] step=1 task=porelo-steplines_cli start-task end result=ok ms=[0-9]+"
        And its output has a line matching "daemon, unnamed: .* porelod\[[0-9]+\] step=[0-9]+ task=- start-request end result=ok ms=[0-9]+"
        And its output has a line matching "daemon: .* porelod\[[0-9]+\] step=[0-9]+ task=porelo-steplines_window start-files end result=ok ms=[0-9]+"
        And its output has a line matching "daemon: .* porelod\[[0-9]+\] step=[0-9]+ task=porelo-steplines_window start-task end result=ok ms=[0-9]+"
        And its output has a line matching "brought back: .* porelod\[[0-9]+\] step=[0-9]+ task=porelo-steplines_window start-task end result=ok ms=[0-9]+"
        And its output does not contain "a line says too much"
        And its output contains "after the removal: 1"

    Scenario: a start that is refused ends its step as failed
        When a script runs:
            """
            since=$(date +%s)
            porelo task start refused --project steplines --repository steplines --agent no-such-agent --clearance deny \
                --prompt "marker-prompt" >/dev/null 2>&1
            echo "the start exits $?"
            for i in $(seq 20); do
                said=$(journalctl --user -t porelo-steps --since "@$since" -o cat --no-pager)
                printf '%s\n' "$said" | grep -q "start-task end" && break; sleep 0.5
            done
            printf '%s\n' "$said"
            """
        Then its output does not contain "the start exits 0"
        And its output has a line matching ".* porelo\[[0-9]+\] step=[0-9]+ task=porelo-steplines_refused start-[a-z]+ end result=failed ms=[0-9]+"
        And its output has a line matching ".* porelo\[[0-9]+\] step=[0-9]+ task=porelo-steplines_refused start-task end result=failed ms=[0-9]+"

    # Guards a journal that holds what a person typed, and a wait for them that reads as a command that hangs.
    Scenario: a passphrase typed and a question answered at a terminal each leave one wait without their words
        Given a terminal on the machine
        When I run "date +%s > ~/step-waits.since; porelo vault lock"
        And I run "porelo task start asked --project steplines --repository steplines --agent stub --attach shell --detach --clearance deny; echo start-ended-$?"
        Then within 60 seconds the terminal shows "Vault passphrase"
        When I type "acceptance"
        Then within 600 seconds the terminal shows "start-ended-0"
        When I run "porelo task stop porelo-steplines_asked; echo stop-ended-$?"
        Then within 120 seconds the terminal shows "stop-ended-0"
        When I run "porelo task attach porelo-steplines_asked"
        Then within 60 seconds the terminal shows "Start it and attach? [Y/n]"
        When I type "n"
        And a script runs:
            """
            said() { journalctl --user -t porelo-steps --since "@$(cat ~/step-waits.since)" -o cat --no-pager; }
            # The journal takes a line a moment after it was handed over.
            for i in $(seq 20); do said | grep -q "wait-question end" && break; sleep 0.5; done
            said | grep " wait-"
            said | grep -c " wait-passphrase " | sed 's/^/passphrase lines: /'
            said | grep -c " wait-question " | sed 's/^/question lines: /'
            said | grep -E "acceptance|Start it|Vault passphrase" && echo "a line says too much"
            porelo task remove porelo-steplines_asked --force >/dev/null 2>&1
            rm -f ~/step-waits.since
            """
        Then its output has a line matching ".* porelo\[[0-9]+\] step=[0-9]+ task=porelo-steplines_asked wait-passphrase end result=ok ms=[0-9]+"
        And its output has a line matching ".* porelo\[[0-9]+\] step=[0-9]+ task=porelo-steplines_asked wait-question end result=ok ms=[0-9]+"
        And its output contains "passphrase lines: 2"
        And its output contains "question lines: 2"
        And its output does not contain "a line says too much"
