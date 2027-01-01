# Reads porelo's printed form: the list's mark on a task held with less protection; the facts behind it are --json fields.
@slow
Feature: A task held with less protection is marked, and so is what it hands over

    Which protections a task lacks is this machine's own record of it. What stands there is changed by hand here,
    since no task of either runtime lacks the gate, the network block or the credentials outside.

    Scenario: a task without a gate is marked in the list, and its push keeps the mark of the moment it arrived
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a project called "marked" of class "guarded" with a file in it
        When a task called "held" is started in "marked" for the "stub" agent and left running
        And a script runs about the task:
            """
            lacks={state}/lacks
            record="${XDG_STATE_HOME:-$HOME/.local/state}/porelo/work/"{task}.json
            # A start writes both: the list reads the first, an arriving push the task's record.
            records() {
                python3 -I -c '
            import json, sys
            with open(sys.argv[1]) as read:
                record = json.load(read)
            print("the record lacked", " ".join(record["lacks"]) or "nothing")
            record["lacks"] = open(sys.argv[2]).read().split()
            with open(sys.argv[1], "w") as write:
                json.dump(record, write)
            ' "$record" "$lacks"
            }
            row() {
                porelo task list --json | python3 -I -c '
            import json, sys
            def rows(found):
                if isinstance(found, dict):
                    if "weaker" in found:
                        yield found
                    for each in found.values():
                        yield from rows(each)
                elif isinstance(found, list):
                    for each in found:
                        yield from rows(each)
            for each in rows(json.load(sys.stdin)):
                if sys.argv[2] in each.values():
                    gate = "gate" in each["lacks"] if "lacks" in each else "unknown"
                    print(sys.argv[1] + ": runtime", "named" if each.get("runtime") else "unknown", "weaker", each["weaker"], "lacks the gate", gate)
            ' "$1" {task}
                porelo task list | grep -q 'weaker' && echo "$1: the list marks a task" || echo "$1: the list marks none"
            }
            push() {
                podman exec --user agent {task} sh -c "cd /workspace && echo $1 >> README.md && git add -A \
                    && git -c user.email=agent@localhost -c user.name=agent commit -qm 'acceptance: $1' \
                    && timeout 30 git push -q porelo HEAD:\"\$PORELO_TASK_REF\"" && echo "$1 was pushed"
            }
            marked() { porelo gate pending --project marked | grep -q weaker && echo "$1: the push is marked" || echo "$1: the push is not marked"; }
            row "as started"
            push ordinary; marked "as started"
            cp "$lacks" "$lacks.kept" && printf 'gate\nsecurity_label\n' > "$lacks" && records
            row "without a gate"
            marked "without a gate, pushed before"
            push later; marked "without a gate, pushed since"
            porelo gate pending --project marked
            rm "$lacks"; row "nothing recorded"
            mv "$lacks.kept" "$lacks"; records; row "as before"
            marked "as before"
            porelo task remove {task} --force > /dev/null 2>&1; echo "remove exit $?"
            marked "the task is gone"
            """
        Then its output contains "as started: runtime named weaker False lacks the gate False"
        And its output contains "as started: the list marks none"
        And its output contains "ordinary was pushed"
        And its output contains "as started: the push is not marked"
        And its output contains "the record lacked"
        And its output contains "without a gate: runtime named weaker True lacks the gate True"
        And its output contains "without a gate: the list marks a task"
        And its output contains "without a gate, pushed before: the push is not marked"
        And its output contains "without a gate, pushed since: the push is marked"
        And its output contains "nothing recorded: runtime named weaker True lacks the gate unknown"
        And its output contains "the record lacked gate security_label"
        And its output contains "as before: runtime named weaker False lacks the gate False"
        And its output contains "as before: the push is marked"
        And its output contains "remove exit 0"
        And its output contains "the task is gone: the push is marked"
