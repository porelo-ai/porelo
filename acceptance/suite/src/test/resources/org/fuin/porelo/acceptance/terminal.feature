# Reads porelo's printed form: the task list a person reads.
Feature: What a person sees at a terminal

    The suite that came before this one runs commands over ssh with no pty, so isTerminal() is
    false in everything it does. Every scenario here is one that suite cannot see, and every one
    of them was checked by hand at least once before it was written down.

    Scenario: a command that needs a name says which names it would have taken
        Given a terminal on the machine
        When I run "porelo task remove"
        Then the terminal shows "name a task"

    Scenario: a name that names nothing is not a task with no logs
        Given a terminal on the machine
        When I run "porelo task logs porelo-does-not-exist"
        Then the terminal shows "there is no task called porelo-does-not-exist"

    Scenario: doctor reports what this machine can do
        Given a terminal on the machine
        When I run "porelo doctor"
        # Doctor answers once its proof of the network block ran in a throwaway task.
        Then within 180 seconds the terminal shows "hooks registered"

    Scenario: the commands the documentation names are the ones that exist
        Given a terminal on the machine
        When I run "porelo task --help"
        Then the terminal shows "status"
        And the terminal shows "logs"
        And the terminal shows "attach"

    Scenario: a script is never asked a question
        When a script runs "porelo task attach porelo-nothing-here"
        Then it exits non-zero
        And its output does not contain "[Y/n]"

    Scenario: nothing is painted when the output is not a terminal
        When a script runs "porelo task list"
        Then its output contains no escape sequences

    Scenario: Enter reaches a program that reads the keyboard itself as a carriage return
        # An agent's own interface runs in raw mode, where a line feed (0a) is Ctrl-J - a new line inside
        # its prompt - and only a carriage return (0d), which is what Enter sends, submits.
        Given a terminal on the machine
        When I run "stty raw; echo reading-raw; head -c 6 | od -An -tx1; stty sane"
        And the terminal shows "reading-raw"
        And I enter "hello"
        Then the terminal shows "68 65 6c 6c 6f 0d"
