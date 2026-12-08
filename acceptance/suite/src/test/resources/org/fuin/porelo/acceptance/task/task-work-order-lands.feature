@slow
Feature: A task whose work order says to push lands its work

    A program that hands out work gives an unattended task its prompt opening with 'Work order:'. The stub reads a
    'stub sleeps' and a 'stub pushes' line there, as an author does, so the run lasts a while and pushes its work
    before it ends. The push waits at the gate; once the person approves it onto the task's own branch, the task's
    row names where it landed: whoever hands out the next work waits for that landing.

    Scenario: an unattended task's pushed work lands on its own branch and its row says so
        Given the suite runs as an unprivileged user
        And the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a project called "ordered" of class "guarded" with a file in it
        When a script runs:
            """
            prompt=$(printf 'Work order:\nstub sleeps 5\nstub pushes\n\nContext:\nnone\n')
            started=$(date +%s)
            porelo task start authored --project ordered --repository ordered --agent stub -P "$prompt" --clearance deny \
                >~/ordered-start.log 2>&1; echo "start exit $?"
            echo "lasted $(( $(date +%s) - started )) s"
            grep -o 'stub: pushed its work\|stub: its push failed' ~/ordered-start.log | sort -u
            reviewed=$(porelo gate review authored --project ordered | sed -n 's/^reviewed  //p')
            porelo gate approve authored --project ordered --commit "$reviewed" --upstream ~/ordered --branch porelo/authored \
                >/dev/null 2>&1; echo "approve exit $?"
            git -C ~/ordered log --format='upstream %s' -1 porelo/authored
            for i in $(seq 30); do
                landed=$(printf '%s\0' '{"method":"org.fuin.porelo.Tasks1.List","parameters":{}}' \
                    | timeout 60 porelo daemon connect 2>/dev/null | tr '\0' '\n' | python3 -c '
            import json, sys
            for line in sys.stdin:
                line = line.strip()
                if not line:
                    continue
                for row in json.loads(line).get("parameters", {}).get("tasks", []):
                    if any(str(row.get(key, "")).endswith("authored") for key in ("name", "container")):
                        for each in row.get("landed") or []:
                            print("landed on " + each.get("branch", ""))
                            print("entry " + json.dumps(each, sort_keys=True))')
                [ -n "$landed" ] && break
                sleep 2
            done
            printf '%s\n' "${landed:-no landing recorded}"
            porelo task records --project ordered --since 2026-01-01 --json | python3 -c '
            import json, sys
            found = json.load(sys.stdin)
            rows = found["records"] if isinstance(found, dict) else found
            for row in rows:
                if str(row.get("task", "")).endswith("authored"):
                    print("record name " + str(row.get("name")))
                    for each in row.get("landed") or []:
                        print("record landed on " + each.get("branch", ""))'
            rm -f ~/ordered-start.log
            porelo task remove porelo-ordered_authored --force >/dev/null 2>&1; echo "removed exit $?"
            """
        Then its output contains "start exit 0"
        And its output has a line matching "lasted ([5-9]|[1-9][0-9]+) s"
        And its output contains "approve exit 0"
        And its output contains "upstream stub: work"
        And its output contains "landed on porelo/authored"
        And its output contains "record landed on porelo/authored"
        And its output contains "removed exit 0"
        And its output contains "record name authored"
