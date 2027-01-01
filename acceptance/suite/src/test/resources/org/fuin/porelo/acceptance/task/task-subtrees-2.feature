# Reads porelo's printed form: the start's lines and its refusal; the subtrees' facts are the daemon's own fields.
@slow @long
Feature: A task works on the repositories its checkout holds as squashed subtrees (part 2)

    Each source is a directory of the checkout, added with git subtree and --squash, so nothing of its history but one
    tree reaches the task. Approved work of a start in a checkout comes back into it, so that start asks no source for an
    address or the right to push. A start in a named project sends each directory's work to its source: it finds the
    sources in the repository's history, says where each comes from, and refuses before anything is made where one cannot
    take part. The sources here are bare repositories on the machine; the one whose right to push can be asked is served
    by the stub git forge.

    Background:
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a daemon of this scenario's own
        And the scenario's vault is open to its daemon
        # What every scenario below does with its repositories. Sourced, it makes a folder and a repository name no
        # other run had, since the mirror of a repository in 'default' outlives its entry, and takes all of it back.
        And a script runs:
            """
            cat > ~/.porelo-acceptance-subtrees.sh <<'SH'
            base=$(mktemp -d)
            repo="subtree$(basename "$base" | tr 'A-Z' 'a-z' | tr -dc 'a-z0-9')"
            app="$base/$repo"
            # Where a start goes, unless in_project says otherwise: the checkout, whose project is 'default'.
            project=default
            task=porelo-default_probe
            named_project=()
            finished() {
                porelo task remove "$task" --force > /dev/null 2>&1
                (cd "$app" 2>/dev/null && for kept in lib docs; do porelo task subtree-source forget "$kept" > /dev/null 2>&1; done)
                porelo project default remove "$repo" > /dev/null 2>&1
                [ "$project" = default ] || porelo project remove "$project" --force > /dev/null 2>&1
                rm -rf -- "${XDG_DATA_HOME:-$HOME/.local/share}/porelo/mirrors/default/$repo.git" "$base"
                rm -f -- ~/.porelo-acceptance-subtrees.sh
            }
            trap finished EXIT
            # made <folder> <name> <email>: a repository whose commits carry that identity
            made() {
                git init -q --initial-branch=main "$1"
                git -C "$1" config user.name "$2"
                git -C "$1" config user.email "$3"
            }
            # committed <folder> <file> <subject>
            committed() {
                echo "a line of $2" > "$1/$2"
                git -C "$1" add -- "$2"
                git -C "$1" commit -q -m "$3"
            }
            # source_repository <name> <file>: a bare repository whose main holds the file
            source_repository() {
                git init -q --bare --initial-branch=main "$base/$1.git"
                made "$base/$1-work" "Source Person" source-person@example.org
                committed "$base/$1-work" "$2" "source-subject-$1"
                git -C "$base/$1-work" push -q "$base/$1.git" HEAD:main
            }
            checkout() {
                made "$app" T t@example.org
                committed "$app" README.md first
            }
            # added <directory> <source> <--squash or ""> [address]: adds it, with a remote named after the directory
            # that holds its commit and has the address, the source's path where none is given
            added() {
                git -C "$app" remote add "$1" "${4:-$base/$2.git}"
                git -C "$app" fetch -q "$base/$2.git" "+refs/heads/main:refs/remotes/$1/main"
                git -C "$app" subtree add -q --prefix="$1" ${3:+"$3"} "$base/$2.git" main
            }
            # subtree <as added>: a subtree whose address the person confirmed, without which no start uses it
            subtree() {
                added "$@"
                (cd "$app" && porelo task subtree-source keep "$1" --address "${4:-$base/$2.git}" --branch main > /dev/null)
            }
            # in_project: from here on a start names a guarded project whose repository is the checkout, so its work goes to
            # its sources
            in_project() {
                project="$repo"
                task="porelo-${repo}_probe"
                named_project=(--project "$repo" --repository "$repo")
                local folder="${XDG_CONFIG_HOME:-$HOME/.config}/porelo/projects/$repo"
                (umask 077; mkdir -p "$folder")
                {
                    printf '%s\n' 'project:' "  name: \"$repo\"" '  security_class: "guarded"' "  upstream: \"$app\""
                    project_runtime
                    printf '%s\n' 'image:' '  from: "ubuntu:24.04"'
                } > "$folder/project.yml"
            }
            start() {
                (cd "$app" && timeout 600 porelo task start probe "${named_project[@]}" --agent stub --detach --clearance deny > "$base/start.log" 2>&1)
                echo "start exit $?"
            }
            # named <directory> <address>: whether one line of the start says both
            named() {
                grep -F -- "$2" "$base/start.log" | grep -qw -- "$1" && echo "the start names $1 with its address"
            }
            # warned <directory>: whether the start says its right to push was not checked
            warned() {
                grep -i "not checked" "$base/start.log" | grep -qw -- "$1" && echo "the start warns about $1"
            }
            lines_about_subtrees() {
                echo "lines about subtrees: $(grep -c -i 'subtree \|subtrees\|not checked' "$base/start.log")"
            }
            # can_start <task>: the outcome, then each source's
            can_start() {
                ask_daemon 120 TaskControl/CanStart "{\"project\":\"$project\",\"agent\":\"stub\",\"repository\":\"$repo\",\"task\":\"$1\"}" 2>/dev/null \
                    | python3 -I -c '
            import json, sys
            reply = json.load(sys.stdin)
            print("can start:", reply.get("error") or reply["outcome"])
            if not reply.get("error"):
                print("sources checked:", len(reply["sources"]))
                for s in reply["sources"]:
                    print("source", s["directory"] + ":", s["outcome"], "push checked:", s.get("pushChecked"))
            '
            }
            # subtrees: what the daemon answers about the checkout
            subtrees() {
                ask_daemon 120 Projects/Subtrees "{\"checkout\":\"$app\"}" 2>/dev/null \
                    | python3 -I -c '
            import json, os, sys
            reply = json.load(sys.stdin)
            if reply.get("error"):
                print("subtrees:", reply["error"])
            else:
                for s in reply["subtrees"]:
                    print("subtree", s["directory"] + ":", os.path.basename(s.get("address") or "no address"),
                          "from:", s.get("addressFrom"), "branch:", s.get("branch"),
                          "squashed:", s["squashed"], "moved:", s.get("moved"))
            '
            }
            # nothing_made: what a refused start of the task must not leave
            nothing_made() {
                podman container exists "$task"
                case $? in 0) echo "a container was made" ;; 1) echo "no container was made" ;; *) echo "podman could not be asked" ;; esac
                porelo task list --json | python3 -I -c 'import json, sys; print("tasks listed:", sum(1 for t in json.load(sys.stdin)["tasks"] if t["task"] == "probe" and t["project"] == sys.argv[1]))' "$project"
                reservation
            }
            # reservation: a name let go of keeps its file, with the stage RETIRED
            reservation() {
                python3 -I -c '
            import json, sys
            try:
                stage = json.load(open(sys.argv[1]))["stage"]
            except FileNotFoundError:
                stage = "RETIRED"
            print("the name is free" if stage == "RETIRED" else "the name is taken: " + stage)
            ' "${XDG_STATE_HOME:-$HOME/.local/state}/porelo/task-identities/$task.json"
            }
            SH
            declare -f ask_daemon project_runtime >> ~/.porelo-acceptance-subtrees.sh
            """
        And it exits zero

    Scenario: two subtrees added from one address are both refused, and nothing is made
        # Both would push to the one branch porelo/<task> of that repository.
        When a script runs:
            """
            . ~/.porelo-acceptance-subtrees.sh
            set -e
            source_repository one LIBRARY.md
            checkout
            in_project
            subtree lib one --squash
            subtree docs one --squash
            set +e
            start
            named lib "$base/one.git"
            named docs "$base/one.git"
            grep -o "nothing was created" "$base/start.log"
            nothing_made
            can_start probe
            true
            """
        Then it exits zero
        And its output contains "start exit 65"
        And its output contains "the start names lib with its address"
        And its output contains "the start names docs with its address"
        And its output contains "nothing was created"
        And its output contains "no container was made"
        And its output contains "tasks listed: 0"
        And its output contains "the name is free"
        And its output contains "can start: SOURCES_REFUSED"
        And its output contains "sources checked: 2"
        And its output contains "source lib: NOT_ALLOWED"
        And its output contains "source docs: NOT_ALLOWED"

    @pr-review
    Scenario: a source whose forge refuses the person the task's branch refuses the start before any task exists
        # The repository takes no push over https, as a forge answers a credential that may only read: it is read, and
        # the push is answered 403. The same source with the right is the proof that nothing else refused it.
        Given the stub git forge serves pull requests to the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        And at the stub forge the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is the token of "porelo-reviewer"
        And the credentials hold the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "stub-forge-review" for the instance "stub-forge@{forge}/" of kind "token"
        And the credentials hold the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "stub-forge-git" for the instance "git@{forge}/" of kind "token"
        When a script runs:
            """
            . ~/.porelo-acceptance-subtrees.sh
            set -e
            source_repository one LIBRARY.md
            checkout
            in_project
            forge=~/porelo-stub-git-forge
            mkdir -p "$forge/served/shop"
            ln -s "$base/one.git" "$forge/served/shop/one"
            address="$(cat "$forge/origin")/shop/one"
            # The adapter says that its forge hosts git there, as a real forge's does. The daemon keeps what an adapter
            # described until its file changes.
            python3 -I - "$(cat "$forge/origin")/" <<'EOF'
            import json, os, pathlib, sys
            data = os.environ.get("XDG_DATA_HOME") or os.path.expanduser("~/.local/share")
            answers = pathlib.Path(data, "porelo/adapters/stub-forge/answers.json")
            said = json.loads(answers.read_text())
            said["gitAddresses"] = [sys.argv[1]]
            answers.write_text(json.dumps(said))
            (answers.parent / "adapter").touch()
            EOF
            subtree lib one --squash "$address"
            git --git-dir="$base/one.git" config http.receivepack false
            set +e
            start
            named lib "$address"
            grep -o "nothing was created" "$base/start.log"
            nothing_made
            can_start probe | sed 's/^/without the right: /'
            git --git-dir="$base/one.git" config http.receivepack true
            can_start probe | sed 's/^/with the right: /'
            echo "branches the checks left: $(git --git-dir="$base/one.git" for-each-ref refs/heads/porelo/ | wc -l)"
            true
            """
        Then it exits zero
        And its output contains "start exit 65"
        And its output contains "the start names lib with its address"
        And its output contains "nothing was created"
        And its output contains "no container was made"
        And its output contains "tasks listed: 0"
        And its output contains "the name is free"
        And its output contains "without the right: can start: SOURCES_REFUSED"
        And its output contains "without the right: source lib: PUSH_REFUSED"
        And its output contains "with the right: can start: READY"
        And its output contains "with the right: source lib: READY push checked: True"
        And its output contains "branches the checks left: 0"

    @pr-review
    Scenario: an access the forge takes back after the check before a start refuses the start
        # The forge alone changes, nothing on this machine. The check a moment later still goes by what the one before
        # heard and asks nobody, which shows that the start asked by itself. What was heard is kept ten minutes here, so
        # that a slow machine does not outlive it between the two.
        Given the account's settings multiply the limits under "polling" by 20
        And the daemon's unit is stopped
        And the daemon is started again
        And the scenario's vault is open to its daemon
        And the stub git forge serves pull requests to the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        And at the stub forge the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is the token of "porelo-reviewer"
        And the credentials hold the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "stub-forge-review" for the instance "stub-forge@{forge}/" of kind "token"
        And the credentials hold the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "stub-forge-git" for the instance "git@{forge}/" of kind "token"
        When a script runs:
            """
            . ~/.porelo-acceptance-subtrees.sh
            set -e
            source_repository one LIBRARY.md
            checkout
            in_project
            forge=~/porelo-stub-git-forge
            mkdir -p "$forge/served/shop"
            ln -s "$base/one.git" "$forge/served/shop/one"
            address="$(cat "$forge/origin")/shop/one"
            python3 -I - "$(cat "$forge/origin")/" <<'EOF'
            import json, os, pathlib, sys
            data = os.environ.get("XDG_DATA_HOME") or os.path.expanduser("~/.local/share")
            answers = pathlib.Path(data, "porelo/adapters/stub-forge/answers.json")
            said = json.loads(answers.read_text())
            said["gitAddresses"] = [sys.argv[1]]
            answers.write_text(json.dumps(said))
            (answers.parent / "adapter").touch()
            EOF
            subtree lib one --squash "$address"
            git --git-dir="$base/one.git" config http.receivepack false
            set +e
            start | sed 's/^/without the right: /'
            git --git-dir="$base/one.git" config http.receivepack true
            # The first check may still settle the credential's account, which is a change on this machine.
            can_start probe > /dev/null
            can_start probe | sed 's/^/before: /'
            : > "$forge/credential.sha256"
            asked=$(wc -l < "$forge/forge.log")
            can_start probe | sed 's/^/a moment later: /'
            echo "asked by the check a moment later: $(($(wc -l < "$forge/forge.log") - asked))"
            start | sed 's/^/without the access: /'
            named lib "$address"
            grep -o "nothing was created" "$base/start.log"
            nothing_made
            true
            """
        Then it exits zero
        And its output contains "before: source lib: READY push checked: True"
        And its output contains "a moment later: source lib: READY push checked: True"
        And its output contains "asked by the check a moment later: 0"
        And its output contains "without the right: start exit 65"
        And its output contains "without the access: start exit 65"
        And its output contains "the start names lib with its address"
        And its output contains "nothing was created"
        And its output contains "no container was made"
        And its output contains "tasks listed: 0"
        And its output contains "the name is free"

    Scenario: a source at a local path starts, with the warning that its right to push was not checked
        When a script runs:
            """
            . ~/.porelo-acceptance-subtrees.sh
            set -e
            source_repository one LIBRARY.md
            checkout
            in_project
            subtree lib one --squash
            set +e
            start
            warned lib
            podman container exists "$task" && echo "the task stands"
            can_start another
            true
            """
        Then it exits zero
        And its output contains "start exit 0"
        And its output contains "the start warns about lib"
        And its output contains "the task stands"
        And its output contains "source lib: READY push checked: False"
