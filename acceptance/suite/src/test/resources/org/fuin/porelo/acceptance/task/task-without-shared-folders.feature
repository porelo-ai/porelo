# Reads porelo's facts as --json fields: the started task, and the state of the file it handed back.
@slow @long
Feature: What a task is given and hands back needs no folder shared with this machine

    A task finds its certificate authority, its signing program, its instructions, its given files and the
    repositories it reads where they always are, and the file it hands back is there when it has ended. With
    podman they are mounted. Each scenario runs once so and once with a podman that is given no folder at all,
    where Porelo puts them into the running container itself.

    Background:
        Given the suite runs as an unprivileged user
        And the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"

    Scenario Outline: a reading task reads all it is given, can change none of it and hands back its result, <folders>
        Given a project called "reading" of class "guarded" with a file in it
        When a script runs:
            """
            set -eu
            umask 077
            config="${XDG_CONFIG_HOME:-$HOME/.config}/porelo"
            authority="$config/task-ca-certificates.pem"
            if [ -e "$authority" ] || [ -L "$authority" ]; then
                echo "refusing to replace the account's task authority: $authority" >&2
                exit 1
            fi
            mkdir -p "$config"
            fixture=$(mktemp -d "$config/task-folders-test.XXXXXX")
            task=porelo-reading_reader
            installed=0
            cleanup() {
                result=$?
                trap - EXIT HUP INT TERM
                porelo task remove "$task" --force > /dev/null 2>&1 || true
                if [ "$installed" = 1 ]; then rm "$authority"; fi
                rm -rf "$fixture"
                exit "$result"
            }
            trap cleanup EXIT
            trap 'exit 1' HUP INT TERM
            openssl req -x509 -newkey rsa:2048 -nodes -days 1 -subj /CN=TaskFoldersAuthority \
                -addext basicConstraints=critical,CA:TRUE \
                -keyout "$fixture/authority.key" -out "$fixture/authority.pem" 2> "$fixture/openssl.log"
            ln "$fixture/authority.pem" "$authority"
            installed=1
            for one in first second; do
                source=~/reading/.git/$one-source
                rm -rf "$source" && git init -q -b main "$source"
                echo "code of $one" > "$source/code.txt"
                git -C "$source" add code.txt
                git -C "$source" -c user.name=T -c user.email=t@example.com commit -q -m "$one"
            done
            printf '%s\n' 'repositories:' '  first:' "    upstream: \"file://$HOME/reading/.git/first-source\"" \
                '  second:' "    upstream: \"file://$HOME/reading/.git/second-source\"" >> ~/reading/project.yml
            git -C ~/reading add project.yml && git -C ~/reading commit -q -m repositories
            printf 'read me\n' > "$fixture/note.txt"

            timeout 900 porelo <option> task start reader --project reading --all-repositories --agent stub \
                --attach shell --detach --clearance deny --no-screen-given \
                --given note.txt="$fixture/note.txt" --result answer.txt
            echo "folders mounted: $(podman inspect --format '{{range .Mounts}}{{.Destination}}{{"\n"}}{{end}}' "$task" |
                grep -cE '^(/run/porelo|/porelo|/workspace)(/|$)' | sed 's/^[1-9][0-9]*$/some/')"
            cat > "$fixture/look.sh" <<'SH'
            cat /run/porelo/given/note.txt /workspace/first/code.txt /workspace/second/code.txt
            test -s /run/porelo/guide/README.md && echo "instructions are there"
            python3 - <<'PY'
            import ssl
            trusted = ssl.create_default_context(cafile="/etc/ssl/certs/ca-certificates.crt").get_ca_certs()
            print("host authority trusted:", any("TaskFoldersAuthority" in str(each["subject"]) for each in trusted))
            PY
            for each in /porelo/host-ca.pem /run/porelo/given/note.txt /run/porelo/guide/README.md \
                    /workspace/first/code.txt /workspace/second/code.txt; do
                before=$(cksum < "$each")
                { echo changed >> "$each"; } 2> /dev/null && echo "written: $each"
                echo other > /tmp/other
                mv -f /tmp/other "$each" 2> /dev/null && echo "replaced: $each"
                rm -f "$each" 2> /dev/null && echo "removed: $each"
                mv "$(dirname "$each")" /tmp/moved 2> /dev/null && echo "moved: $each"
                { echo more > "$(dirname "$each")/more"; } 2> /dev/null && echo "put beside: $each"
                [ "$(cksum < "$each")" = "$before" ] && echo "as given: $each"
            done
            true
            SH
            podman exec --interactive --user agent "$task" sh < "$fixture/look.sh"
            podman exec --user agent "$task" sh -c 'printf "the answer" > /run/porelo/result/answer.txt'
            porelo task stop "$task" > /dev/null
            porelo task status "$task" --json | python3 -c 'import json, sys
            result = json.load(sys.stdin)["result"]
            print("result after the stop:", result["state"], result["bytes"])'
            """
        Then it exits zero
        And its output contains "folders mounted: <mounted>"
        And its output contains "read me"
        And its output contains "code of first"
        And its output contains "code of second"
        And its output contains "instructions are there"
        And its output contains "host authority trusted: True"
        And its output contains "as given: /porelo/host-ca.pem"
        And its output contains "as given: /run/porelo/given/note.txt"
        And its output contains "as given: /run/porelo/guide/README.md"
        And its output contains "as given: /workspace/first/code.txt"
        And its output contains "as given: /workspace/second/code.txt"
        And its output does not contain "written: "
        And its output does not contain "replaced: "
        And its output does not contain "removed: "
        And its output does not contain "moved: "
        And its output does not contain "put beside: "
        And its output contains "result after the stop: handed 10"

        Examples:
            | folders              | option                              | mounted |
            | its folders mounted  |                                     | some    |
            | with no folder at all | -Dporelo.podman.shares-nothing=true | 0       |

    Scenario Outline: a writing task signs its commit and pushes it, <folders>
        Given a project called "writing" of class "guarded" with a file in it
        When a script runs:
            """
            base=$(mktemp -d)
            kept="${XDG_CONFIG_HOME:-$HOME/.config}/porelo/identity"
            [ ! -e "$kept" ] || mv "$kept" "$base/kept"
            unset SSH_AUTH_SOCK SSH_AGENT_PID
            task=porelo-writing_<task>
            put_back() {
                porelo task remove "$task" --force > /dev/null 2>&1
                rm -rf "$kept"
                [ ! -e "$base/kept" ] || mv "$base/kept" "$kept"
                ssh-agent -k > /dev/null 2>&1
                rm -rf "$base"
            }
            trap put_back EXIT
            ssh-keygen -q -t ed25519 -N '' -C person -f "$base/person"
            eval "$(ssh-agent -a "$base/agent")" > /dev/null
            ssh-add -q "$base/person"
            porelo identity create --login person --name Person --key "$base/person.pub" < /dev/null
            porelo identity renew < /dev/null; echo "renewed: $?"
            timeout 900 porelo <option> task start <task> --project writing --repository writing --agent stub \
                --attach shell --detach --clearance deny < /dev/null 2>&1
            echo "folders mounted: $(podman inspect --format '{{range .Mounts}}{{.Destination}}{{"\n"}}{{end}}' "$task" |
                grep -cE '^(/run/porelo|/porelo|/workspace)(/|$)' | sed 's/^[1-9][0-9]*$/some/')"
            podman exec --user agent "$task" sh -c '
                { echo changed >> /run/porelo/sign; } 2> /dev/null && echo "signing program written"
                rm -f /run/porelo/sign 2> /dev/null && echo "signing program removed"
                mv /run/porelo/sign /tmp/sign 2> /dev/null && echo "signing program moved"
                cd /workspace && echo more >> README.md && git add README.md &&
                git -c user.email=agent@localhost -c user.name=agent commit -qm "acceptance: signed" &&
                echo "signed: $(git cat-file commit HEAD | grep -c "^gpgsig -----BEGIN SSH SIGNATURE-----")" &&
                timeout 30 git push -q porelo HEAD:"$PORELO_TASK_REF"; echo "pushed: $?"'
            """
        Then its output contains "renewed: 0"
        And its output contains "folders mounted: <mounted>"
        And its output contains "signed: 1"
        And its output contains "pushed: 0"
        And its output does not contain "signing program"

        Examples:
            | folders               | option                              | mounted | task   |
            | its folders mounted   |                                     | some    | writer |
            | with no folder at all | -Dporelo.podman.shares-nothing=true | 0       | signer |
