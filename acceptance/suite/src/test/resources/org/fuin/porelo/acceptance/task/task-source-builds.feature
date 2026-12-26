# Reads porelo's printed form: the status page's source lines; what each source got is the listing's own fields.
@slow @long
Feature: The builds of each repository an online task pushed to

    The checkout of an online project holds three repositories as squashed subtrees. The task's push is passed on to
    each one it changed. Two are served by the stub git forge, and a build source is kept for each there; the third is
    a path on the machine, which no forge builds. The credential that reads the builds is for the part of the forge the
    two lie in, and for nothing else there. The checkout's own repository has no build reader either. The stub
    build reader answers from a file the scenario writes.

    @pr-review
    Scenario: two sources' builds reach the task side by side, and the source nothing builds is named
        Given the suite runs as an unprivileged user
        And the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And the stub git forge serves pull requests to the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        And at the stub forge the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is the token of "porelo-author"
        And the credentials hold the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "stub-forge-review" for the instance "stub-forge@{forge}/shop/" of kind "token"
        And the credentials hold the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "stub-forge-git" for the instance "git@{forge}/" of kind "token"
        And a daemon of this scenario's own
        And the scenario's vault is open to its daemon
        And an online project called "source-builds" pushing to a repository of its own, whose project file also says:
            """
            """
        # The sources lie in the project's .git, which is never committed and goes with the project.
        When a script runs:
            """
            cat > ~/source-builds/.git/helpers.sh <<'SH'
            app=~/source-builds
            held="$app/.git/sources"
            forge=~/porelo-stub-git-forge
            # source_repository <name> <file>: a bare repository whose main holds the file
            source_repository() {
                git init -q --bare --initial-branch=main "$held/$1.git"
                git init -q --initial-branch=main "$held/$1-work"
                git -C "$held/$1-work" config user.name "Source Person"
                git -C "$held/$1-work" config user.email source-person@example.org
                echo "a line of $2" > "$held/$1-work/$2"
                git -C "$held/$1-work" add -- "$2"
                git -C "$held/$1-work" commit -q -m "source-subject-$1"
                git -C "$held/$1-work" push -q "$held/$1.git" HEAD:main
            }
            # answers <json>: what the stub forge says from now on, beside what it says already
            answers() {
                python3 -I - "$1" <<'EOF'
            import json, os, pathlib, sys
            data = os.environ.get("XDG_DATA_HOME") or os.path.expanduser("~/.local/share")
            file = pathlib.Path(data, "porelo/adapters/stub-forge/answers.json")
            said = json.loads(file.read_text())
            # Left by a scenario in which the forge refused.
            said.pop("refuse", None)
            said.update(json.loads(sys.argv[1]))
            # Moved into place, never written there: a task's watcher may read it at any moment.
            fresh = file.with_name("answers.json.new")
            fresh.write_text(json.dumps(said))
            fresh.replace(file)
            EOF
            }
            # sources <method> <directory> [address] [build source]: one call to the daemon about the project's repository
            sources() {
                python3 -I -c '
            import json, sys
            directory, address, build = (sys.argv[1:] + ["", ""])[:3]
            asked = {"project": "source-builds", "repository": "source-builds", "directory": directory}
            if address:
                asked.update(address=address, branch="main")
            if build:
                asked["build"] = json.loads(build)
            print(json.dumps(asked))
            ' "${@:2}" | ask_daemon 120 "Projects/$1" @- \
                    | python3 -I -c 'import json, sys; print(sys.argv[1] + " " + sys.argv[2] + ":", json.load(sys.stdin).get("error") or "done")' "$1" "$2"
            }
            # seen <container>: what the listing says of the task and of each of its sources
            seen() {
                porelo task list --json | python3 -I -c '
            import json, sys
            for task in json.load(sys.stdin)["tasks"]:
                if task["name"] != sys.argv[1]:
                    continue
                print("built:", task.get("built"))
                for s in task["sources"]:
                    push = s.get("push") or {}
                    newest = (s["builds"] or [{}])[0]
                    print("source", s["directory"], "push:", push.get("state"), "reader:", s["buildReader"] or "none",
                          "newest:", newest.get("verdict"))
            ' "$1"
            }
            # released <source>: the commit its repository has on the task's branch; the only branch beside main
            # built <verdict of one> <verdict of two>: what the forge says of the commit each branch holds now
            built() {
                python3 -I - "$(cat "$forge/origin")" "$(branch_of one)" "$(released one)" "$1" "$(released two)" "$2" <<'EOF' > "$held/said.json"
            import json, sys
            origin, branch, one, first, two, second = sys.argv[1:]
            def build(name, verdict):
                job = {"name": "Build / unit tests", "result": verdict, "log": "MARKER-" + name + " expected 1 but was 2\n"}
                return {"verdict": verdict, "jobs": [job]}
            print(json.dumps({
                "heads": {origin + "/shop/one": {branch: one}, origin + "/shop/two": {branch: two}},
                "builds": {one: build("one", first), two: build("two", second)}}))
            EOF
                answers "$(cat "$held/said.json")"
            }
            released() { git --git-dir="$held/$1.git" for-each-ref --format='%(objectname)' refs/heads/ | grep -v "$(git --git-dir="$held/$1.git" rev-parse main)"; }
            branch_of() { git --git-dir="$held/$1.git" for-each-ref --format='%(refname:lstrip=2)' refs/heads/ | grep -vx main; }
            SH
            declare -f ask_daemon >> ~/source-builds/.git/helpers.sh
            . ~/source-builds/.git/helpers.sh
            set -e
            mkdir -p "$held" "$forge/served/shop"
            source_repository one LIBRARY.md
            source_repository two MANUAL.md
            source_repository three NOTES.md
            ln -s "$held/one.git" "$forge/served/shop/one"
            ln -s "$held/two.git" "$forge/served/shop/two"
            origin="$(cat "$forge/origin")"
            answers "{\"gitAddresses\": [\"$origin/\"], \"heads\": {}, \"builds\": {}}"
            cd "$app"
            git subtree add -q --prefix=lib --squash "$held/one.git" main
            git subtree add -q --prefix=docs --squash "$held/two.git" main
            git subtree add -q --prefix=notes --squash "$held/three.git" main
            # A start reads what the project's upstream holds.
            git push -q "$app/.git/upstream.git" HEAD:main
            # The build source is kept over the daemon alone; no command names one.
            reader="{\"adapter\": \"stub-forge\", \"address\": \"$origin/\", \"credential\": \"stub-forge-review\"}"
            # One source names the credential, for the other it is found by where the source lies.
            sources KeepSubtreeSource lib "$origin/shop/one" "{\"adapter\": \"stub-forge\", \"address\": \"$origin/\"}"
            sources KeepSubtreeSource docs "$origin/shop/two" "$reader"
            sources KeepSubtreeSource notes "$held/three.git"
            """
        Then it exits zero
        And its output contains "KeepSubtreeSource lib: done"
        And its output contains "KeepSubtreeSource docs: done"
        And its output contains "KeepSubtreeSource notes: done"
        When a task is started in "source-builds" for the "stub" agent and left running
        And a script runs about the task:
            """
            . ~/source-builds/.git/helpers.sh
            seen {task}
            ps -eo args | grep -c '[w]atch-builds {task} ' | sed 's/^/helpers before a push: /'
            """
        Then its output contains "helpers before a push: 0"
        And its output contains "built: None"
        And its output contains "source lib push: None reader: none"
        And its output contains "source docs push: None reader: none"
        And its output contains "source notes push: None reader: none"
        When a script runs about the task:
            """
            podman exec --user agent {task} sh -c 'cd /workspace && echo more >> lib/LIBRARY.md && echo more >> docs/MANUAL.md && echo more >> notes/NOTES.md && git add -A && git -c user.email=agent@localhost -c user.name=agent commit -qm "acceptance: work in three sources" && timeout 60 git push -q porelo HEAD:"$PORELO_TASK_REF"'
            """
        Then it exits zero
        And within 90 seconds this script about the task exits zero:
            """
            . ~/source-builds/.git/helpers.sh
            said=$(seen {task})
            echo "$said"
            test "$(echo "$said" | grep -c ' push: pushed ')" -eq 3
            """
        When a script runs:
            """
            . ~/source-builds/.git/helpers.sh
            released one > ~/source-builds/.git/first-one
            released two > ~/source-builds/.git/first-two
            cmp -s ~/source-builds/.git/first-one ~/source-builds/.git/first-two || echo "each source has a commit of its own"
            built failure success
            """
        Then it exits zero
        And its output contains "each source has a commit of its own"
        And within 120 seconds this script about the task exits zero:
            """
            one=$(cut -c1-12 ~/source-builds/.git/first-one)
            two=$(cut -c1-12 ~/source-builds/.git/first-two)
            podman exec --user agent {task} grep -q '^verdict: failure' "/porelo/files/build-lib-$one.txt" \
                && podman exec --user agent {task} grep -q '^verdict: success' "/porelo/files/build-docs-$two.txt"
            """
        When a script runs about the task:
            """
            . ~/source-builds/.git/helpers.sh
            one=$(cut -c1-12 ~/source-builds/.git/first-one)
            two=$(cut -c1-12 ~/source-builds/.git/first-two)
            podman exec --user agent {task} cat "/porelo/files/build-lib-$one.txt" "/porelo/files/build-lib-$one-1.log" | sed 's/^/of lib: /'
            podman exec --user agent {task} cat "/porelo/files/build-docs-$two.txt" | sed 's/^/of docs: /'
            porelo task status {task} | grep '^src build ' | sed "s/$one/COMMIT/; s/$two/COMMIT/"
            seen {task}
            porelo task status {task} --json | python3 -I -c '
            import json, sys
            for s in json.load(sys.stdin)["sources"]:
                print("status", s["directory"], "push:", (s.get("push") or {}).get("state"), "reader:", s["buildReader"] or "none",
                      "newest:", (s["builds"] or [{}])[0].get("verdict"), "problem:", s["buildProblem"][:24] or "none")
            '
            # The helper names the credential, never its value.
            ps -eo args | grep '[w]atch-builds {task} ' | sed 's/^/helper: /'
            echo "helpers side by side: $(ps -eo args | grep -c '[w]atch-builds {task} ')"
            """
        Then its output contains "of lib: directory: lib"
        And its output contains "of lib: MARKER-one expected 1 but was 2"
        And its output contains "of docs: directory: docs"
        And its output does not contain "of docs: MARKER"
        And its output has a line matching "^src build +lib COMMIT +failure since .*"
        And its output has a line matching "^src build +docs COMMIT +success since .*"
        And its output has a line matching "^src build +notes +nothing reads its builds: .*"
        And its output contains "source lib push: pushed reader: stub-forge newest: failure"
        And its output contains "source docs push: pushed reader: stub-forge newest: success"
        And its output contains "source notes push: pushed reader: none newest: None"
        And its output contains "status lib push: pushed reader: stub-forge newest: failure problem: none"
        And its output contains "status docs push: pushed reader: stub-forge newest: success problem: none"
        And its output contains "status notes push: pushed reader: none newest: None problem: nothing reads its builds"
        And its output contains "built: failure"
        And its output contains "helpers side by side: 2"
        And its output contains "--credential stub-forge-review"
        And its output does not contain the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        # A second push, whose verdict is the proof that the helper went round again after the first.
        When a script runs about the task:
            """
            podman exec --user agent {task} sh -c 'cd /workspace && echo fixed >> lib/LIBRARY.md && git add -A && git -c user.email=agent@localhost -c user.name=agent commit -qm "acceptance: the library fixed" && timeout 60 git push -q porelo HEAD:"$PORELO_TASK_REF"'
            """
        Then it exits zero
        And within 90 seconds this script exits zero:
            """
            . ~/source-builds/.git/helpers.sh
            released one > ~/source-builds/.git/second-one
            test -s ~/source-builds/.git/second-one && ! cmp -s ~/source-builds/.git/first-one ~/source-builds/.git/second-one
            """
        When a script runs:
            """
            . ~/source-builds/.git/helpers.sh
            git --git-dir="$held/one.git" merge-base --is-ancestor "$(cat ~/source-builds/.git/first-one)" "$(cat ~/source-builds/.git/second-one)" && echo "the branch went on from the first push"
            test "$(released two)" = "$(cat ~/source-builds/.git/first-two)" && echo "the source not changed again stays where it was"
            built success success
            """
        Then it exits zero
        And its output contains "the branch went on from the first push"
        And its output contains "the source not changed again stays where it was"
        And within 120 seconds this script about the task exits zero:
            """
            . ~/source-builds/.git/helpers.sh
            said=$(seen {task})
            echo "$said"
            echo "$said" | grep -qx 'built: success'
            """
        When a script runs about the task:
            """
            first=$(cat ~/source-builds/.git/first-one)
            echo "times the first failure was told: $(grep -F "$first" ~/.local/state/porelo/builds/{task}.jsonl | grep -c '"verdict":"failure"')"
            podman exec --user agent {task} ls /porelo/files | grep -c '^build-notes-' | sed 's/^/files about notes: /'
            """
        Then its output contains "times the first failure was told: 1"
        And its output contains "files about notes: 0"
        And the task's container environment does not contain the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        When a script runs about the task:
            """
            porelo task remove {task} --force > /dev/null
            echo "remove exit $?"
            ps -eo args | grep -c '[w]atch-builds {task} ' | sed 's/^/helpers after the end: /'
            . ~/source-builds/.git/helpers.sh
            sources ForgetSubtreeSource lib
            sources ForgetSubtreeSource docs
            sources ForgetSubtreeSource notes
            """
        Then its output contains "remove exit 0"
        And its output contains "helpers after the end: 0"
        And its output contains "ForgetSubtreeSource lib: done"
        And its output contains "ForgetSubtreeSource docs: done"
        And its output contains "ForgetSubtreeSource notes: done"
