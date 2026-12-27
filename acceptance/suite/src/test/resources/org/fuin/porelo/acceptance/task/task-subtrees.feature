# Reads porelo's printed form: the start's lines and its refusal; the subtrees' facts are the daemon's own fields.
@slow @long
Feature: A task works on the repositories its checkout holds as squashed subtrees

    Each source is a directory of the checkout, added with git subtree and --squash, so nothing of its history but one
    tree reaches the task. Approved work of a start in a checkout comes back into it, so that start asks no source for an
    address or the right to push. A start in a named project sends each directory's work to its source: it finds the
    sources in the repository's history, says where each comes from, and refuses before anything is made where one cannot
    take part. The sources here are bare repositories on the machine; the one whose right to push can be asked is served
    by the stub git forge.

    The release of a task's work to its sources, and each source's build with a red one fixed by a second push, are
    added to the first scenario, where the task stands with both sources.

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
                printf '%s\n' 'project:' "  name: \"$repo\"" '  security_class: "guarded"' "  upstream: \"$app\"" \
                    'image:' '  from: "ubuntu:24.04"' > "$folder/project.yml"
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
            declare -f ask_daemon >> ~/.porelo-acceptance-subtrees.sh
            """
        And it exits zero

    Scenario: a start in a project names two squashed subtrees beside the gate, and the task's workspace holds their files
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

    Scenario: a start in a checkout asks nothing of its two subtrees, though one has no address
        # The start in a project is refused over the same two directories, which shows that the checkout alone lets it.
        When a script runs:
            """
            . ~/.porelo-acceptance-subtrees.sh
            set -e
            source_repository one LIBRARY.md
            source_repository two MANUAL.md
            checkout
            subtree lib one --squash
            added docs two --squash
            git -C "$app" remote remove docs
            set +e
            start
            lines_about_subtrees
            echo "lines naming a source: $(grep -c -F -e "$base/one.git" -e "$base/two.git" "$base/start.log")"
            can_start another
            subtrees
            for i in $(seq 1 120); do podman exec --user agent "$task" git -C /workspace rev-parse HEAD > /dev/null 2>&1 && break; sleep 1; done
            podman exec --user agent "$task" cat /workspace/README.md /workspace/lib/LIBRARY.md /workspace/docs/MANUAL.md
            porelo task remove "$task" --force > /dev/null 2>&1
            in_project
            start | sed 's/^/in a project: /'
            can_start probe | sed 's/^/in a project: /'
            true
            """
        Then it exits zero
        And its output has a line matching "start exit 0"
        And its output contains "lines about subtrees: 0"
        And its output contains "lines naming a source: 0"
        And its output contains "can start: READY"
        And its output contains "sources checked: 0"
        And its output contains "subtree lib: one.git from: kept"
        And its output contains "subtree docs: no address from: None"
        And its output contains "a line of README.md"
        And its output contains "a line of LIBRARY.md"
        And its output contains "a line of MANUAL.md"
        And its output contains "in a project: start exit 65"
        And its output contains "in a project: sources checked: 2"
        And its output contains "in a project: source docs: ADDRESS_UNKNOWN"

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

    Scenario: a start says which source moved, and pulls it first only for a person who says yes
        When a script runs:
            """
            . ~/.porelo-acceptance-subtrees.sh
            set -e
            source_repository one LIBRARY.md
            source_repository two MANUAL.md
            checkout
            subtree lib one --squash
            subtree docs two --squash
            committed "$base/one-work" NEWS.md source-subject-moved
            git -C "$base/one-work" push -q "$base/one.git" HEAD:main
            set +e
            # at_terminal <answer>: the same start at a terminal, answering its question about the sources
            at_terminal() {
                (cd "$app" && python3 -I - "$1" <<'EOF'
            import os, pty, select, sys, time
            command = ["porelo", "task", "start", "probe", "--agent", "stub", "--detach", "--clearance", "deny"]
            child, terminal = pty.fork()
            if child == 0:
                os.execvp(command[0], command)
            seen, answered, end = b"", False, time.monotonic() + 600
            while time.monotonic() < end:
                if select.select([terminal], [], [], 1)[0]:
                    try:
                        part = os.read(terminal, 65536)
                    except OSError:
                        break
                    if not part:
                        break
                    seen += part
                    if not answered and b"[y/N]" in seen:
                        os.write(terminal, sys.argv[1].encode() + b"\n")
                        answered = True
            else:
                os.kill(child, 15)
            print(seen.decode(errors="replace").replace("\r", ""))
            print("questions:", seen.count(b"Pull first"))
            print("start exit", os.waitstatus_to_exitcode(os.waitpid(child, 0)[1]))
            EOF
                )
            }
            # got: whether the task's workspace holds what moved
            got() {
                for i in $(seq 1 60); do podman exec --user agent porelo-default_probe test -f /workspace/lib/LIBRARY.md 2>/dev/null && break; sleep 1; done
                podman exec --user agent porelo-default_probe test -f /workspace/lib/NEWS.md && echo "the task has the news" || echo "the task has no news"
                echo "merges in the checkout: $(git -C "$app" log --format=%B | grep -c -x "git-subtree-dir: lib")"
                porelo task remove porelo-default_probe --force > /dev/null 2>&1
            }
            { start; cat "$base/start.log"; got; } | sed 's/^/script: /'
            { at_terminal n; got; } | sed 's/^/no: /'
            { at_terminal y; got; } | sed 's/^/yes: /'
            { start; grep -c "newer commits" "$base/start.log" | sed 's/^/lines about newer commits: /'; } | sed 's/^/after: /'
            true
            """
        Then it exits zero
        And its output contains "script: start exit 0"
        And its output contains "script: porelo: 'lib': its source has newer commits than this checkout; to start with them run porelo task subtrees pull"
        And its output contains "script: the task has no news"
        And its output contains "script: merges in the checkout: 1"
        And its output contains "no: questions: 1"
        And its output contains "no: start exit 0"
        And its output contains "no: the task has no news"
        And its output contains "no: merges in the checkout: 1"
        And its output contains "yes: questions: 1"
        And its output contains "yes: pulled     lib"
        And its output contains "yes: start exit 0"
        And its output contains "yes: the task has the news"
        And its output contains "yes: merges in the checkout: 2"
        And its output contains "after: start exit 0"
        And its output contains "after: lines about newer commits: 0"

    Scenario: a moved source is pulled, and no subject or author of its commits reaches the checkout's history
        When a script runs:
            """
            . ~/.porelo-acceptance-subtrees.sh
            set -e
            source_repository one LIBRARY.md
            checkout
            subtree lib one --squash
            committed "$base/one-work" NEWS.md source-subject-moved
            git -C "$base/one-work" push -q "$base/one.git" HEAD:main
            moved=$(git -C "$base/one-work" rev-parse HEAD)
            set +e
            subtrees | sed 's/^/before: /'
            cd "$app"
            porelo task subtrees pull lib > "$base/pull.log" 2>&1
            echo "pull exit $?"
            subtrees | sed 's/^/after: /'
            cat lib/LIBRARY.md lib/NEWS.md
            echo "changes in the checkout: $(git status --porcelain | wc -l)"
            searched() { git "$@" log --format='%an %ae %cn %ce %B' | grep -c -i 'source-subject\|source.person'; }
            # The same search finds both commits where they are the source's own.
            test "$(searched --git-dir="$base/one.git")" -ge 2 && echo "the search finds the source's commits"
            echo "source lines in the checkout: $(searched -C "$app")"
            git log --format=%B | grep -q -x "git-subtree-split: $moved" && echo "the pull names the source's commit"
            cd "$HOME"
            """
        Then it exits zero
        And its output contains "before: subtree lib: one.git from: kept branch: main squashed: True moved: True"
        And its output contains "pull exit 0"
        And its output contains "after: subtree lib: one.git from: kept branch: main squashed: True moved: False"
        And its output contains "a line of LIBRARY.md"
        And its output contains "a line of NEWS.md"
        And its output contains "changes in the checkout: 0"
        And its output contains "the search finds the source's commits"
        And its output contains "source lines in the checkout: 0"
        And its output contains "the pull names the source's commit"
