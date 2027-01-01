# Reads porelo's printed form: the refusal of a start without a key; everything else is read as --json fields and
# from the stub forge's own log.
@slow @pr-review @long
Feature: A person has an agent review the pull request of the branch they stand on

    A person stands in a checkout on a pull request's branch and types 'porelo review', which finds the pull request
    itself. Its comments wait; the person changes one and releases it, and what they leave undecided lapses with the
    next review. That one runs the same task again, reads what was answered since and answers it. A change of code
    comes back into the checkout and never into the pull request. An online review sends at once.

    # Standard runtime only: its tasks are in the built-in project, whose file names no runtime.
    @standard-runtime
    Scenario: a review is edited, released, answered and run again, its change lands in the checkout, an online one sends at once
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And the stub git forge serves pull requests to the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        And at the stub forge the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is the token of "porelo-reviewer"
        And the credentials hold the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "stub-forge-review" for the instance "stub-forge@{forge}/" of kind "token"
        And the credentials hold the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "stub-forge-git" for the instance "git@{forge}/" of kind "token"
        And a daemon of this scenario's own
        And the scenario's vault is open to its daemon
        And the stub forge has the pull request "{forge}/shop/app/pull/58", opened by "octocat"
        And the person stands in a checkout of the pull request's branch
        And in its next run the stub agent submits the comments "The first remark as the agent wrote it." and "The second remark as the agent wrote it."
        When the person reviews the pull request of the checkout's branch with ""
        Then it exits zero
        And the task "review-58" holds 2 outgoing items
        And the stub forge's write log for "{forge}/shop/app/pull/58" is empty

        # The file a held comment is on, both sides as the forge's repository has them.
        When a script runs about the task:
            """
            { daemon_python; cat <<'PYTHON'
            import base64, subprocess, sys
            forge = sys.argv[2]
            held = daemon_ask("Gate/HeldItems", {"task": sys.argv[1]})["items"]
            for item in held:
                asked = {"task": item["task"], "id": item["id"]}
                file = daemon_ask("Gate/HeldItemFile", asked)
                print("the item's commit:", file.get("commit") == item["commit"], "base kept:", bool(file.get("base")))
                for side, commit in ("old", file.get("base")), ("new", file["commit"]):
                    shown = subprocess.run(["git", "-C", forge, "show", commit + ":" + item["path"]], capture_output=True)
                    given = base64.b64decode(file.get(side, {}).get("content", ""))
                    print(side, "as git has it:", shown.returncode == 0 and given == shown.stdout != b"")
            PYTHON
            } > "$HOME/held-item-file.py"
            python3 "$HOME/held-item-file.py" {task} "$(ls -d "$HOME/pr-review-forge"/*-shop-app-pull-58)"; rm -f "$HOME/held-item-file.py"
            """
        Then its output contains "the item's commit: True base kept: True"
        And its output contains "old as git has it: True"
        And its output contains "new as git has it: True"
        And its output does not contain "as git has it: False"

        # One of the two is changed and released, by the digest of the changed text; the other is left as it is.
        When a script runs about the task:
            """
            item() { porelo gate held {task} --json | python3 -c 'import json,sys; print(*[e[sys.argv[1]] for e in json.load(sys.stdin) if "first remark" in e["text"]])' "$1"; }
            id=$(item id) before=$(item digest)
            porelo gate held review-58 | grep -c "$id" | sed 's/^/listed by the name the task list shows: /'
            printf 'The first remark in the words of the person.' | porelo gate edit {task} "$id" --digest="$before" > /dev/null; echo "edit exit $?"
            porelo gate decide {task} "$id" release --digest="$before" > /dev/null 2>&1; echo "release by the digest before the change: exit $?"
            porelo gate decide {task} "$id" release --digest="$(item digest)"; echo "release exit $?"
            """
        Then its output contains "listed by the name the task list shows: 1"
        And its output contains "edit exit 0"
        And its output contains "release by the digest before the change: exit 70"
        And its output contains "release exit 0"
        And the stub forge's write log for "{forge}/shop/app/pull/58" shows "comment"
        And every write in the stub forge's log for "{forge}/shop/app/pull/58" went out under "porelo-reviewer"
        When a script runs:
            """
            posts="${XDG_DATA_HOME:-$HOME/.local/share}/porelo/adapters/stub-forge/review-posts.jsonl"
            echo "in the words of the person: $(grep -c 'in the words of the person' "$posts")"
            echo "as the agent wrote it: $(grep -c 'as the agent wrote it' "$posts")"
            """
        Then its output contains "in the words of the person: 1"
        And its output contains "as the agent wrote it: 0"

        When the forge account "hubot" answers the task's thread on "{forge}/shop/app/pull/58": "Why refuse it there?"
        And the forge account "octocat" commented on lines of "{forge}/shop/app/pull/58" that changed since: "Does this line still matter?"
        And in its next run the stub agent replies to every open thread it is given
        And the person reviews the pull request of the checkout's branch with ""
        Then it exits zero
        And its output contains "1 held item of the earlier run lapses"
        And the task was given the whole conversation
        And the task was given "Does this line still matter?"
        And the task "review-58" holds 2 outgoing items
        # The mark is read from the item itself: the guide in the mailbox names it too.
        When a script runs about the task:
            """
            podman exec --user agent {task} sh -c 'cat /run/porelo/mail/inbox/new/* /run/porelo/mail/inbox/cur/* 2> /dev/null' | python3 -c '
            import json, sys

            def results(node):
                if isinstance(node, dict):
                    if "porelo/threadId" in (node.get("properties") or {}):
                        yield node
                    for each in node.values():
                        yield from results(each)
                elif isinstance(node, list):
                    for each in node:
                        yield from results(each)

            text, at, read = sys.stdin.read(), 0, json.JSONDecoder()
            while (at := text.find("{", at)) >= 0:
                try:
                    message, at = read.raw_decode(text, at)
                except ValueError:
                    at += 1
                    continue
                for each in results(message):
                    marks = each["properties"]
                    if "still matter" in each["message"]["text"]:
                        at_line = each["locations"][0]["physicalLocation"]
                        print("outdated:", marks.get("porelo/outdated"), "written against the base:", marks.get("porelo/originalRevisionId") == sys.argv[1], at_line["artifactLocation"]["uri"], at_line["region"]["startLine"])
                    elif "Why refuse" in each["message"]["text"]:
                        print("the other thread is outdated:", marks.get("porelo/outdated", False))' "$(git -C "$HOME"/pr-review-forge/*-pull-58 rev-parse main)"
            porelo task list --json | grep -c 'review-58-2' | sed 's/^/a second task: /'
            """
        Then its output contains "outdated: True written against the base: True README.md 1"
        And its output contains "the other thread is outdated: False"
        And its output contains "a second task: 0"
        When the owner account releases what the task "review-58" holds
        Then the stub forge's write log for "{forge}/shop/app/pull/58" shows "comment, reply, reply"
        And every reply in the stub forge's log for "{forge}/shop/app/pull/58" names a thread the forge opened

        # A change of code waits at the gate and is approved into the checkout; the pull request's branch stays.
        Given in its next run the stub agent says nothing about the pull request
        And a script runs:
            """
            git -C "$HOME"/pr-review-forge/*-pull-58 rev-parse review-head > "$HOME/pr-review-checkout/.git/before"
            """
        When the person reviews the pull request of the checkout's branch, adding to the prompt:
            """
            Work order:
            stub pushes

            """
        Then it exits zero
        And its output contains "stub: pushed its work"
        When a script runs:
            """
            cd "$HOME/pr-review-checkout"
            repository=$(porelo project default list --json | python3 -c 'import json,sys; print(*[e["name"] for e in json.load(sys.stdin) if e["upstream"] == sys.argv[1]])' "$PWD")
            reviewed=$(porelo gate review review-58 --project default --repository "$repository" | sed -n 's/^reviewed  //p')
            here=$(git rev-parse HEAD)
            porelo approve review-58 --yes --commit "$reviewed" 2>&1; echo "approve exit $?"
            [ -n "$reviewed" ] && [ "$(git rev-parse porelo/review-58)" = "$reviewed" ] && echo "the approved commit is in the checkout"
            git log --format='it says: %s' -1 porelo/review-58
            [ "$(git symbolic-ref --short HEAD) $(git rev-parse HEAD)" = "review-head $here" ] && echo "the checked-out branch is as it was"
            [ "$(git -C "$HOME"/pr-review-forge/*-pull-58 rev-parse review-head)" = "$(cat .git/before)" ] && echo "the pull request's branch did not move"
            git -C "$HOME"/pr-review-forge/*-pull-58 for-each-ref --format='%(refname)' refs/heads | grep -c porelo/ | sed 's/^/branches of the task at the forge: /'
            """
        Then its output contains "approve exit 0"
        And its output contains "the approved commit is in the checkout"
        And its output contains "it says: stub: work"
        And its output contains "the checked-out branch is as it was"
        And its output contains "the pull request's branch did not move"
        And its output contains "branches of the task at the forge: 0"

        # A task keeps its class, so the online review is another task.
        When the person reviews the pull request of the checkout's branch with "--online"
        Then the start exits 64
        When a script runs "porelo task remove porelo-default_review-58 --force"
        Then it exits zero
        When in its next run the stub agent submits "submitted-comment.sarif.json"
        And the person reviews the pull request of the checkout's branch with "--online"
        Then it exits zero
        And its output contains "it changes no code"
        And its output contains "Porelo's settings: online"
        And the stub forge's write log for "{forge}/shop/app/pull/58" shows "comment, reply, reply, comment"
        And the task holds 0 outgoing items

        # An agent of this script's own that holds no key: nobody could certify the task.
        When a script runs:
            """
            cd "$HOME/pr-review-checkout"
            ssh-agent sh -c 'timeout 300 porelo task start reviewnokey --online --agent stub --attach shell --detach --clearance deny --no-input' 2>&1; echo "online start without a key exit $?"
            podman container exists porelo-default_reviewnokey && echo "a container exists" || echo "no container was made"
            """
        Then its output contains "online start without a key exit 65"
        And its output contains "ssh-add"
        And its output contains "no container was made"

        # A record that only reads: what the task may write there could never be sent.
        When a script runs:
            """
            cd "$HOME/pr-review-checkout"
            forge=$(git remote get-url origin | sed 's|/shop/app.*||')
            repository=$(porelo project default list --json | python3 -c 'import json,sys; print(*[e["name"] for e in json.load(sys.stdin) if e["upstream"] == sys.argv[1]])' "$PWD")
            printf 'reads-alone' | porelo credentials declare --id stub-forge-review --instance "stub-forge@$forge/" \
                --holder PERSON --kind token --service review:read > /dev/null; echo "declare exit $?"
            start() {
                timeout 300 porelo task start reviewreads --place "$forge/shop/app/pull/58" --agent stub --attach shell --detach \
                    --clearance deny --no-input "$@" 2>&1
            }
            start --right openThreads; echo "a start that may comment exit $?"
            # A key of this script's own, so only the record is missing.
            ssh-keygen -q -t ed25519 -N '' -f .git/throwaway
            eval "$(ssh-agent -s)" > /dev/null; ssh-add -q .git/throwaway
            start --right reply --online; echo "an online one that may answer exit $?"
            ssh-agent -k > /dev/null; rm -f .git/throwaway .git/throwaway.pub
            { daemon_python; cat <<'PY'; } > .git/window.py
            import sys
            start = {"project": "default", "repository": sys.argv[1], "place": {"pullRequest": sys.argv[2]}, "task": "reviewreads",
                     "agent": "stub"}
            can = daemon_ask("TaskControl/CanStart", {**start, "rights": ["reply"]})
            print("the window's check:", can.get("outcome"), (can.get("missingForgeCredential") or {}).get("need"))
            for event, reply in daemon_stream("TaskControl/Start", {**start, "rights": ["reply"], "clearance": "deny"}):
                if "exitCode" in str(reply):
                    print("the window's start:", reply.get("reason"), reply.get("exitCode"))
            can = daemon_ask("TaskControl/CanStart", {**start, "rights": ["report"]})
            print("a task that only reads is not held up by it:", can.get("outcome") != "FORGE_CREDENTIAL_MISSING")
            PY
            python3 .git/window.py "$repository" "$forge/shop/app/pull/58"
            podman container exists porelo-default_reviewreads && echo "a container exists" || echo "nothing was started"
            """
        Then its output contains "declare exit 0"
        And its output contains "a start that may comment exit 69"
        And its output contains "an online one that may answer exit 69"
        And its output contains "the window's check: FORGE_CREDENTIAL_MISSING REVIEW"
        And its output contains "the window's start: credential_refused 69"
        And its output contains "a task that only reads is not held up by it: True"
        And its output contains "nothing was started"

    # Standard runtime only: its tasks are in the built-in project, whose file names no runtime.
    @standard-runtime
    Scenario: a released comment the forge does not take is said so, stays held and goes out once released again
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And the stub git forge serves pull requests to the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        And at the stub forge the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is the token of "porelo-reviewer"
        And the credentials hold the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "stub-forge-review" for the instance "stub-forge@{forge}/" of kind "token"
        And the credentials hold the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "stub-forge-git" for the instance "git@{forge}/" of kind "token"
        And a daemon of this scenario's own
        And the scenario's vault is open to its daemon
        And the stub forge has the pull request "{forge}/shop/app/pull/59", opened by "octocat"
        And the person stands in a checkout of the pull request's branch
        And in its next run the stub agent submits the comments "The first remark as the agent wrote it." and "The second remark as the agent wrote it."
        When the person reviews the pull request of the checkout's branch with ""
        Then it exits zero
        And the task "review-59" holds 2 outgoing items

        # The stub forge answers nothing at all, then every reading but no comment, then all again.
        When a script runs about the task:
            """
            posts="${XDG_DATA_HOME:-$HOME/.local/share}/porelo/adapters/stub-forge/review-posts.jsonl"
            touch "$posts"
            item() { porelo gate held {task} --json | python3 -c 'import json,sys; print(*[json.dumps(e.get(sys.argv[1]), sort_keys=True).strip(chr(34)) for e in json.load(sys.stdin) if "first remark" in e["text"]])' "$1"; }
            id=$(item id)
            answers="$(dirname "$posts")/answers.json"
            mv "$answers" "$answers.away"
            porelo gate decide {task} "$id" release --digest="$(item digest)"; echo "release while the forge is away: exit $?"
            echo "listed while it is away: $(item undelivered)"
            mv "$answers.away" "$answers"
            chmod 400 "$posts"
            porelo gate decide {task} "$id" release --digest="$(item digest)"; echo "release while the forge refuses: exit $?"
            echo "listed as: $(item undelivered)"
            chmod 600 "$posts"
            porelo gate decide {task} "$id" release --digest="$(item digest)"; echo "release again: exit $?"
            echo "listed after it: [$(item id)]"
            """
        Then its output contains "it did not go out: the forge could not be reached (Unreachable)"
        And its output contains "release while the forge is away: exit 70"
        And its output contains "listed while it is away: {\"outcome\": \"refused\", \"reason\": \"Unreachable\"}"
        And its output contains "release while the forge refuses: exit 70"
        And its output contains "listed as: {\"outcome\": \"refused\""
        And its output contains "release again: exit 0"
        And its output contains "listed after it: []"
        When a script runs:
            """
            posts="${XDG_DATA_HOME:-$HOME/.local/share}/porelo/adapters/stub-forge/review-posts.jsonl"
            echo "written at the forge: $(grep -c 'The first remark as the agent wrote it' "$posts")"
            """
        Then its output contains "written at the forge: 1"

    # Standard runtime only: its tasks are in the built-in project, whose file names no runtime.
    @standard-runtime
    Scenario: of two pull requests open from the branch the person chooses one, and none is guessed
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And the stub git forge serves pull requests to the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        And at the stub forge the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is the token of "porelo-reviewer"
        And the credentials hold the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "stub-forge-review" for the instance "stub-forge@{forge}/" of kind "token"
        And the credentials hold the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "stub-forge-git" for the instance "git@{forge}/" of kind "token"
        And a daemon of this scenario's own
        And the scenario's vault is open to its daemon
        And the stub forge has the pull request "{forge}/shop/app/pull/61", opened by "octocat"
        And the stub forge has the pull request "{forge}/shop/app/pull/60", opened by "octocat"
        And the person stands in a checkout of the pull request's branch
        # Nobody is at a terminal: both are named and nothing starts.
        When the person reviews the pull request of the checkout's branch with ""
        Then it exits non-zero
        And its output contains "several pull requests are open from"
        And its output contains "#61 into main  Acceptance change 61  "
        And its output contains "#60 into main  Acceptance change 60  "
        And its output contains "name the one to review; run 'porelo review <address>'"
        # An answer that names none starts nothing either.
        When the person reviews at a terminal and answers "3"
        Then it exits non-zero
        And its output contains "1  #61 into main  Acceptance change 61  "
        And its output contains "name the one to review"
        # The second of the list is reviewed, not the first.
        When the person reviews at a terminal and answers "2"
        Then it exits zero
        And its output contains "review-60"
        And its output does not contain "review-61"

    # Standard runtime only: its tasks are in the built-in project, whose file names no runtime.
    @standard-runtime
    Scenario: a window lists the branch's pull requests page by page, starts the review of one and is told while it works
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And the stub git forge serves pull requests to the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        And at the stub forge the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is the token of "porelo-reviewer"
        And the credentials hold the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "stub-forge-review" for the instance "stub-forge@{forge}/" of kind "token"
        And the credentials hold the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "stub-forge-git" for the instance "git@{forge}/" of kind "token"
        And a daemon of this scenario's own
        And the scenario's vault is open to its daemon
        And the stub forge has the pull request "{forge}/shop/app/pull/61", opened by "octocat"
        And the stub forge has the pull request "{forge}/shop/app/pull/60", opened by "octocat"
        And the stub forge lists 1 pull request a page
        And the person stands in a checkout of the pull request's branch
        When a script runs:
            """
            cd "$HOME/pr-review-checkout"
            { daemon_python; cat <<'PY'; } > .git/window.py
            import subprocess, sys, threading, time
            checkout, branch, second = sys.argv[1:]
            review = {"checkout": checkout, "url": second, "agent": "stub",
                      "text": "Work order:" + chr(10) + "stub sleeps 30"}

            def asked(call, parameters):
                answer = daemon_ask("TaskControl/" + call, parameters)
                if "error" in answer:
                    sys.exit(call + ": " + json.dumps(answer))
                return answer

            def pages():
                asks = {"checkout": checkout, "branch": branch}
                while True:
                    page = asked("CheckoutPullRequests", asks)
                    yield page["pullRequests"]
                    if page.get("cursor") is None:
                        return
                    asks["cursor"] = page["cursor"]

            def row(url):
                return next(each for page in pages() for each in page if each["url"] == url)

            def until(seconds, holds):
                end = time.monotonic() + seconds
                while not (held := holds()) and time.monotonic() < end:
                    time.sleep(1)
                return held

            for number, page in enumerate(pages(), 1):
                for each in page:
                    print("page %d:" % number, each["number"], each["title"], "into", each.get("target"),
                          "task:", each.get("task"), "working:", each["working"])

            events = []

            def start():
                try:
                    for event in daemon_stream("TaskControl/StartReview", review):
                        events.append(event)
                except Exception as failure:
                    events.append(("broken", {"said": str(failure)}))

            started = threading.Thread(target=start)
            started.start()

            # The agent works once its sleep is a process of the container.
            def at_work():
                top = subprocess.run(["podman", "top", "porelo-default_review-60", "args"], capture_output=True, text=True)
                return "sleep 30" in top.stdout

            print("the agent is at work:", until(300, lambda: at_work() or not started.is_alive()) and at_work())
            now = row(second)
            print("while it works:", now.get("task"), "working:", now["working"])
            again = daemon_ask("TaskControl/StartReview", review)
            print("started again meanwhile:", again.get("error"))
            print("still at work after both answers:", at_work())

            started.join(300)
            if not events:
                sys.exit("the start gave no answer")
            last, reply = events[-1]
            print("every answer names the task:", all(each.get("task") == "review-60" for _, each in events),
                  "more than the last one:", len(events) > 1)
            print("the last answer:", last, "exit", reply.get("start", {}).get("exitCode"),
                  "container", reply.get("start", {}).get("container"))
            if last != "last" or reply["start"].get("exitCode") != 0:
                print(json.dumps(reply), json.dumps(again))
            print("at rest within a minute:", until(60, lambda: not row(second)["working"]))
            now = row(second)
            print("after it:", now.get("task"), "working:", now["working"])
            print("the other one's task:", *[each.get("task") for page in pages() for each in page if each["url"] != second])
            PY
            forge=$(git remote get-url origin | sed 's|/shop/app.*||')
            python3 .git/window.py "$PWD" "$(git symbolic-ref --short HEAD)" "$forge/shop/app/pull/60" 2>&1
            # No step knows this task, so it goes here, however the script above ended.
            if podman container exists porelo-default_review-60; then
                porelo task remove porelo-default_review-60 --force > /dev/null 2>&1; echo "remove exit $?"
            fi
            """
        Then its output contains "page 1: 61 Acceptance change 61 into main task: None working: False"
        And its output contains "page 2: 60 Acceptance change 60 into main task: None working: False"
        And its output contains "the agent is at work: True"
        And its output contains "while it works: review-60 working: True"
        And its output contains "started again meanwhile: ReviewWorking"
        And its output contains "still at work after both answers: True"
        And its output contains "every answer names the task: True more than the last one: True"
        And its output contains "the last answer: last exit 0 container porelo-default_review-60"
        And its output contains "at rest within a minute: True"
        And its output contains "after it: review-60 working: False"
        And its output contains "the other one's task: None"
        And its output contains "remove exit 0"
