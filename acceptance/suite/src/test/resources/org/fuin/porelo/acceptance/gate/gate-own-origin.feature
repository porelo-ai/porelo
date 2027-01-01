# Reads porelo's printed form: the reviewed commit and the refusals; everything else is asked of git.
@slow
Feature: Work reaches a project's own origin, and nothing else does

    An online project's origin takes a task's commits on the branch made for it, where the task may replace its own commit
    and never a colleague's. A guarded
    project's origin over ssh is written with the person's own key once its work is approved, and the task never holds
    that key.

    Background:
        Given the suite runs as an unprivileged user
        And the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"

    Scenario: an online task replaces its own commit on the branch made for it, and never a colleague's
        Given an online project called "adding" pushing to a repository of its own, whose project file also says:
            """
            # Nothing more.
            """
        When a task is started in "adding" for the "stub" agent and left running
        And a script runs about the task:
            """
            origin=~/adding/.git/upstream.git
            base=$(mktemp -d)
            trap 'rm -rf "$base"' EXIT
            # work <text> [--amend]: the agent's change, committed and pushed to the task's own branch.
            work() {
                podman exec --user agent {task} sh -c 'cd /workspace && echo "$1" > greeting.txt && git add greeting.txt && git -c user.name=agent -c user.email=agent@localhost commit -q ${2:+"$2"} -m "$1" && timeout 60 git push ${2:+--force} -q porelo HEAD:"$PORELO_TASK_REF"' \
                    work "$1" "${2:-}" > "$base/push" 2>&1
            }
            branch=$(porelo task status {task} --json | python3 -I -c 'import json,sys; print(json.load(sys.stdin)["forgeBranch"])')
            at_origin() { git --git-dir "$origin" rev-parse "refs/heads/$branch"; }
            head_of() { podman exec --user agent {task} git -C /workspace rev-parse HEAD; }
            work "Hello"; echo "first push exit $?"
            work "Hello!"; echo "second push exit $?"
            [ "$(at_origin)" = "$(head_of)" ] && echo "both are on the branch"
            own=$(at_origin)
            work "Hello?" --amend; echo "replacing its own commit: exit $?"
            [ "$(at_origin)" = "$(head_of)" ] && [ "$(at_origin)" != "$own" ] && echo "its own commit is replaced"
            git clone -q --branch "$branch" "$origin" "$base/colleague"
            git -C "$base/colleague" -c user.name=Colleague -c user.email=colleague@example.org commit -q --allow-empty -m "a colleague's"
            git -C "$base/colleague" push -q origin "$branch"
            colleagues=$(at_origin)
            work "Hello all"; echo "push over a colleague's commit: exit $?"
            grep -q 'moved at the upstream' "$base/push" && echo "the refusal says that the branch moved"
            work "Hello to all" --amend; echo "the same with force: exit $?"
            [ "$(at_origin)" = "$colleagues" ] && echo "the colleague's commit stands"
            # What a red run needs to be read.
            sed 's/^/last push: /' "$base/push"
            """
        Then its output contains "first push exit 0"
        And its output contains "second push exit 0"
        And its output contains "both are on the branch"
        And its output contains "replacing its own commit: exit 0"
        And its output contains "its own commit is replaced"
        And its output contains "push over a colleague's commit: exit 1"
        And its output contains "the refusal says that the branch moved"
        And its output contains "the same with force: exit 1"
        And its output contains "the colleague's commit stands"

    Scenario: approved work reaches an ssh origin with the person's own key, which the task never holds
        # The origin is this machine itself over ssh, and the key a throwaway one in an ssh agent, allowed into this
        # account only while the scenario runs. The host key is vouched for from the machine's own key file, the way a
        # person compares a fingerprint, never accepted on first use.
        Given a project called "sshorigin" of class "guarded" with a file in it
        When a script runs:
            """
            base=$(mktemp -d)
            mark="porelo-acceptance-$(basename "$base")"
            ssh-keygen -q -t ed25519 -N '' -C "$mark" -f "$base/key"
            # No agent of the machine's own is ever given the key or ended.
            unset SSH_AUTH_SOCK SSH_AGENT_PID
            # Taken back whatever happens below: the key is allowed into this account for this scenario only.
            trap 'porelo task remove porelo-sshorigin_sshwork --force > /dev/null 2>&1; porelo credentials forget acceptance-ssh-origin > /dev/null 2>&1; sed -i "/$mark\$/d" ~/.ssh/authorized_keys; ssh-agent -k > /dev/null 2>&1; rm -rf "$base"' EXIT
            cat "$base/key.pub" >> ~/.ssh/authorized_keys
            eval "$(ssh-agent -s)" > /dev/null && ssh-add -q "$base/key"
            git init -q --bare --initial-branch=main "$base/origin.git"
            git -C ~/sshorigin push -q "$base/origin.git" HEAD:main
            origin="ssh://$USER@127.0.0.1$base/origin.git"
            sed -i "/^  security_class:/a\\  upstream: \"$origin\"" ~/sshorigin/project.yml
            start() { timeout 300 porelo task start "$1" -p sshorigin -r sshorigin --agent stub --attach shell --detach --clearance deny > "$base/$1" 2>&1; }

            sed -i '/^127\.0\.0\.1 /d' "${XDG_STATE_HOME:-$HOME/.local/state}/porelo/known_hosts" 2>/dev/null
            start early; echo "unvouched start exit $?"
            grep -o "nothing was created" "$base/early"
            grep -o "this machine has never met 127.0.0.1" "$base/early"
            podman container exists porelo-sshorigin_early && echo "a container exists" || echo "no container"
            porelo credentials trust-host 127.0.0.1 \
                --fingerprint "$(ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub | awk '{ print $2 }')" > /dev/null

            start sshwork; echo "start exit $?"
            for i in $(seq 1 120); do podman exec --user agent porelo-sshorigin_sshwork git -C /workspace rev-parse HEAD > /dev/null 2>&1 && break; sleep 1; done
            podman exec --user agent porelo-sshorigin_sshwork sh -c 'cd /workspace && echo "done by the agent" >> README.md && git add -A && git -c user.email=agent@localhost -c user.name=agent commit -qm "acceptance: work for an ssh origin" && timeout 30 git push -q porelo HEAD:"$PORELO_TASK_REF"'
            echo "pushed to the gate $?"
            podman exec --user agent porelo-sshorigin_sshwork sh -c 'env | grep -c "^SSH_AUTH_SOCK="' | sed 's/^/agent sockets in the task: /'
            # A line of the private key that holds its secret part, looked for in every file the agent can read.
            sed -n 4p "$base/key" > "$base/secret"
            echo "the search finds the key where it lies: $(grep -rlFf - "$base/key" < "$base/secret" | wc -l)"
            podman exec -i --user agent porelo-sshorigin_sshwork sh -c 'cat > /tmp/looked-for && find / -xdev -type f -readable ! -path "/proc/*" ! -path "/sys/*" ! -path /tmp/looked-for -size -1024k -exec grep -lFf /tmp/looked-for {} + 2>/dev/null | wc -l' < "$base/secret" | sed 's/^/files in the task that hold the key: /'
            reviewed=$(porelo gate review sshwork --project sshorigin | sed -n 's/^reviewed  //p')
            approve() { porelo gate approve sshwork --project sshorigin --branch porelo/sshwork --commit "$reviewed" > "$base/approve" 2>&1; }
            approve; echo "undeclared approve exit $?"
            grep -o "the push was not attempted" "$base/approve"
            git --git-dir="$base/origin.git" show-ref --verify --quiet refs/heads/porelo/sshwork || echo "nothing at the origin yet"
            porelo credentials declare --id acceptance-ssh-origin --instance "git@$origin" --holder PERSON --kind ssh-key \
                --source agent --location "$(ssh-keygen -lf "$base/key.pub" | awk '{ print $2 }')" > /dev/null
            approve; echo "approve exit $?"
            git --git-dir="$base/origin.git" log --format='%s' -1 porelo/sshwork | sed 's/^/arrived: /'
            # What a red run needs to be read.
            sed 's/^/early: /' "$base/early"; sed 's/^/start: /' "$base/sshwork"; sed 's/^/approve: /' "$base/approve"
            """
        Then its output contains "unvouched start exit 69"
        And its output contains "nothing was created"
        And its output contains "this machine has never met 127.0.0.1"
        And its output contains "no container"
        And its output contains "start exit 0"
        And its output contains "pushed to the gate 0"
        And its output contains "agent sockets in the task: 0"
        And its output contains "the search finds the key where it lies: 1"
        And its output contains "files in the task that hold the key: 0"
        And its output contains "undeclared approve exit 70"
        And its output contains "the push was not attempted"
        And its output contains "nothing at the origin yet"
        And its output contains "approve exit 0"
        And its output contains "arrived: acceptance: work for an ssh origin"

    Scenario: an ssh origin that refuses the person's key is said before anything is made, and read once the key is stored
        # An sshd of this scenario's own, run as this account on a high port, admits only a key made here. The account's
        # own keys are not admitted, so what a start offers by default is refused.
        Given a daemon of this scenario's own
        And a project called "refusedkey" of class "guarded" with a file in it
        When a script runs:
            """
            base=$(mktemp -d)
            known="${XDG_STATE_HOME:-$HOME/.local/state}/porelo/known_hosts"
            git init -q --bare --initial-branch=main "$base/origin.git"
            git -C ~/refusedkey push -q "$base/origin.git" HEAD:main
            ssh-keygen -q -t ed25519 -N '' -f "$base/host_key"
            ssh-keygen -q -t ed25519 -N '' -C "porelo-acceptance-refused" -f "$base/key"
            cp "$base/key.pub" "$base/authorized_keys"
            printf 'ListenAddress 127.0.0.1\nHostKey %s/host_key\nPidFile %s/sshd.pid\nUsePAM no\nStrictModes no\nAuthorizedKeysFile %s/authorized_keys\n' \
                "$base" "$base" "$base" > "$base/sshd_config"
            # Taken back whatever happens below, with what the sshd said, which a red run then keeps.
            trap 'sed "s/^/its sshd: /" "$base"/sshd.log*; kill "$(cat "$base/sshd.pid" 2>/dev/null)" 2>/dev/null
                porelo credentials forget acceptance-refused-key > /dev/null 2>&1; sed -i "/^\[127\.0\.0\.1\]:$port /d" "$known" 2>/dev/null; rm -rf "$base"' EXIT
            # sshd exits 0 before it binds and writes its pid once it listens, so a port another program holds is told by
            # its log, and the next is tried. All lie below the ports the system gives out by itself.
            for try in $(seq 1 10); do
                port=$(( 20000 + RANDOM % 12000 ))
                /usr/sbin/sshd -f "$base/sshd_config" -p "$port" -E "$base/sshd.log" || break
                for i in $(seq 1 100); do [ -s "$base/sshd.pid" ] || grep -q "^Cannot bind" "$base/sshd.log" && break; sleep 0.1; done
                [ ! -s "$base/sshd.pid" ] || break
                mv "$base/sshd.log" "$base/sshd.log.$try"
            done
            porelo credentials trust-host "127.0.0.1:$port" \
                --fingerprint "$(ssh-keygen -lf "$base/host_key.pub" | awk '{ print $2 }')" > /dev/null
            origin="ssh://$USER@127.0.0.1:$port$base/origin.git"
            sed -i "/^  security_class:/a\\  upstream: \"$origin\"" ~/refusedkey/project.yml
            can_start() {
                ask_daemon 60 TaskControl/CanStart '{"project":"refusedkey","agent":"stub","repository":"refusedkey"}' 2>/dev/null | grep -oE '"outcome":"[A-Z_]+"'
            }
            can_start | sed 's/^/before storing: /'
            timeout 300 porelo task start early -p refusedkey -r refusedkey --agent stub --attach shell --detach --clearance deny \
                > "$base/early" 2>&1; echo "refused start exit $?"
            grep -o "refused this machine" "$base/early"
            grep -o "nothing was created" "$base/early"
            podman container exists porelo-refusedkey_early && echo "a container exists" || echo "no container"
            porelo credentials declare --id acceptance-refused-key --instance "git@$origin" --holder PERSON --kind ssh-key < "$base/key" > /dev/null 2>&1
            porelo credentials check "$origin" > /dev/null 2>&1; echo "check after storing exit $?"
            can_start | sed 's/^/after storing: /'
            sed 's/^/early: /' "$base/early"
            """
        Then its output contains 'before storing: "outcome":"UPSTREAM_KEY_REFUSED"'
        And its output contains "refused start exit 69"
        And its output contains "refused this machine"
        And its output contains "nothing was created"
        And its output contains "no container"
        And its output contains "check after storing exit 0"
        And its output contains 'after storing: "outcome":"READY"'
