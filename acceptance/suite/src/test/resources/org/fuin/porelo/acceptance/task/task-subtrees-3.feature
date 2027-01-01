# Reads porelo's printed form: the start's lines and its refusal; the subtrees' facts are the daemon's own fields.
@slow @long
Feature: A task works on the repositories its checkout holds as squashed subtrees (part 3)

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

    Scenario: a source at a local path whose hook refuses the task's branch starts with the same warning
        # A hook runs on a real push alone, which no check before a start makes. Its refusal shows at the release, which
        # is added here with the release of a task's work to its sources.
        When a script runs:
            """
            . ~/.porelo-acceptance-subtrees.sh
            set -e
            source_repository one LIBRARY.md
            checkout
            in_project
            subtree lib one --squash
            printf '#!/bin/sh\n! grep -q " refs/heads/porelo/"\n' > "$base/one.git/hooks/pre-receive"
            chmod +x "$base/one.git/hooks/pre-receive"
            set +e
            git -C "$base/one-work" push -q "$base/one.git" HEAD:refs/heads/other > /dev/null 2>&1 && echo "the hook takes another branch"
            git -C "$base/one-work" push -q "$base/one.git" HEAD:refs/heads/porelo/probe > /dev/null 2>&1 || echo "the hook refuses the task's branch"
            start
            warned lib
            podman container exists "$task" && echo "the task stands"
            can_start another
            true
            """
        Then it exits zero
        And its output contains "the hook takes another branch"
        And its output contains "the hook refuses the task's branch"
        And its output contains "start exit 0"
        And its output contains "the start warns about lib"
        And its output contains "the task stands"
        And its output contains "source lib: READY push checked: False"

    Scenario: a repository without subtrees starts, and names none
        When a script runs:
            """
            . ~/.porelo-acceptance-subtrees.sh
            set -e
            checkout
            in_project
            set +e
            start
            grep -q '^gate  ' "$base/start.log" && echo "the start names its gate"
            lines_about_subtrees
            podman container exists "$task" && echo "the task stands"
            can_start another
            true
            """
        Then it exits zero
        And its output contains "start exit 0"
        And its output contains "the start names its gate"
        And its output contains "lines about subtrees: 0"
        And its output contains "the task stands"
        And its output contains "can start: READY"
        And its output contains "sources checked: 0"

    Scenario: an address no remote holds is asked for, kept on the machine once it is the source's, and forgotten
        When a script runs:
            """
            . ~/.porelo-acceptance-subtrees.sh
            set -e
            source_repository one LIBRARY.md
            source_repository two MANUAL.md
            checkout
            in_project
            added lib one --squash
            git -C "$app" remote remove lib
            set +e
            cd "$app"
            start
            grep -qw lib "$base/start.log" && echo "the refusal names the subtree"
            nothing_made
            can_start probe | sed 's/^/unknown: /'
            # A repository that does not hold the commit the directory was added at.
            porelo task subtree-source keep lib --address "$base/two.git" --branch main > "$base/wrong" 2>&1 \
                && echo "the wrong address was kept" || echo "the wrong address was refused"
            grep -qF "$base/two.git" "$base/wrong" && echo "the refusal names the wrong address"
            subtrees | sed 's/^/after the wrong one: /'
            porelo task subtree-source keep lib --address "$base/one.git" --branch main > /dev/null
            echo "keep exit $?"
            subtrees | sed 's/^/kept: /'
            cd "$base"
            porelo task subtrees -C "$app" > "$base/shown"
            echo "subtrees exit $?"
            grep -A 1 -xF lib "$base/shown" | grep -qF "$base/one.git" && echo "the command shows lib with its address"
            cd "$app"
            echo "changes in the checkout: $(git status --porcelain | wc -l)"
            echo "its settings naming the source: $(git config --local --list | grep -c -F "$base/one.git")"
            can_start probe | sed 's/^/known: /'
            porelo task subtree-source forget lib > /dev/null
            echo "forget exit $?"
            subtrees | sed 's/^/forgotten: /'
            cd "$HOME"
            """
        Then it exits zero
        And its output contains "start exit 65"
        And its output contains "the refusal names the subtree"
        And its output contains "no container was made"
        And its output contains "tasks listed: 0"
        And its output contains "the name is free"
        And its output contains "unknown: source lib: ADDRESS_UNKNOWN"
        And its output contains "the wrong address was refused"
        And its output contains "the refusal names the wrong address"
        And its output contains "after the wrong one: subtree lib: no address from: None"
        And its output contains "keep exit 0"
        And its output contains "kept: subtree lib: one.git from: kept branch: main"
        And its output contains "subtrees exit 0"
        And its output contains "the command shows lib with its address"
        And its output contains "changes in the checkout: 0"
        And its output contains "its settings naming the source: 0"
        And its output contains "known: can start: READY"
        And its output contains "forget exit 0"
        And its output contains "forgotten: subtree lib: no address from: None"
