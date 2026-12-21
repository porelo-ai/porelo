@slow
Feature: The stub plays an analysis agent, handing back one result after another

    A caller drives an analysis against real Porelo with the stub as its agent. A '.porelo-stub-analysis' in its
    workspace makes the stub, whatever its prompt says, write the file's sections, split by a line '---', to the file
    its guide names under "The file this task hands back": the first at once, the second after the pause its first
    line 'seconds <n>' names, and each further one after a message a person tells it; the run ends after the last.
    The daemon's Result with now takes the newest file while the task runs, so each result is read as it stands, a
    question to the person inside it.

    Scenario: an analysing stub's results are read one after another while it runs, the third after a tell
        Given the suite runs as an unprivileged user
        And the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a project called "analysed" of class "guarded" with a file in it
        And a script runs:
            """
            cd ~/analysed
            printf '%s\n' 'seconds 30' 'first result' '---' 'second result' 'Question: which branch holds the release?' '---' \
                'third result' > .porelo-stub-analysis
            git add .porelo-stub-analysis && git commit -q -m 'an analysis in three results'
            """
        And a daemon of this scenario's own
        # The run lasts until its last result, so its start goes on in the background; the task and the start are
        # removed after the scenario, whether it passed or not.
        When a task called "analyst" is started in "analysed" for the stub agent in the background, handing back "analysis.md", with the prompt:
            """
            Analyse the repository and hand back what you find.
            """
        # The image may be built first.
        Then within 600 seconds the daemon's Result with now for the task "analyst" of "analysed" reads:
            """
            first result
            """
        And within 120 seconds the daemon's Result with now for the task "analyst" of "analysed" reads:
            """
            second result
            Question: which branch holds the release?
            """
        When a script runs "printf 'go on' | porelo talk tell porelo-analysed_analyst"
        Then it exits zero
        And within 120 seconds the daemon's Result with now for the task "analyst" of "analysed" reads:
            """
            third result
            """
        When a script runs:
            """
            log=~/porelo-analysed_analyst.start.log
            for i in $(seq 90); do grep -q '^start exit' "$log" && break; sleep 2; done
            grep -o 'stub: result [0-9] written\|stub: told, writing result [0-9]\|^start exit [0-9]*' "$log"
            rm -f "$log"
            """
        Then its output contains "stub: result 1 written"
        And its output contains "stub: result 2 written"
        And its output contains "stub: told, writing result 3"
        And its output contains "stub: result 3 written"
        And its output contains "start exit 0"
