# Reads porelo's printed form: the status page's source lines; what each source got is the listing's own fields.
@slow
Feature: The builds of each repository an online task pushed to

    The checkout of an online project holds two repositories as squashed subtrees. The task's push is passed on to
    each one it changed. One is served by the stub git forge, and a build source is kept for it there; the other is a
    path on the machine, which no forge builds. The checkout's own repository has no build reader either. The stub
    build reader answers from a file the scenario writes.

    @pr-review
    Scenario: a source's build reaches the task once under its directory, and the source nothing builds is named
        Given the suite runs as an unprivileged user
        And the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And the stub git forge serves pull requests to the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        And at the stub forge the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is the token of "porelo-author"
        And the credentials hold the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "stub-forge-review" for the instance "stub-forge@{forge}/" of kind "token"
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
            said.update(json.loads(sys.argv[1]))
            file.write_text(json.dumps(said))
            EOF
            }
            # sources <method> <directory> [address] [build source]: one call to the daemon about the project's repository
            sources() {
                python3 -I -c '
            import json, sys
            method, directory, address, build = (sys.argv[1:] + ["", ""])[:4]
            asked = {"project": "source-builds", "repository": "source-builds", "directory": directory}
            if address:
                asked.update(address=address, branch="main")
            if build:
                asked["build"] = json.loads(build)
            sys.stdout.write(json.dumps({"method": "org.fuin.porelo.Tasks1." + method, "parameters": asked}) + "\0")
            ' "$@" | timeout 120 porelo daemon connect | tr '\0' '\n' | head -1 \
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
            released() { git --git-dir="$held/$1.git" for-each-ref --format='%(objectname)' refs/heads/ | grep -v "$(git --git-dir="$held/$1.git" rev-parse main)"; }
            branch_of() { git --git-dir="$held/$1.git" for-each-ref --format='%(refname:lstrip=2)' refs/heads/ | grep -vx main; }
            SH
            . ~/source-builds/.git/helpers.sh
            set -e
            mkdir -p "$held" "$forge/served/shop"
            source_repository one LIBRARY.md
            source_repository two MANUAL.md
            ln -s "$held/one.git" "$forge/served/shop/one"
            origin="$(cat "$forge/origin")"
            answers "{\"gitAddresses\": [\"$origin/\"], \"heads\": {}, \"builds\": {}}"
            cd "$app"
            git subtree add -q --prefix=lib --squash "$held/one.git" main
            git subtree add -q --prefix=docs --squash "$held/two.git" main
            # A start reads what the project's upstream holds.
            git push -q "$app/.git/upstream.git" HEAD:main
            # The build source is kept over the daemon alone; no command names one.
            sources KeepSubtreeSource lib "$origin/shop/one" "{\"adapter\": \"stub-forge\", \"address\": \"$origin/\", \"credential\": \"stub-forge-review\"}"
            sources KeepSubtreeSource docs "$held/two.git"
            """
        Then it exits zero
        And its output contains "KeepSubtreeSource lib: done"
        And its output contains "KeepSubtreeSource docs: done"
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
        When a script runs about the task:
            """
            podman exec --user agent {task} sh -c 'cd /workspace && echo more >> lib/LIBRARY.md && echo more >> docs/MANUAL.md && git add -A && git -c user.email=agent@localhost -c user.name=agent commit -qm "acceptance: work in two sources" && timeout 60 git push -q porelo HEAD:"$PORELO_TASK_REF"'
            """
        Then it exits zero
        And within 90 seconds this script about the task exits zero:
            """
            . ~/source-builds/.git/helpers.sh
            said=$(seen {task})
            echo "$said"
            test "$(echo "$said" | grep -c ' push: pushed ')" -eq 2
            """
        When a script runs:
            """
            . ~/source-builds/.git/helpers.sh
            released one > ~/source-builds/.git/first
            sha=$(cat ~/source-builds/.git/first)
            answers "{\"heads\": {\"$(branch_of one)\": \"$sha\"}, \"builds\": {\"$sha\": {\"verdict\": \"failure\", \"jobs\": [{\"name\": \"Build / unit tests\", \"result\": \"failure\", \"log\": \"MARKER-source FooTest expected 1 but was 2\\n\"}]}}}"
            """
        Then it exits zero
        And within 120 seconds this script about the task exits zero:
            """
            short=$(cut -c1-12 ~/source-builds/.git/first)
            podman exec --user agent {task} grep -q '^verdict: failure' "/porelo/files/build-lib-$short.txt"
            """
        When a script runs about the task:
            """
            . ~/source-builds/.git/helpers.sh
            short=$(cut -c1-12 ~/source-builds/.git/first)
            podman exec --user agent {task} cat "/porelo/files/build-lib-$short.txt" "/porelo/files/build-lib-$short-1.log"
            porelo task status {task} | grep '^src build ' | sed "s/$short/COMMIT/"
            seen {task}
            # The helper names the credential, never its value.
            ps -eo args | grep '[w]atch-builds {task} ' | sed 's/^/helper: /'
            """
        Then its output contains "directory: lib"
        And its output contains "MARKER-source FooTest expected 1 but was 2"
        And its output has a line matching "^src build +lib COMMIT +failure since .*"
        And its output has a line matching "^src build +docs +nothing reads its builds: .*"
        And its output contains "source lib push: pushed reader: stub-forge newest: failure"
        And its output contains "source docs push: pushed reader: none newest: None"
        And its output contains "built: failure"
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
            released one > ~/source-builds/.git/second
            test -s ~/source-builds/.git/second && ! cmp -s ~/source-builds/.git/first ~/source-builds/.git/second
            """
        When a script runs:
            """
            . ~/source-builds/.git/helpers.sh
            first=$(cat ~/source-builds/.git/first)
            second=$(cat ~/source-builds/.git/second)
            answers "{\"heads\": {\"$(branch_of one)\": \"$second\"}, \"builds\": {\"$first\": {\"verdict\": \"failure\"}, \"$second\": {\"verdict\": \"success\"}}}"
            """
        Then it exits zero
        And within 120 seconds this script about the task exits zero:
            """
            . ~/source-builds/.git/helpers.sh
            said=$(seen {task})
            echo "$said"
            echo "$said" | grep -qx 'built: success'
            """
        When a script runs about the task:
            """
            first=$(cat ~/source-builds/.git/first)
            echo "times the first failure was told: $(grep -F "$first" ~/.local/state/porelo/builds/{task}.jsonl | grep -c '"verdict":"failure"')"
            podman exec --user agent {task} ls /porelo/files | grep -c '^build-docs-' | sed 's/^/files about docs: /'
            """
        Then its output contains "times the first failure was told: 1"
        And its output contains "files about docs: 0"
        And the task's container environment does not contain the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        When a script runs about the task:
            """
            porelo task remove {task} --force > /dev/null
            echo "remove exit $?"
            ps -eo args | grep -c '[w]atch-builds {task} ' | sed 's/^/helpers after the end: /'
            . ~/source-builds/.git/helpers.sh
            sources ForgetSubtreeSource lib
            sources ForgetSubtreeSource docs
            """
        Then its output contains "remove exit 0"
        And its output contains "helpers after the end: 0"
        And its output contains "ForgetSubtreeSource lib: done"
        And its output contains "ForgetSubtreeSource docs: done"
