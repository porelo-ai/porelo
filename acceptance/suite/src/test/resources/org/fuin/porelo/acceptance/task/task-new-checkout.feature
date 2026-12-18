# Reads porelo's printed form: the start's refusal and the approval's lines.
@slow
Feature: A task starts in a checkout Porelo makes of the repositories it names

    The checkout is nobody else's repository: an approval gives each changed directory to its source and sends the
    checkout itself nowhere. A start that fails leaves neither the checkout nor a word of it.

    Background:
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a daemon of this scenario's own
        And the scenario's vault is open to its daemon
        And a script runs:
            """
            cat > ~/.porelo-acceptance-new-checkout.sh <<'SH'
            base=$(mktemp -d)
            name="made$(basename "$base" | tr 'A-Z' 'a-z' | tr -dc 'a-z0-9')"
            made="$base/$name"
            records="${XDG_CONFIG_HOME:-$HOME/.config}/porelo ${XDG_DATA_HOME:-$HOME/.local/share}/porelo"
            finished() {
                porelo task remove porelo-default_probe --force > /dev/null 2>&1
                porelo project default remove "$name" > /dev/null 2>&1
                rm -rf -- "${XDG_DATA_HOME:-$HOME/.local/share}/porelo/mirrors/default/$name.git" "$base"
                rm -f -- ~/.porelo-acceptance-new-checkout.sh
            }
            trap finished EXIT
            # source_repository <name> <file>: a bare repository whose main holds the file
            source_repository() {
                git init -q --bare --initial-branch=main "$base/$1.git"
                git init -q --initial-branch=main "$base/$1-work"
                git -C "$base/$1-work" config user.name "Source Person"
                git -C "$base/$1-work" config user.email source-person@example.org
                echo "a line of $2" > "$base/$1-work/$2"
                git -C "$base/$1-work" add -- "$2"
                git -C "$base/$1-work" commit -q -m "source-subject-$1"
                git -C "$base/$1-work" push -q "$base/$1.git" HEAD:main
            }
            start() {
                timeout 600 porelo task start probe --agent stub --detach --clearance deny --checkout "$made" "$@" > "$base/start.log" 2>&1
                echo "start exit $?"
            }
            # written <word>: in how many of Porelo's records below the account's folders it stands
            written() { grep -rlF -- "$1" $records 2>/dev/null | wc -l; }
            SH
            """
        And it exits zero

    Scenario: two repositories become one checkout, and an approval gives each its own directory
        When a script runs:
            """
            . ~/.porelo-acceptance-new-checkout.sh
            set -e
            source_repository one LIBRARY.md
            source_repository two MANUAL.md
            set +e
            start --source "$base/one.git" --source "$base/two.git@main=docs"
            cat "$made/one/LIBRARY.md" "$made/docs/MANUAL.md"
            echo "remotes: $(git -C "$made" remote | wc -l)"
            echo "files of its git that name a source: $(grep -rlF "$base/one.git" "$made/.git" | wc -l)"
            git clone -q "$base/one.git" "$base/control"
            test "$(grep -rlF "$base/one.git" "$base/control/.git" | wc -l)" -ge 1 && echo "the same search finds it in a clone"
            echo "source lines in its history: $(git -C "$made" log --format='%an %ae %B' | grep -c -i 'source-subject\|source.person')"
            before=$(git -C "$made" for-each-ref)
            for i in $(seq 1 120); do podman exec --user agent porelo-default_probe git -C /workspace rev-parse HEAD > /dev/null 2>&1 && break; sleep 1; done
            podman exec --user agent porelo-default_probe sh -c 'cd /workspace && echo more >> one/LIBRARY.md && echo note > notes.txt && git add one/LIBRARY.md notes.txt && git -c user.email=agent@localhost -c user.name=agent commit -qm "acceptance: work in two places" && timeout 30 git push -q porelo HEAD:"$PORELO_TASK_REF"'
            echo "push exit $?"
            reviewed=$(porelo gate review probe --project default --repository "$name" | sed -n 's/^reviewed  //p')
            porelo gate approve probe --project default --repository "$name" --commit "$reviewed"
            echo "approve exit $?"
            git --git-dir="$base/one.git" show porelo/probe:LIBRARY.md | tail -1 | sed 's/^/released: /'
            echo "files in the released branch: $(git --git-dir="$base/one.git" ls-tree -r --name-only porelo/probe | tr '\n' ' ')"
            git --git-dir="$base/two.git" rev-parse -q --verify porelo/probe > /dev/null || echo "the unchanged source got no branch"
            test "$before" = "$(git -C "$made" for-each-ref)" && echo "the checkout got nothing"
            true
            """
        Then it exits zero
        And its output contains "start exit 0"
        And its output contains "a line of LIBRARY.md"
        And its output contains "a line of MANUAL.md"
        And its output contains "remotes: 0"
        And its output contains "files of its git that name a source: 0"
        And its output contains "the same search finds it in a clone"
        And its output contains "source lines in its history: 0"
        And its output contains "push exit 0"
        And its output contains "left out  notes.txt"
        And its output contains "approve exit 0"
        And its output contains "released: more"
        And its output contains "files in the released branch: LIBRARY.md"
        And its output contains "the unchanged source got no branch"
        And its output contains "the checkout got nothing"

    @pr-review
    Scenario: repositories chosen from what the person's forge lists become a checkout in the place for checkouts
        Given the stub git forge serves pull requests to the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        And at the stub forge the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is the token of "porelo-reviewer"
        And the credentials hold the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "stub-forge-review" for the instance "stub-forge@{forge}/" of kind "token"
        And the credentials hold the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "stub-forge-git" for the instance "git@{forge}/" of kind "token"
        When a script runs:
            """
            . ~/.porelo-acceptance-new-checkout.sh
            forge=~/porelo-stub-git-forge
            origin="$(cat "$forge/origin")"
            made=~/porelo-checkouts/"$name"
            trap 'finished; rm -rf -- ~/porelo-checkouts/"$name"; rmdir ~/porelo-checkouts 2>/dev/null' EXIT
            set -e
            source_repository one LIBRARY.md
            source_repository two MANUAL.md
            source_repository three NOTES.md
            git -C "$base/two-work" push -q "$base/two.git" HEAD:next
            mkdir -p "$forge/served/shop"
            for each in one two three; do ln -s "$base/$each.git" "$forge/served/shop/$each"; done
            # What the forge lists, in pages of one row. The daemon keeps what an adapter described until its file changes.
            python3 -I - "$origin" <<'EOF'
            import json, os, pathlib, sys
            data = os.environ.get("XDG_DATA_HOME") or os.path.expanduser("~/.local/share")
            answers = pathlib.Path(data, "porelo/adapters/stub-forge/answers.json")
            said = json.loads(answers.read_text())
            said["gitAddresses"] = [sys.argv[1] + "/"]
            said.setdefault("directory", {}).update(reachablePage=1, reachable=[
                {"fullName": "shop/" + each, "https": sys.argv[1] + "/shop/" + each, "defaultBranch": "main", "private": True, "push": True}
                for each in ("one", "two", "three")])
            answers.write_text(json.dumps(said))
            (answers.parent / "adapter").touch()
            EOF
            set +e
            # asked <method> <parameters>: the daemon's answer, as a window gets it
            asked() {
                printf '{"method":"org.fuin.porelo.Tasks1.%s","parameters":%s}\0' "$1" "$2" | timeout 120 porelo daemon connect | tr '\0' '\n' | head -1
            }
            asked ForgeRepositories "{\"instance\":\"$origin/\"}" > "$base/listed.json"
            python3 -I - "$base/listed.json" <<'EOF'
            import json, sys
            reply = json.load(open(sys.argv[1]))
            answer = reply["parameters"]
            print("listed:", reply.get("error") or " ".join(sorted(r["fullName"] for r in answer["repositories"])))
            print("refused:", len(answer.get("refused", [])), [r["reason"] for r in answer.get("refused", [])])
            EOF
            # address <full name>: what the listing gives a start
            address() { python3 -I -c 'import json, sys; print(next(r["https"] for r in json.load(open(sys.argv[1]))["parameters"]["repositories"] if r["fullName"] == sys.argv[2]))' "$base/listed.json" "$1"; }
            one=$(address shop/one)
            two=$(address shop/two)
            asked RepositoryBranches "{\"address\":\"$two\"}" \
                | python3 -I -c 'import json, sys; print("branches of two:", " ".join(sorted(b["name"] for b in json.load(sys.stdin)["parameters"]["branches"])))'
            timeout 600 porelo task start probe --agent stub --detach --clearance deny --checkout "$name" --source "$one" --source "$two@next=docs" > "$base/start.log" 2>&1
            echo "start exit $?"
            tail -5 "$base/start.log"
            cat "$made/one/LIBRARY.md" "$made/docs/MANUAL.md"
            test -e "$made/three" || echo "what was not chosen is not there"
            porelo task list --json | python3 -I -c 'import json, sys; print("project:", *[t["project"] for t in json.load(sys.stdin)["tasks"] if t["task"] == "probe"])'
            for i in $(seq 1 120); do podman exec --user agent porelo-default_probe git -C /workspace rev-parse HEAD > /dev/null 2>&1 && break; sleep 1; done
            podman exec --user agent porelo-default_probe sh -c 'cd /workspace && echo more >> one/LIBRARY.md && git add one/LIBRARY.md && git -c user.email=agent@localhost -c user.name=agent commit -qm "acceptance: work in one" && timeout 30 git push -q porelo HEAD:"$PORELO_TASK_REF"'
            echo "push exit $?"
            reviewed=$(porelo gate review probe --project default --repository "$name" | sed -n 's/^reviewed  //p')
            porelo gate approve probe --project default --repository "$name" --commit "$reviewed"
            echo "approve exit $?"
            git --git-dir="$base/one.git" show porelo/probe:LIBRARY.md | tail -1 | sed 's/^/released: /'
            for each in two three; do git --git-dir="$base/$each.git" rev-parse -q --verify porelo/probe > /dev/null || echo "no branch in $each"; done
            rm -f -- "$forge/served/shop/one" "$forge/served/shop/two" "$forge/served/shop/three"
            true
            """
        Then it exits zero
        And its output contains "listed: shop/one shop/three shop/two"
        And its output contains "refused: 0"
        And its output contains "branches of two: main next"
        And its output contains "start exit 0"
        And its output contains "a line of LIBRARY.md"
        And its output contains "a line of MANUAL.md"
        And its output contains "what was not chosen is not there"
        And its output contains "project: default"
        And its output contains "push exit 0"
        And its output contains "approve exit 0"
        And its output contains "released: more"
        And its output contains "no branch in two"
        And its output contains "no branch in three"
        And its output does not contain the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"

    @pr-review
    Scenario: two credentials for two parts of one forge list the repositories of both
        Given the stub git forge serves pull requests to the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        And at the stub forge the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is the token of "porelo-reviewer"
        And the credentials hold the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "of-shop" for the instance "stub-forge@{forge}/shop/" of kind "token"
        When a script runs:
            """
            . ~/.porelo-acceptance-new-checkout.sh
            forge=~/porelo-stub-git-forge
            origin="$(cat "$forge/origin")"
            set -e
            source_repository one LIBRARY.md
            mkdir -p "$forge/served/shop"
            ln -s "$base/one.git" "$forge/served/shop/one"
            trap 'finished; rm -f -- "$forge/served/shop/one"' EXIT
            # The forge shows each token the repositories of one owner, as a token of one organization does.
            cat > "$base/shows.py" <<'EOF'
            import hashlib, json, os, pathlib, sys
            origin, honored = sys.argv[1], sys.argv[2]
            data = os.environ.get("XDG_DATA_HOME") or os.path.expanduser("~/.local/share")
            answers = pathlib.Path(data, "porelo/adapters/stub-forge/answers.json")
            said = json.loads(answers.read_text())
            said["gitAddresses"] = [origin + "/"]
            other = "sha256:" + hashlib.sha256(b"a-token-for-the-acceptance-run").hexdigest()
            first = next(each for each in said["accounts"] if each != other)
            said["accounts"][other] = said["accounts"][first]
            row = lambda name: {"fullName": name, "https": origin + "/" + name, "defaultBranch": "main", "private": True, "push": True}
            shown = {first: [row("shop/one")], other: [row("club/two"), row("shop/one")]}
            if honored != "both":
                del shown[other]
            said.setdefault("directory", {})["reachableOf"] = shown
            answers.write_text(json.dumps(said))
            (answers.parent / "adapter").touch()
            EOF
            python3 -I "$base/shows.py" "$origin" both
            printf 'a-token-for-the-acceptance-run' | porelo credentials declare --id of-club --instance "stub-forge@$origin/club/" --holder PERSON --kind token > "$base/declared.log" 2>&1 || cat "$base/declared.log"
            set +e
            # asked <method> <parameters>: the daemon's answer, as a window gets it
            asked() {
                printf '{"method":"org.fuin.porelo.Tasks1.%s","parameters":%s}\0' "$1" "$2" | timeout 120 porelo daemon connect | tr '\0' '\n' | head -1
            }
            cat > "$base/said.py" <<'EOF'
            import json, sys
            reply = json.load(sys.stdin)
            answer = reply["parameters"]
            print(sys.argv[1] + " listed:", reply.get("error") or " ".join(sorted(r["fullName"] for r in answer["repositories"])) + ".")
            print(sys.argv[1] + " refused:", *[r["reason"] + " " + r["detail"] for r in answer.get("refused", [])], ".")
            EOF
            asked ForgeRepositories "{\"instance\":\"$origin/\"}" | python3 -I "$base/said.py" both
            asked RepositoryBranches "{\"address\":\"$origin/shop/one\"}" \
                | python3 -I -c 'import json, sys; print("branches:", " ".join(b["name"] for b in json.load(sys.stdin)["parameters"].get("branches", [])))'
            python3 -I "$base/shows.py" "$origin" one
            asked ForgeRepositories "{\"instance\":\"$origin/\"}" | python3 -I "$base/said.py" one
            true
            """
        Then it exits zero
        And its output contains "both listed: club/two shop/one."
        And its output contains "both refused: ."
        And its output contains "branches: main"
        And its output contains "one listed: shop/one."
        And its output contains "one refused: credential-refused credential of-club for club"
        And its output does not contain "a-token-for-the-acceptance-run"
        And its output does not contain the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"

    Scenario: a second repository that cannot be added leaves no checkout and no record
        When a script runs:
            """
            . ~/.porelo-acceptance-new-checkout.sh
            set -e
            source_repository one LIBRARY.md
            source_repository two MANUAL.md
            git -C "$base/two-work" -c protocol.file.allow=always submodule --quiet add "$base/one.git" deep
            git -C "$base/two-work" commit -q -m "a submodule"
            git -C "$base/two-work" push -q "$base/two.git" HEAD:main
            ls -A "$base" | sort > ~/.porelo-acceptance-before
            set +e
            start --source "$base/one.git" --source "$base/two.git"
            grep -q "'two'" "$base/start.log" && echo "the refusal names the repository"
            rm -f "$base/start.log"
            ls -A "$base" | sort | diff ~/.porelo-acceptance-before - > /dev/null && echo "the folder is as it was"
            rm -f ~/.porelo-acceptance-before
            echo "records that name it: $(written "$name")"
            podman container exists porelo-default_probe || echo "no container was made"
            git -C "$base/two-work" reset -q --hard HEAD~1
            git -C "$base/two-work" push -q --force "$base/two.git" HEAD:main
            start --source "$base/one.git" --source "$base/two.git"
            test "$(written "$name")" -ge 1 && echo "a start that went on is recorded"
            true
            """
        Then it exits zero
        And its output contains "start exit 65"
        And its output contains "the refusal names the repository"
        And its output contains "the folder is as it was"
        And its output contains "records that name it: 0"
        And its output contains "no container was made"
        And its output contains "start exit 0"
        And its output contains "a start that went on is recorded"

    Scenario: a checkout that cannot be made where it is asked refuses the start
        When a script runs:
            """
            . ~/.porelo-acceptance-new-checkout.sh
            set -e
            source_repository one LIBRARY.md
            mkdir "$made"
            echo mine > "$made/kept"
            set +e
            start --source "$base/one.git"
            cat "$made/kept"
            porelo task start probe --agent stub --detach --source "$base/one.git" --checkout "$made" --read-only > /dev/null 2>&1
            echo "beside read-only: exit $?"
            true
            """
        Then it exits zero
        And its output contains "start exit 64"
        And its output contains "mine"
        And its output contains "beside read-only: exit 64"
