# Reads porelo's facts as --json fields: the task's row of porelo task list --json.
# Reads porelo's printed form: what a start that nobody certifies tells the person.
@slow @long
Feature: A start through the daemon has the person's own computer certify its task

    A host holds no person's agent, and starts no task uncertified. So an interface asks the daemon's
    Start with certify, signs what its stream asks at the person's computer, and answers by Certify on
    another connection. Whether the machine is a host changes what happens without a certificate, not
    this way of getting one, so a machine that is no host shows it.

    Background:
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a project called "certifying" of class "guarded" with a file in it
        And a daemon of this scenario's own

    Scenario: a certificate from the person's computer starts the task, and a refusal starts nothing
        # The project as an organization places it, naming the one key that may certify its tasks.
        When a script runs:
            """
            work=~/certifying/.git/person; mkdir -p "$work"
            ssh-keygen -q -t ed25519 -N '' -C person -f "$work/person"
            places="${XDG_STATE_HOME:-$HOME/.local/state}/porelo/organization-projects"
            mkdir -p "$places"
            ln -sfnT ~/certifying "$places/certifying.git"
            python3 - "$work/person.pub" "$places/certifying.json" <<'PY'
            import json, sys
            key = " ".join(open(sys.argv[1]).read().split()[:2])
            json.dump({"project": "certifying", "revision": "c0", "address": "https://forge.example/certifying.git",
                       "fetch_from": None, "homeserver": None, "room": None,
                       "signing_keys": [{"login": "person", "role": "member", "key": key, "valid_from": "2000-01-01",
                                         "valid_until": "2999-01-01", "revoked_since": None}]},
                      open(sys.argv[2], "w"))
            PY
            { daemon_python; cat <<'PY'; } > "$work/start.py"
            import datetime, subprocess, sys
            task, answer, work = sys.argv[1], sys.argv[2], sys.argv[3]
            def sign(asked):
                public = os.path.join(work, task + ".pub")
                open(public, "w").write(asked["key"] + "\n")
                end = datetime.datetime.fromisoformat(asked["valid_before"].replace("Z", "+00:00"))
                now = datetime.datetime.now(datetime.timezone.utc) - datetime.timedelta(seconds=60)
                subprocess.run(["ssh-keygen", "-q", "-s", os.path.join(work, "person"), "-I", asked["key_id"],
                                "-n", asked["principal"],
                                "-V", now.strftime("%Y%m%d%H%M%SZ") + ":" + end.strftime("%Y%m%d%H%M%SZ"), public],
                               check=True)
                return open(os.path.join(work, task + "-cert.pub")).read().strip()
            asked = 0
            for event, reply in daemon_stream("TaskControl/Start", {
                    "task": task, "project": "certifying", "agent": "stub", "repository": "certifying",
                    "clearance": "deny", "keep": True, "certify": True}):
                if event == "error":
                    print("error:", json.dumps(reply))
                if "certify" in reply:
                    asked += 1
                    wanted = reply["certify"]
                    print("asked for:", wanted["principal"])
                    print("certifiers:", len(wanted["certifiers"]))
                    answering = {"start": wanted["start"]}
                    if answer == "sign":
                        answering["certificate"] = sign(wanted)
                    else:
                        answering["refused"] = answer
                    answered = daemon_ask("TaskCertificates/Certify", answering)
                    print("certify answered:", "error" not in answered)
                    spent = daemon_ask("TaskCertificates/Certify", answering)
                    print("answered again:", spent.get("error", "accepted"))
                if reply.get("line"):
                    print("line:", reply["line"])
                if event != "more":
                    print("exit code:", reply.get("exitCode"))
                    print("action:", reply.get("action"))
            print("asked:", asked)
            PY
            """
        Then it exits zero
        When a script runs:
            """
            timeout 600 python3 ~/certifying/.git/person/start.py refused 'no key of yours here' ~/certifying/.git/person
            echo "containers: $(podman ps -a --format '{{.Names}}' | grep -c porelo-certifying_refused)"
            """
        Then its output contains "asked for: task:certifying:refused"
        And its output contains "certifiers: 1"
        And its output contains "certify answered: True"
        And its output contains "NoSuchStart"
        And its output contains "did not certify task:certifying:refused: no key of yours here"
        And its output contains "exit code: 65"
        And its output contains "containers: 0"
        When a script runs:
            """
            timeout 900 python3 ~/certifying/.git/person/start.py signed sign ~/certifying/.git/person
            ask_daemon 60 TaskControl/List 2>/dev/null | python3 -c '
            import json, sys
            for row in json.loads(sys.stdin.readline())["tasks"]:
                if row.get("name", "").endswith("certifying_signed"):
                    print("certified:", row.get("certified"))
                    print("certified until set:", bool(row.get("certifiedUntil")))'
            """
        Then its output contains "asked for: task:certifying:signed"
        And its output contains "certify answered: True"
        And its output contains "exit code: 0"
        And its output contains "certified: True"
        And its output contains "certified until set: True"
        When a script runs:
            """
            porelo task remove porelo-certifying_signed --force >/dev/null 2>&1
            places="${XDG_STATE_HOME:-$HOME/.local/state}/porelo/organization-projects"
            rm -f "$places/certifying.json" "$places/certifying.git"
            true
            """
        # The refused start is finished: no claim of it holds the vault, which clears in one step.
        When a script runs:
            """
            porelo vault clear --yes --force </dev/null 2>&1; echo "clear $?"
            test -f "$PORELO_VAULT" && echo "the vault file is still there"
            """
        Then its output contains "clear 0"
        And its output does not contain "unfinished"
        And its output does not contain "the vault file is still there"

    Scenario: in a project of no organization the person's own identity card certifies its tasks
        When a script runs:
            """
            base=$(mktemp -d)
            kept="${XDG_CONFIG_HOME:-$HOME/.config}/porelo/identity"
            [ ! -e "$kept" ] || mv "$kept" "$base/kept"
            unset SSH_AUTH_SOCK SSH_AGENT_PID
            put_back() {
                for each in $(porelo task list --json | python3 -c 'import json, sys
            for row in json.load(sys.stdin)["tasks"]:
                if row["project"] == "certifying": print(row["task"])'); do
                    porelo task remove "porelo-certifying_$each" --force > /dev/null 2>&1
                done
                porelo task certify --stock certifying --for nightly --end > /dev/null 2>&1
                rm -rf "$kept"
                [ ! -e "$base/kept" ] || mv "$base/kept" "$kept"
                ssh-agent -k > /dev/null 2>&1
                rm -rf "$base"
            }
            trap put_back EXIT
            ssh-keygen -q -t ed25519 -N '' -C other -f "$base/other"
            ssh-keygen -q -t ed25519 -N '' -C person -f "$base/person"
            eval "$(ssh-agent -a "$base/agent")" > /dev/null
            ssh-add -q "$base/other"
            ssh-add -q "$base/person"

            signer() {
                python3 - "$1" "$base/person.pub" <<'PY'
            import glob, json, os, subprocess, sys
            wanted = subprocess.run(["ssh-keygen", "-lf", sys.argv[2]], check=True, capture_output=True,
                                    text=True).stdout.split()[1]
            state = os.environ.get("XDG_STATE_HOME") or os.path.expanduser("~/.local/state")
            records = [json.load(open(each)) for each in glob.glob(state + "/porelo/task-certificates/*.json")]
            mine = [each for each in records if each["task"].startswith(sys.argv[1]) and each["signed_by"] == wanted]
            print(sys.argv[1], "certified by the card's key:", bool(mine))
            PY
            }
            start() {
                timeout 900 porelo task start "$1" --project certifying --repository certifying --agent stub \
                    --detach --clearance deny < /dev/null 2>&1
                porelo task status "porelo-certifying_$1" --json | python3 -c \
                    'import json, sys; print(sys.argv[1], "certified:", json.load(sys.stdin)["certified"])' "$1"
            }
            stock() {
                porelo task certify --stock certifying --for nightly --count 1 --repository certifying \
                    --until "$(date -u -d '+1 day' +%Y-%m-%dT%H:%M:%SZ)" < /dev/null 2>&1 | tr '\n' ' '
                echo
            }
            start uncarded
            echo "stock without a card: $(stock)"

            porelo identity create --login person --name Person --key "$base/person.pub" < /dev/null
            porelo identity renew < /dev/null; echo "renewed: $?"
            start carded
            signer carded
            echo "stock with a card: $(stock)"
            { daemon_python; cat <<'PY'; } > "$base/start.py"
            import subprocess, sys, time
            shown = "Analysis · #728 · demo"
            key = "caller-" + str(time.time_ns())
            code, starting = None, []
            def rows(kind):
                return [each for each in daemon_ask("TaskControl/List", {}).get(kind) or [] if each["callerKey"] == key]
            for event, reply in daemon_stream("TaskControl/Start", {
                    "project": "certifying", "repository": "certifying", "agent": "stub", "clearance": "deny",
                    "keep": True, "certifiedAhead": "nightly", "callerKey": key, "display": shown,
                    "certificateMeantToEnd": True}):
                if event == "error":
                    print("error:", json.dumps(reply))
                starting += [each["display"] for each in rows("starts")]
                if event != "more":
                    code = reply.get("exitCode")
            print("started from the stock:", code)
            print("shown while it starts:", sorted(set(starting)))
            task = rows("tasks")[0]
            print("shown as a task:", task["display"], "meant to end:", task["certificateMeantToEnd"])
            print("its own name:", task["short"].startswith("ahead-"))
            listed = subprocess.run(["porelo", "task", "list"], capture_output=True, text=True).stdout
            print("listed by its own name:", task["short"] in listed and shown not in listed)
            subprocess.run(["porelo", "task", "certify", task["name"]], check=True, stdin=subprocess.DEVNULL)
            task = rows("tasks")[0]
            print("certified anew:", task["display"], "meant to end:", task["certificateMeantToEnd"])
            PY
            timeout 900 python3 "$base/start.py"
            signer ahead-
            podman exec --user agent porelo-certifying_carded sh -c 'cd /workspace && echo more >> README.md &&
                git add README.md && git -c user.email=agent@localhost -c user.name=agent commit -qm "acceptance: more" &&
                timeout 30 git push -q porelo HEAD:"$PORELO_TASK_REF"'; echo "pushed: $?"
            """
        Then its output contains "the task starts without a certificate"
        And its output contains "run 'porelo identity create'"
        And its output contains "uncarded certified: False"
        And its output contains "renewed: 0"
        And its output contains "carded certified: True"
        And its output contains "carded certified by the card's key: True"
        And its output contains "1 certified key left"
        And its output contains "started from the stock: 0"
        And its output contains "shown while it starts: ['Analysis · #728 · demo']"
        And its output contains "shown as a task: Analysis · #728 · demo meant to end: True"
        And its output contains "its own name: True"
        And its output contains "listed by its own name: True"
        And its output contains "certified anew: Analysis · #728 · demo meant to end: False"
        And its output contains "ahead- certified by the card's key: True"
        And its output contains "pushed: 0"

    # Standard runtime only: its tasks are in the built-in project, whose file names no runtime.
    @standard-runtime
    Scenario: a start in default through the daemon, as a window asks it, needs no certificate and asks for none
        When a script runs:
            """
            base=$(mktemp -d)
            repo="dflt$(basename "$base" | tr 'A-Z' 'a-z' | tr -dc 'a-z0-9')"
            git init -q --bare --initial-branch=main "$base/$repo.git"
            git init -q --initial-branch=main "$base/seed"
            git -C "$base/seed" -c user.name=T -c user.email=t@example.org commit -q --allow-empty -m 'first'
            git -C "$base/seed" push -q "$base/$repo.git" HEAD:main
            porelo project default add "$base/$repo.git" --name "$repo" > /dev/null
            echo "added exit $?"
            { daemon_python; cat <<'PY'; } > "$base/start.py"
            import sys
            asked = 0
            for event, reply in daemon_stream("TaskControl/Start", {
                    "task": sys.argv[1], "project": "default", "agent": "stub", "repository": sys.argv[1],
                    "clearance": "deny", "keep": True, "certify": True}):
                if event == "error":
                    print("error:", json.dumps(reply))
                if "certify" in reply:
                    asked += 1
                    print("asked for:", reply["certify"]["principal"])
                    print("certifiers:", len(reply["certify"]["certifiers"]))
                    break
                if reply.get("line"):
                    print("line:", reply["line"])
                if event != "more":
                    print("exit code:", reply.get("exitCode"))
            print("asked:", asked)
            PY
            timeout 600 python3 "$base/start.py" "$repo"
            porelo task list --json | python3 -c 'import json,sys; print(sum(1 for t in json.load(sys.stdin)["tasks"] if t["task"] == sys.argv[1] and t["project"] == "default"))' "$repo" | sed 's/^/a task in default: /'
            porelo task remove "porelo-default_$repo" --force > /dev/null 2>&1
            porelo project default remove "$repo" > /dev/null 2>&1
            rm -rf "${XDG_DATA_HOME:-$HOME/.local/share}/porelo/mirrors/default/$repo.git"
            rm -rf "$base"
            true
            """
        Then its output contains "added exit 0"
        And its output contains "asked: 0"
        And its output contains "exit code: 0"
        And its output contains "a task in default: 1"
