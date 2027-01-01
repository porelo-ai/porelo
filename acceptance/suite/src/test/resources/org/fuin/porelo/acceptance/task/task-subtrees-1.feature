# Reads porelo's printed form: the start's lines and its refusal; the subtrees' facts are the daemon's own fields.
@slow @long
Feature: A task works on the repositories its checkout holds as squashed subtrees (part 1)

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

    Scenario: a start in a project names two squashed subtrees beside the gate, and an approval gives a source its own directory
        When a script runs:
            """
            . ~/.porelo-acceptance-subtrees.sh
            set -e
            source_repository one LIBRARY.md
            source_repository two MANUAL.md
            checkout
            in_project
            subtree lib one --squash
            subtree docs two --squash
            set +e
            start
            grep -q '^gate  ' "$base/start.log" && echo "the start names its gate"
            named lib "$base/one.git"
            named docs "$base/two.git"
            reservation
            can_start another
            subtrees
            # Detached, so the start returns before the workspace is cloned from the gate.
            for i in $(seq 1 120); do podman exec --user agent "$task" git -C /workspace rev-parse HEAD > /dev/null 2>&1 && break; sleep 1; done
            podman exec --user agent "$task" cat /workspace/README.md /workspace/lib/LIBRARY.md /workspace/docs/MANUAL.md
            podman exec --user agent "$task" git -C /workspace log --format='%an %ae %B' > "$base/history" \
                && echo "source history in the task: $(grep -c -i 'source-subject\|source.person' "$base/history")"
            podman exec --user agent "$task" sh -c 'cd /workspace && echo more >> lib/LIBRARY.md && echo note > notes.txt && git add lib/LIBRARY.md notes.txt && git -c user.email=agent@localhost -c user.name=agent commit -qm "acceptance: work in one source" && timeout 30 git push -q porelo HEAD:"$PORELO_TASK_REF"'
            echo "push exit $?"
            reviewed=$(porelo gate review probe --project "$project" | sed -n 's/^reviewed  //p')
            porelo gate approve probe --project "$project" --commit "$reviewed"
            echo "approve exit $?"
            git --git-dir="$base/one.git" show porelo/probe:LIBRARY.md | tail -1 | sed 's/^/released: /'
            echo "files in the released branch: $(git --git-dir="$base/one.git" ls-tree -r --name-only porelo/probe | tr '\n' ' ')"
            git --git-dir="$base/two.git" rev-parse -q --verify porelo/probe > /dev/null || echo "the unchanged source got no branch"
            true
            """
        Then it exits zero
        And its output contains "start exit 0"
        And its output contains "the start names its gate"
        And its output contains "the start names lib with its address"
        And its output contains "the start names docs with its address"
        # What a refused start below must not leave is there after one that ran.
        And its output contains "the name is taken: CREATED"
        And its output contains "can start: READY"
        And its output contains "sources checked: 2"
        And its output contains "subtree lib: one.git from: kept branch: main squashed: True moved: False"
        And its output contains "subtree docs: two.git from: kept branch: main squashed: True moved: False"
        And its output contains "a line of README.md"
        And its output contains "a line of LIBRARY.md"
        And its output contains "a line of MANUAL.md"
        And its output contains "source history in the task: 0"
        And its output contains "push exit 0"
        And its output contains "approve exit 0"
        And its output contains "released: more"
        And its output contains "files in the released branch: LIBRARY.md"
        And its output contains "the unchanged source got no branch"

    Scenario: a submodule beside a subtree refuses the start, and nothing is made
        When a script runs:
            """
            . ~/.porelo-acceptance-subtrees.sh
            set -e
            source_repository one LIBRARY.md
            source_repository two MANUAL.md
            checkout
            in_project
            subtree lib one --squash
            git -C "$app" -c protocol.file.allow=always submodule --quiet add "$base/two.git" vendored
            git -C "$app" commit -q -m "a submodule"
            set +e
            start
            grep -qw vendored "$base/start.log" && echo "the refusal names the submodule"
            grep -o "nothing was created" "$base/start.log"
            nothing_made
            can_start probe
            true
            """
        Then it exits zero
        And its output contains "start exit 65"
        And its output contains "the refusal names the submodule"
        And its output contains "nothing was created"
        And its output contains "no container was made"
        And its output contains "tasks listed: 0"
        And its output contains "the name is free"
        And its output contains "can start: SOURCES_REFUSED"
        And its output contains "sources checked: 2"
        And its output contains "source vendored: SUBMODULE"
        And its output contains "source lib: READY"

    Scenario: a repository with a submodule and no subtree starts, and names no subtree
        When a script runs:
            """
            . ~/.porelo-acceptance-subtrees.sh
            set -e
            source_repository one LIBRARY.md
            checkout
            in_project
            git -C "$app" -c protocol.file.allow=always submodule --quiet add "$base/one.git" vendored
            git -C "$app" commit -q -m "a submodule"
            set +e
            start
            lines_about_subtrees
            podman container exists "$task" && echo "the task stands"
            can_start another
            true
            """
        Then it exits zero
        And its output contains "start exit 0"
        And its output contains "lines about subtrees: 0"
        And its output contains "the task stands"
        And its output contains "can start: READY"
        And its output contains "sources checked: 0"

    Scenario: a subtree added without --squash is named, and the start is refused
        When a script runs:
            """
            . ~/.porelo-acceptance-subtrees.sh
            set -e
            source_repository one LIBRARY.md
            source_repository two MANUAL.md
            checkout
            in_project
            added lib one ""
            subtree docs two --squash
            set +e
            start
            grep -qw lib "$base/start.log" && echo "the refusal names the subtree"
            grep -o "nothing was created" "$base/start.log"
            nothing_made
            can_start probe
            subtrees
            true
            """
        Then it exits zero
        And its output contains "start exit 65"
        And its output contains "the refusal names the subtree"
        And its output contains "nothing was created"
        And its output contains "no container was made"
        And its output contains "tasks listed: 0"
        And its output contains "the name is free"
        And its output contains "can start: SOURCES_REFUSED"
        And its output contains "source lib: NOT_SQUASHED"
        And its output contains "source docs: READY"
        And its output contains "subtree lib: one.git from: remote branch: main squashed: False"
