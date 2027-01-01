# Reads porelo's printed form: the reviewed commit and the refusals; everything else is asked of git and the daemon.
@slow
Feature: A bug is fixed in a checkout, guarded and online

    A person stands on a feature branch of a checkout whose origin is a bare repository on this machine. Guarded work
    comes back into that checkout as porelo/<task>, from the console and from the window alike, and the origin never
    hears of it, and the next task builds on it from that branch. Online work goes to the feature branch at the origin
    as it is pushed, and never over a commit that is already there.

    # Standard runtime only: its tasks are in the built-in project, whose file names no runtime.
    @standard-runtime
    Scenario: guarded work is rejected, done again and brought back, online work lands on the branch and replaces nothing
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a daemon of this scenario's own
        And the scenario's vault is open to its daemon
        When a script runs:
            """
            base=$(mktemp -d)
            repo="fix$(basename "$base" | tr 'A-Z' 'a-z' | tr -dc 'a-z0-9')"
            here="$base/$repo" origin="$base/$repo.git" branch=fix/greeting
            # No agent of the machine's own is ever given the key or ended.
            unset SSH_AUTH_SOCK SSH_AGENT_PID
            manager=$(systemctl --user show-environment | sed -n 's/^SSH_AUTH_SOCK=//p')
            # Taken back whatever happens below.
            put_back() {
                if [ -n "$manager" ]; then
                    systemctl --user set-environment "SSH_AUTH_SOCK=$manager"
                else
                    systemctl --user unset-environment SSH_AUTH_SOCK
                fi
                for each in bugfix bugwindow bugnext bugnextwin bugwinline bugonline bugnokey; do
                    porelo task remove "porelo-default_$each" --force > /dev/null 2>&1
                done
                porelo project default list --json | python3 -c 'import json,sys; [print(e["name"]) for e in json.load(sys.stdin) if e["name"].startswith(sys.argv[1])]' "$(basename "$here")" \
                    | while read -r each; do porelo project default remove "$each" > /dev/null 2>&1; done
                ssh-agent -k > /dev/null 2>&1
                rm -rf "$base"
            }
            # Never over a task that was here before.
            for each in bugfix bugwindow bugnext bugnextwin bugwinline bugonline bugnokey; do
                podman container exists "porelo-default_$each" && { echo "porelo-default_$each is there already"; rm -rf "$base"; exit 1; }
            done
            trap put_back EXIT

            git init -q --bare --initial-branch=main "$origin"
            # Its record of every branch it was ever given, which counts the pushes.
            git --git-dir "$origin" config core.logAllRefUpdates always
            git clone -q "$origin" "$here" 2> /dev/null
            cd "$here"
            git config user.name Person && git config user.email person@example.org
            git switch -q -c main && echo "Helo" > greeting.txt && git add greeting.txt && git commit -qm "first"
            # Cloned while it was empty, it knows its origin's default branch only now, as any later clone does.
            git push -q origin main && git remote set-head origin main
            git switch -q -c "$branch" && git push -q origin "$branch"
            started=$(git rev-parse HEAD)
            pushes() { cat "$origin"/logs/refs/heads/main "$origin/logs/refs/heads/$branch" "$origin"/logs/refs/heads/porelo/* 2> /dev/null | wc -l; }
            before=$(pushes)

            # work <task> <text> <subject> [--amend]: the agent's change, committed and pushed the way it is told to.
            work() {
                podman exec --user agent "porelo-default_$1" sh -c 'cd /workspace && echo "$1" > greeting.txt && git add greeting.txt && git -c user.name=agent -c user.email=agent@localhost commit -q ${3:+"$3"} -m "$2" && timeout 60 git push ${3:+--force} -q' \
                    work "$2" "$3" "${4:-}" > "$base/push" 2>&1
            }
            head_of() { podman exec --user agent "porelo-default_$1" git -C /workspace rev-parse HEAD; }
            waiting() { porelo gate review "$1" --project default --repository "$repo" 2> /dev/null | sed -n 's/^reviewed  //p'; }
            told() { podman exec --user agent "porelo-default_$1" sh -c 'cat /run/porelo/mail/inbox/new/* /run/porelo/mail/inbox/cur/* 2> /dev/null' | grep -c "$2"; }
            untouched() {
                [ "$(git symbolic-ref --short HEAD) $(git rev-parse HEAD) $(cat greeting.txt) $(git status --porcelain)" = "$branch $started Helo " ] && echo yes || echo no
            }

            timeout 300 porelo task start bugfix --agent stub --attach shell --detach --clearance deny --no-input > "$base/start" 2>&1; echo "guarded start exit $?"
            work bugfix "Hallo" "Fix the greeting"; echo "guarded push exit $?"
            first=$(waiting bugfix)
            [ -n "$first" ] && [ "$first" = "$(head_of bugfix)" ] && echo "the first push waits"
            printf 'It is an English greeting.' | porelo gate reject bugfix --project default --repository "$repo" --commit "$first" --reason > /dev/null; echo "reject exit $?"
            [ -z "$(waiting bugfix)" ] && echo "nothing waits after the rejection"
            sleep 2; told bugfix "It is an English greeting." | sed 's/^[1-9][0-9]*$/yes/; s/^/the agent was told why: /'
            work bugfix "Hello" "Fix the greeting in English"; echo "second push exit $?"
            second=$(waiting bugfix)
            [ -n "$second" ] && [ "$second" != "$first" ] && [ "$second" = "$(head_of bugfix)" ] && echo "the second push waits"
            porelo approve bugfix --yes --commit "$second" > "$base/approve" 2>&1; echo "approve exit $?"
            [ "$(git rev-parse porelo/bugfix)" = "$second" ] && echo "the approved commit is in the checkout"
            untouched | sed 's/^/the checked-out branch is as it was: /'
            echo "pushes at the origin after the console: $(( $(pushes) - before ))"

            { daemon_python; cat <<'PY'; } > "$base/window.py"
            import subprocess, sys
            checkout, repo = sys.argv[1:]
            place = {"project": "default", "repository": repo}

            def asked(call, parameters):
                answer = daemon_ask(call, parameters)
                if "error" in answer:
                    sys.exit(call + ": " + json.dumps(answer))
                return answer

            def work(text, subject):
                subprocess.run(["podman", "exec", "--user", "agent", "porelo-default_bugwindow", "sh", "-c",
                                'cd /workspace && echo "$1" > greeting.txt && git add greeting.txt && git -c user.name=agent'
                                ' -c user.email=agent@localhost commit -q -m "$2" && timeout 60 git push -q',
                                "work", text, subject], check=True)

            def waiting():
                return [each for each in asked("Gate/Pending", place)["pending"] if each["name"] == "bugwindow"]

            added = asked("Projects/AddToDefault", {"checkout": checkout})["repository"]
            print("the window has the console's entry:", added["name"] == repo)
            can = asked("TaskControl/CanStart", {**place, "agent": "stub", "task": "bugwindow"})
            print("can start:", can["outcome"], can["target"]["kind"], can["target"]["address"] == checkout, can["target"]["branch"])
            for event, reply in daemon_stream("TaskControl/Start", {**place, "task": "bugwindow", "agent": "stub",
                                                                    "clearance": "deny", "keep": True}):
                if event == "error":
                    sys.exit("Start: " + json.dumps(reply))
                if event != "more":
                    print("window start exit:", reply.get("exitCode"))
            work("Hi", "Shorten the greeting")
            pushed = waiting()
            print("the window shows it waiting:", len(pushed), pushed[0]["target"]["kind"], pushed[0]["target"]["branch"])
            first = asked("Gate/Review", {**place, "name": "bugwindow"})["commit"]
            rejected = asked("Gate/Reject", {**place, "name": "bugwindow", "reviewed": first, "reason": "Too short."})
            print("rejected, and the agent told:", rejected["rejected"] == "bugwindow", rejected["told"], len(waiting()))
            work("Hello there", "Lengthen the greeting")
            second = asked("Gate/Review", {**place, "name": "bugwindow"})["commit"]
            approved = asked("Gate/Approve", {**place, "name": "bugwindow", "commit": second})
            here = subprocess.run(["git", "-C", checkout, "rev-parse", "porelo/bugwindow"], capture_output=True, text=True)
            print("approved into the checkout:", approved["branch"], here.stdout.strip() == second != first)
            PY
            timeout 900 python3 -I "$base/window.py" "$here" "$repo"; echo "window exit $?"
            untouched | sed 's/^/still as it was: /'
            echo "pushes at the origin after the window: $(( $(pushes) - before ))"

            # The next tasks start on the branch the console's work came back as.
            git switch -q porelo/bugfix
            timeout 300 porelo task start bugnext --agent stub --attach shell --detach --clearance deny --no-input > "$base/next" 2>&1; echo "start on the task's branch exit $?"
            [ "$(head_of bugnext)" = "$second" ] && echo "it starts at the approved commit"
            work bugnext "Hello, all" "Greet all"; echo "push on top exit $?"
            next=$(waiting bugnext)
            porelo gate review bugnext --project default --repository "$repo" 2> /dev/null | grep -c "Fix the greeting in English" | sed 's/^/the earlier work in its review: /'
            porelo approve bugnext --yes --commit "$next" > "$base/approve" 2>&1; echo "approve on top exit $?"
            [ -n "$next" ] && [ "$(git rev-parse porelo/bugnext)" = "$next" ] && [ "$(git rev-parse porelo/bugnext~1)" = "$second" ] && echo "it came back on a branch of its own"

            { daemon_python; cat <<'PY'; } > "$base/nextwindow.py"
            import subprocess, sys
            checkout, repo = sys.argv[1:]
            place = {"project": "default", "repository": repo}

            def asked(call, parameters):
                answer = daemon_ask(call, parameters)
                if "error" in answer:
                    sys.exit(call + ": " + json.dumps(answer))
                return answer

            def output(*command):
                return subprocess.run(command, capture_output=True, text=True, check=True).stdout.strip()

            def inside(script):
                return output("podman", "exec", "--user", "agent", "porelo-default_bugnextwin", "sh", "-c", "cd /workspace && " + script)

            stands = output("git", "-C", checkout, "rev-parse", "HEAD")
            can = asked("TaskControl/CanStart", {**place, "agent": "stub", "task": "bugnextwin"})
            print("can start on the task's branch:", can["outcome"], can["target"]["branch"])
            for event, reply in daemon_stream("TaskControl/Start", {**place, "task": "bugnextwin", "agent": "stub",
                                                                    "clearance": "deny", "keep": True}):
                if event == "error":
                    sys.exit("Start: " + json.dumps(reply))
                if event != "more":
                    print("window start on the task's branch:", reply.get("exitCode"), reply.get("baseBranch"),
                          reply.get("baseSource"), reply.get("baseCommit") == stands)
            print("its workspace stands there:", inside("git rev-parse HEAD") == stands)
            inside("echo 'Hello, you' > greeting.txt && git add greeting.txt && git -c user.name=agent"
                   " -c user.email=agent@localhost commit -q -m 'Greet you' && timeout 60 git push -q")
            commit = asked("Gate/Review", {**place, "name": "bugnextwin"})["commit"]
            approved = asked("Gate/Approve", {**place, "name": "bugnextwin", "commit": commit})
            print("approved on top:", approved["branch"], output("git", "-C", checkout, "rev-parse", "porelo/bugnextwin") == commit,
                  output("git", "-C", checkout, "rev-parse", "porelo/bugnextwin~1") == stands)
            PY
            timeout 900 python3 -I "$base/nextwindow.py" "$here" "$repo"; echo "next window exit $?"
            [ "$(git symbolic-ref --short HEAD) $(git rev-parse HEAD)" = "porelo/bugfix $second" ] && echo "the earlier branch is where it was"
            echo "pushes at the origin after the next tasks: $(( $(pushes) - before ))"
            git switch -q "$branch"

            at_origin() { git --git-dir "$origin" rev-parse "refs/heads/$branch"; }
            ssh-keygen -q -t ed25519 -N '' -C "acceptance person" -f "$base/key"
            eval "$(ssh-agent -s)" > /dev/null && ssh-add -q "$base/key"
            # The daemon finds the person's agent the way its refusal says.
            systemctl --user import-environment SSH_AUTH_SOCK

            { daemon_python; cat <<'PY'; } > "$base/online.py"
            import sys
            repo, origin, branch = sys.argv[1:]
            # As the window asks: the check names no starting branch, the start names the checkout's.
            start = {"project": "default", "repository": repo, "task": "bugwinline", "agent": "stub", "online": True}
            can = daemon_ask("TaskControl/CanStart", start)
            print("can start online:", can.get("outcome"), can["target"]["kind"], can["target"]["address"] == origin, can["target"]["branch"])
            for event, reply in daemon_stream("TaskControl/Start", {**start, "from": branch, "clearance": "deny", "keep": True}):
                if event == "error":
                    sys.exit("Start: " + json.dumps(reply))
                if event != "more":
                    print("window online start exit:", reply.get("exitCode"))
            PY
            timeout 600 python3 -I "$base/online.py" "$repo" "$origin" "$branch"; echo "window online exit $?"
            before=$(pushes)
            work bugwinline "Hey" "Greet from the window"; echo "window online push exit $?"
            [ "$(at_origin)" = "$(head_of bugwinline)" ] && echo "the window's work is on the feature branch"
            git --git-dir "$origin" for-each-ref --format='%(refname)' refs/heads/porelo | wc -l | sed 's/^/branches of its own at the origin: /'
            echo "pushes at the origin of the window's online task: $(( $(pushes) - before ))"
            porelo task remove porelo-default_bugwinline --force > /dev/null 2>&1; echo "window online task removed: exit $?"
            before=$(pushes)

            timeout 300 porelo task start bugonline --online --agent stub --attach shell --detach --clearance deny --no-input > "$base/online" 2>&1; echo "online start exit $?"
            work bugonline "Hello" "Fix the greeting"; echo "online push exit $?"
            work bugonline "Hello!" "Add a mark"; echo "second online push exit $?"
            [ "$(at_origin)" = "$(head_of bugonline)" ] && echo "both are on the feature branch"
            echo "pushes at the origin of the online task: $(( $(pushes) - before ))"
            own=$(at_origin)
            work bugonline "Hello?" "Add another mark" --amend; echo "replacing its own commit: exit $?"
            grep -c 'nothing was replaced' "$base/push" | sed 's/^[1-9][0-9]*$/yes/; s/^/refused over what stands there: /'
            [ "$(at_origin)" = "$own" ] && echo "its earlier commit stands"
            podman exec --user agent porelo-default_bugonline git -C /workspace reset -q --hard "$own"
            git clone -q --branch "$branch" "$origin" "$base/colleague"
            git -C "$base/colleague" -c user.name=Colleague -c user.email=colleague@example.org commit -q --allow-empty -m "a colleague's"
            git -C "$base/colleague" push -q origin "$branch"
            colleagues=$(at_origin)
            work bugonline "Hello all" "Greet everybody"; echo "push over a colleague's commit: exit $?"
            grep -c 'moved at the upstream' "$base/push" | sed 's/^[1-9][0-9]*$/yes/; s/^/the refusal says that the branch moved: /'
            [ "$(at_origin)" = "$colleagues" ] && echo "the colleague's commit stands"

            ssh-add -q -D 2> /dev/null
            timeout 300 porelo task start bugnokey --online --agent stub --attach shell --detach --clearance deny --no-input > "$base/nokey" 2>&1; echo "online start without a key exit $?"
            grep -c 'ssh-add' "$base/nokey" | sed 's/^[1-9][0-9]*$/yes/; s/^/names the line that adds one: /'
            podman container exists porelo-default_bugnokey && echo "a container exists" || echo "no container was made"
            # What a red run needs to be read.
            sed 's/^/start: /' "$base/start" "$base/online" "$base/nokey"; sed 's/^/last push: /' "$base/push"
            """
        Then its output contains "guarded start exit 0"
        And its output contains "guarded push exit 0"
        And its output contains "the first push waits"
        And its output contains "reject exit 0"
        And its output contains "nothing waits after the rejection"
        And its output contains "the agent was told why: yes"
        And its output contains "second push exit 0"
        And its output contains "the second push waits"
        And its output contains "approve exit 0"
        And its output contains "the approved commit is in the checkout"
        And its output contains "the checked-out branch is as it was: yes"
        And its output contains "pushes at the origin after the console: 0"
        And its output contains "the window has the console's entry: True"
        And its output contains "can start: READY CHECKOUT True porelo/bugwindow"
        And its output contains "window start exit: 0"
        And its output contains "the window shows it waiting: 1 CHECKOUT porelo/bugwindow"
        And its output contains "rejected, and the agent told: True True 0"
        And its output contains "approved into the checkout: porelo/bugwindow True"
        And its output contains "window exit 0"
        And its output contains "still as it was: yes"
        And its output contains "pushes at the origin after the window: 0"
        And its output contains "start on the task's branch exit 0"
        And its output contains "it starts at the approved commit"
        And its output contains "push on top exit 0"
        And its output contains "the earlier work in its review: 0"
        And its output contains "approve on top exit 0"
        And its output contains "it came back on a branch of its own"
        And its output contains "can start on the task's branch: READY porelo/bugnextwin"
        And its output contains "window start on the task's branch: 0 porelo/bugfix CHECKOUT True"
        And its output contains "its workspace stands there: True"
        And its output contains "approved on top: porelo/bugnextwin True True"
        And its output contains "next window exit 0"
        And its output contains "the earlier branch is where it was"
        And its output contains "pushes at the origin after the next tasks: 0"
        And its output contains "can start online: READY FORGE True fix/greeting"
        And its output contains "window online start exit: 0"
        And its output contains "window online push exit 0"
        And its output contains "the window's work is on the feature branch"
        And its output contains "branches of its own at the origin: 0"
        And its output contains "pushes at the origin of the window's online task: 1"
        And its output contains "window online task removed: exit 0"
        And its output contains "online start exit 0"
        And its output contains "online push exit 0"
        And its output contains "second online push exit 0"
        And its output contains "both are on the feature branch"
        # The count sees a push where there is one.
        And its output contains "pushes at the origin of the online task: 2"
        And its output contains "replacing its own commit: exit 1"
        And its output contains "refused over what stands there: yes"
        And its output contains "its earlier commit stands"
        And its output contains "push over a colleague's commit: exit 1"
        And its output contains "the refusal says that the branch moved: yes"
        And its output contains "the colleague's commit stands"
        And its output contains "online start without a key exit 65"
        And its output contains "names the line that adds one: yes"
        And its output contains "no container was made"
