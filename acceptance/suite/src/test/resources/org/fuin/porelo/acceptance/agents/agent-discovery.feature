# Reads porelo's printed form: the agents list's FROM column and its note on the other copy; the stub's found_by is a --json field.
Feature: Which agent runs, when a machine has more than one copy of it

    Porelo finds an agent it was never linked against, as the adapter in a directory of its own. Two
    copies of the same adapter resolve to the one found first - the precedence every other part of
    Porelo follows - and the other is named. Wrong invisibly otherwise: both copies look
    plausible, and the only symptom is a run behaving unlike the version on the screen.

    Scenario: an installed agent is found
        When a script runs "porelo agents"
        Then it exits zero
        And its output has a line matching "stub +porelo-stub-cli +.*"

    Scenario: the copy found first is the one that runs, and the other one is named
        # Asserted on the FROM column - the binary that actually runs - and not only on the "ignored"
        # line: that message is built from the losing side and reads the same whichever side won.
        When a script runs:
            """
            from=$(porelo agents --json | python3 -c 'import json,sys; print(next(a for a in json.load(sys.stdin)["agents"] if a["name"] == "stub")["found_by"])')
            extra=$(mktemp -d)
            mkdir -m 755 "$extra/stub" && cp "$from" "$extra/stub/adapter"
            porelo agents --directory "$extra" > "$extra/said" 2>&1
            echo "exit $?"
            runs=$(awk '$1 == "stub" { print $NF }' "$extra/said")
            [ "$runs" = "$extra/stub/adapter" ] && echo "the copy found first runs" || echo "$runs runs"
            grep -q "^ignored .*$from\$" "$extra/said" && echo "the other copy is named"
            rm -rf "$extra"
            """
        Then its output contains "the copy found first runs"
        And its output contains "the other copy is named"
        # Nothing is broken - one copy runs - so nothing reading the exit code may take it for a failure.
        And its output contains "exit 0"
