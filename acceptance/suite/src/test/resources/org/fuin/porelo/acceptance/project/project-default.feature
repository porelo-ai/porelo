# Reads porelo's printed form: the start's notices; the task's row of porelo task list --json and the entries of porelo project default list --json are fields.
@slow
Feature: Work starts without a project, in the project every machine has

    A task started in a checked-out repository with no project named goes into 'default', whose settings are
    Porelo's; nothing about it can be widened, and the name is reserved for the built-in project.

    # Standard runtime only: its tasks are in the built-in project, whose file names no runtime.
    @standard-runtime
    Scenario: a task starts in a checkout with no project named, and 'default' cannot be given more
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        When a script runs:
            """
            base=$(mktemp -d)
            repo="dflt$(basename "$base" | tr 'A-Z' 'a-z' | tr -dc 'a-z0-9')"
            git init -q --bare --initial-branch=main "$base/$repo.git"
            git init -q --initial-branch=main "$base/seed"
            git -C "$base/seed" -c user.name=T -c user.email=t@example.org commit -q --allow-empty -m 'first'
            git -C "$base/seed" push -q "$base/$repo.git" HEAD:main
            git clone -q "$base/$repo.git" "$base/$repo"
            cd "$base/$repo"
            timeout 300 porelo task start probe --agent stub --detach --clearance deny > "$base/start" 2>&1
            echo "start exit $?"
            grep -o "added to 'default' as '$repo'" "$base/start"
            porelo project default list --json | python3 -c 'import json,sys; print(sum(1 for e in json.load(sys.stdin) if e["name"] == sys.argv[1]))' "$repo" | sed 's/^/listed in default: /'
            porelo task list --json | python3 -c 'import json,sys; print(sum(1 for t in json.load(sys.stdin)["tasks"] if t["task"] == "probe" and t["project"] == "default"))' | sed 's/^/a task in default: /'
            porelo shield egress --project default --add-domain example.org 2>&1 | grep -o "a project repository is the way"
            porelo project remove default 2>&1 | grep -o "is always there and is never removed"
            porelo task remove porelo-default_probe --force > /dev/null 2>&1
            porelo project default remove "$repo"
            porelo project default list --json | python3 -c 'import json,sys; print(sum(1 for e in json.load(sys.stdin) if e["name"] == sys.argv[1]))' "$repo" | sed 's/^/still listed: /'
            """
        Then its output contains "start exit 0"
        And its output contains "added to 'default' as 'dflt"
        And its output contains "listed in default: 1"
        And its output contains "a task in default: 1"
        And its output contains "a project repository is the way"
        And its output contains "is always there and is never removed"
        And its output contains "still listed: 0"

    # Standard runtime only: its tasks are in the built-in project, whose file names no runtime.
    @standard-runtime
    Scenario: a checkout whose origin a project names, and which holds a project.yml, starts in 'default' and gets its work back
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a project called "claimant" of class "guarded" with a file in it
        When a script runs:
            """
            base=$(mktemp -d)
            repo="own$(basename "$base" | tr 'A-Z' 'a-z' | tr -dc 'a-z0-9')"
            trap 'porelo task remove porelo-default_ownwork --force > /dev/null 2>&1; porelo task remove porelo-default_ownnext --force > /dev/null 2>&1; porelo project default remove "$repo" > /dev/null 2>&1; rm -rf "$base"' EXIT
            origin="file://$HOME/claimant/.git/upstream.git"
            git init -q --bare -b main ~/claimant/.git/upstream.git
            sed -i "/^project:/a\  upstream: \"$origin\"" ~/claimant/project.yml
            git -C ~/claimant commit -qam "name the upstream"
            git -C ~/claimant push -q "$origin" HEAD:main
            git clone -q "$origin" "$base/$repo"
            cd "$base/$repo"
            git config user.name T && git config user.email t@example.org
            printf 'project:\n  name: beside\n  security_class: guarded\nimage:\n  from: ubuntu:24.04\nrepositories:\n  beside:\n    upstream: "%s"\n' "$origin" > project.yml
            timeout 300 porelo task start ownwork --agent stub --attach shell --detach --clearance deny --no-input > "$base/start" 2>&1
            echo "start exit $?"
            grep -c 'project.yml' "$base/start" | sed 's/^/lines about a project.yml: /'
            porelo task list --json | python3 -c 'import json,sys; print(sum(1 for t in json.load(sys.stdin)["tasks"] if t["task"] == "ownwork" and t["project"] == "default"))' | sed 's/^/a task in default: /'
            podman exec --user agent porelo-default_ownwork sh -c 'cd /workspace && echo "done by the agent" >> README.md && git add -A && git -c user.email=agent@localhost -c user.name=agent commit -qm "acceptance: work of a checkout" && timeout 30 git push -q porelo HEAD:"$PORELO_TASK_REF"'
            reviewed=$(porelo gate review ownwork --project default --repository "$repo" | sed -n 's/^reviewed  //p')
            test -n "$reviewed" || exit 1
            git switch -q -c porelo/ownwork
            porelo gate approve ownwork --project default --repository "$repo" --commit "$reviewed" > "$base/refused" 2>&1; echo "onto the branch checked out: exit $?"
            grep -o "porelo/ownwork is checked out" "$base/refused"
            git switch -q main && git branch -q -D porelo/ownwork
            porelo gate approve ownwork --project default --repository "$repo" --commit "$reviewed"; echo "approve exit $?"
            git log --format='%s' -1 porelo/ownwork | sed 's/^/in the checkout: /'
            git --git-dir ~/claimant/.git/upstream.git for-each-ref --format='%(refname:short)' | sed 's/^/at the origin: /'
            git switch -q porelo/ownwork
            timeout 300 porelo task start ownnext --agent stub --attach shell --detach --clearance deny --no-input > "$base/next" 2>&1; echo "from the task's branch: exit $?"
            [ "$(podman exec --user agent porelo-default_ownnext git -C /workspace rev-parse HEAD)" = "$(git rev-parse porelo/ownwork)" ] && echo "it starts at the commit checked out"
            podman exec --user agent porelo-default_ownnext tail -1 /workspace/README.md | sed 's/^/the next task holds: /'
            """
        Then its output contains "start exit 0"
        And its output contains "lines about a project.yml: 0"
        And its output contains "a task in default: 1"
        And its output contains "onto the branch checked out: exit 70"
        And its output contains "porelo/ownwork is checked out"
        And its output contains "approve exit 0"
        And its output contains "in the checkout: acceptance: work of a checkout"
        And its output contains "at the origin: main"
        And its output does not contain "at the origin: porelo/ownwork"
        And its output contains "from the task's branch: exit 0"
        And its output contains "it starts at the commit checked out"
        And its output contains "the next task holds: done by the agent"

    # Standard runtime only: its tasks are in the built-in project, whose file names no runtime.
    @standard-runtime @first-start-answers
    Scenario: a repository removed from 'default' leaves no allowance behind for one added later under its name
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a script runs:
            """
            set -eu
            base=~/default-forget-probe
            rm -rf "$base"
            mkdir -p "$base"
            git init -q --bare --initial-branch=main "$base/shop.git"
            git init -q --initial-branch=main "$base/seed"
            git -C "$base/seed" -c user.name=T -c user.email=t@example.org commit -q --allow-empty -m 'first'
            git -C "$base/seed" push -q "$base/shop.git" HEAD:main
            git clone -q "$base/shop.git" "$base/shop"
            cat > "${XDG_DATA_HOME:-$HOME/.local/share}/porelo/adapters/stub-ecosystem/answers.json" <<'JSON'
            {"detect":{"findings":[
              {"part":"RULES","key":"host.nexus.forget.example","value":"yes","file":"pom.xml","line":2,"origin":"CHECKOUT","unknown":false,"note":""}
            ],"unplaced":[]}}
            JSON
            """
        Then it exits zero
        Given a terminal on the machine
        When I run "cd ~/default-forget-probe/shop && porelo task start probe --agent stub --detach --clearance deny --notes; echo start-ended-$?"
        Then the terminal shows "[y/N]"
        When I type "y"
        Then the terminal shows "'default'"
        # The start goes on probing its network block; the task is removed once it ended.
        And within 300 seconds the terminal shows "start-ended-"
        When a script runs:
            """
            cd ~/default-forget-probe/shop
            porelo task start second --agent stub --no-input --dry-run > "$HOME/default-forget-probe/before.out" 2>&1 || true
            grep -c 'not allowed on this machine yet' "$HOME/default-forget-probe/before.out" | sed 's/^/asked before removal: /'
            porelo task remove porelo-default_probe --force > /dev/null 2>&1
            porelo project default remove shop
            ls "${XDG_STATE_HOME:-$HOME/.local/state}/porelo/default/allowed/" 2>/dev/null | grep -c '^shop.json$' | sed 's/^/allowance left: /'
            """
        Then its output contains "asked before removal: 0"
        And its output contains "allowance left: 0"
        When a script runs:
            """
            rm -rf ~/default-forget-probe
            """
        Then it exits zero

    # Standard runtime only: its tasks are in the built-in project, whose file names no runtime.
    @standard-runtime
    Scenario: approved work in 'default' reaches an ssh origin with the developer's own key, which the task never holds
        # The developer's key is a throwaway one in an ssh agent, allowed into this account only while the scenario
        # runs; the origin is this machine itself over ssh. Its host key is vouched for from the machine's own key
        # file, the way a person compares a fingerprint, never accepted on first use. The repository's source is the
        # origin, added to 'default' by its address: a task started from a checkout takes the checkout as its source,
        # and its approved work lands there, never at the origin.
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        When a script runs:
            """
            base=$(mktemp -d)
            repo="dssh$(basename "$base" | tr 'A-Z' 'a-z' | tr -dc 'a-z0-9')"
            git init -q --bare --initial-branch=main "$base/$repo.git"
            git init -q --initial-branch=main "$base/seed"
            git -C "$base/seed" -c user.name=T -c user.email=t@example.org commit -q --allow-empty -m 'first'
            git -C "$base/seed" push -q "$base/$repo.git" HEAD:main
            ssh-keygen -q -t ed25519 -N '' -C "porelo-acceptance-$repo" -f "$base/key"
            # Taken back whatever happens below: the key is allowed into this account for this scenario only.
            trap 'porelo credentials forget acceptance-ssh-agent > /dev/null 2>&1; sed -i "/porelo-acceptance-$repo\$/d" ~/.ssh/authorized_keys; ssh-agent -k > /dev/null 2>&1' EXIT
            cat "$base/key.pub" >> ~/.ssh/authorized_keys
            eval "$(ssh-agent -s)" > /dev/null && ssh-add -q "$base/key"
            origin="ssh://$USER@127.0.0.1$base/$repo.git"
            porelo project default add "$origin" --name "$repo"
            # Before anybody vouched for the host: an agent's task has no gate, so it is not started at all.
            sed -i '/^127\.0\.0\.1 /d' "${XDG_STATE_HOME:-$HOME/.local/state}/porelo/known_hosts" 2>/dev/null
            (cd "$base" && timeout 300 porelo task start early -p default -r "$repo" --agent stub --detach --clearance deny > "$base/early" 2>&1; echo "unvouched start exit $?")
            grep -o "nothing was created" "$base/early"
            grep -o "this machine has never met 127.0.0.1" "$base/early"
            grep -o "porelo credentials trust-host 127.0.0.1" "$base/early"
            podman container exists porelo-default_early && echo "a container exists" || echo "no container"
            porelo credentials trust-host 127.0.0.1 \
                --fingerprint "$(ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub | awk '{ print $2 }')" > /dev/null
            cd "$base"
            timeout 300 porelo task start sshwork -p default -r "$repo" --agent stub --detach --clearance deny > "$base/start" 2>&1
            echo "start exit $?"
            # Detached, so the start returns before the workspace is cloned from the gate.
            for i in $(seq 1 120); do podman exec --user agent porelo-default_sshwork git -C /workspace rev-parse HEAD > /dev/null 2>&1 && break; sleep 1; done
            podman exec --user agent porelo-default_sshwork sh -c 'cd /workspace && echo "done by the agent" >> README.md && git add -A && git -c user.email=agent@localhost -c user.name=agent commit -qm "acceptance: work for an ssh origin" && timeout 30 git push -q porelo HEAD:"$PORELO_TASK_REF"'
            echo "pushed to the gate $?"
            podman exec --user agent porelo-default_sshwork sh -c 'env | grep -c "^SSH_AUTH_SOCK=" ; grep -rl "porelo-acceptance-" "$HOME" /workspace 2>/dev/null | wc -l' | tr '\n' ' ' | sed 's/^/in the task (agent socket, key): /'
            echo
            # As a person types it: no repository named. The task's own record says which one it worked on.
            porelo gate pending --project default | grep -c "^$repo  *sshwork " | sed 's/^/listed as pending: /'
            porelo gate pending | grep -c "^default  *$repo  *sshwork " | sed 's/^/listed with nothing named: /'
            review=$(porelo gate review sshwork --project default)
            printf '%s\n' "$review"
            reviewed=$(printf '%s\n' "$review" | sed -n 's/^reviewed  //p')
            test -n "$reviewed" || exit 1
            porelo gate approve sshwork --project default --branch porelo/sshwork --commit "$reviewed" > "$base/undeclared" 2>&1
            echo "undeclared approve exit $?"
            grep -o "the push was not attempted" "$base/undeclared"
            mirror="${XDG_DATA_HOME:-$HOME/.local/share}/porelo/mirrors/default/$repo.git"
            fingerprint=$(ssh-keygen -lf "$base/key.pub" | awk '{ print $2 }')
            porelo credentials try-push "$origin" --repository "$mirror" \
                --refspec refs/porelo/incoming/sshwork:refs/heads/porelo/sshwork --agent --key "$fingerprint"
            echo "trial exit $?"
            git --git-dir="$base/$repo.git" show-ref --verify --quiet refs/heads/porelo/sshwork
            echo "branch after trial $?"
            porelo credentials declare --id acceptance-ssh-agent --instance "git@$origin" --holder PERSON --kind ssh-key \
                --source agent --location "$fingerprint"
            porelo gate approve sshwork --project default --branch porelo/sshwork --commit "$reviewed" > "$base/approve" 2>&1
            echo "approve exit $?"
            git --git-dir="$base/$repo.git" log --format='%s' -1 porelo/sshwork | sed 's/^/arrived: /'
            porelo task remove porelo-default_sshwork --force > /dev/null 2>&1
            porelo credentials forget acceptance-ssh-agent > /dev/null
            porelo project default remove "$repo" > /dev/null
            ssh-agent -k > /dev/null
            sed -i "/porelo-acceptance-$repo\$/d" ~/.ssh/authorized_keys
            grep -c "porelo-acceptance-$repo" ~/.ssh/authorized_keys | sed 's/^/key left allowed: /'
            """
        Then its output contains "unvouched start exit 69"
        And its output contains "nothing was created"
        And its output contains "no container"
        And its output contains "this machine has never met 127.0.0.1"
        And its output contains "porelo credentials trust-host 127.0.0.1"
        And its output contains "start exit 0"
        And its output contains "in 'default' as dssh"
        And its output contains "pushed to the gate 0"
        And its output contains "in the task (agent socket, key): 0 0"
        And its output contains "listed as pending: 1"
        And its output contains "listed with nothing named: 1"
        And its output contains "undeclared approve exit 70"
        And its output contains "the push was not attempted"
        And its output contains "trial exit 0"
        And its output contains "branch after trial 1"
        And its output contains "approve exit 0"
        And its output contains "arrived: acceptance: work for an ssh origin"
        And its output contains "key left allowed: 0"

    Scenario: a host whose ssh is on its own port is trusted there and named with its port
        # A forge on its own port, as a self-hosted one is: an sshd of this scenario's own, run as this account on a high
        # port with a host key made for it, so a key shown can only have come from that port. Nothing is fetched from it.
        Given a daemon of this scenario's own
        When a script runs:
            """
            base=$(mktemp -d)
            repo="dport$(basename "$base" | tr 'A-Z' 'a-z' | tr -dc 'a-z0-9')"
            known="${XDG_STATE_HOME:-$HOME/.local/state}/porelo/known_hosts"
            ssh-keygen -q -t ed25519 -N '' -f "$base/host_key"
            printf 'ListenAddress 127.0.0.1\nHostKey %s/host_key\nPidFile %s/sshd.pid\nUsePAM no\n' \
                "$base" "$base" > "$base/sshd_config"
            # Taken back whatever happens below, with what the sshd said, which a red run then keeps.
            trap 'sed "s/^/its sshd: /" "$base"/sshd.log*; kill "$(cat "$base/sshd.pid" 2>/dev/null)" 2>/dev/null; porelo project default remove "$repo" > /dev/null 2>&1
                sed -i "/^\[127\.0\.0\.1\]:$port /d" "$known" 2>/dev/null' EXIT
            # sshd exits 0 before it binds and writes its pid once it listens, so a port another program holds is told by
            # its log, and the next is tried. All lie below the ports the system gives out by itself.
            for try in $(seq 1 10); do
                port=$(( 20000 + RANDOM % 12000 ))
                /usr/sbin/sshd -f "$base/sshd_config" -p "$port" -E "$base/sshd.log" || break
                for i in $(seq 1 100); do [ -s "$base/sshd.pid" ] || grep -q "^Cannot bind" "$base/sshd.log" && break; sleep 0.1; done
                [ ! -s "$base/sshd.pid" ] || break
                mv "$base/sshd.log" "$base/sshd.log.$try"
            done
            its_own=$(ssh-keygen -lf "$base/host_key.pub" | awk '{ print $2 }')
            the_machines=$(ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub | awk '{ print $2 }')
            porelo project default add "ssh://git@127.0.0.1:$port/$repo.git" --name "$repo" > /dev/null
            can_start() {
                ask_daemon 60 TaskControl/CanStart "{\"project\":\"default\",\"agent\":\"stub\",\"repository\":\"$repo\"}" 2>/dev/null
            }
            can_start | grep -oE '"(outcome|host)":"[^"]*"' | sed "s/:$port\"/:PORT\"/; s/^/before trusting: /"
            porelo credentials trust-host "127.0.0.1:$port" > "$base/shown"
            grep -c "$its_own" "$base/shown" | sed 's/^/shown its own key: /'
            grep -c "$the_machines" "$base/shown" | sed 's/^/shown the key on port 22: /'
            porelo credentials trust-host "127.0.0.1:$port" --fingerprint "$its_own" > /dev/null
            echo "trust exit $?"
            grep -c "^\[127\.0\.0\.1\]:$port ssh-ed25519 " "$known" | sed 's/^/recorded on its port: /'
            can_start | grep -oE '"outcome":"[A-Z_]+"' | sed 's/^/after trusting: /'
            """
        Then it exits zero
        And its output contains 'before trusting: "outcome":"UNKNOWN_HOST_KEY"'
        And its output contains 'before trusting: "host":"127.0.0.1:PORT"'
        And its output contains "shown its own key: 1"
        And its output contains "shown the key on port 22: 0"
        And its output contains "trust exit 0"
        And its output contains "recorded on its port: 1"
        And its output contains "after trusting: "
        And its output does not contain 'after trusting: "outcome":"UNKNOWN_HOST_KEY"'

    Scenario: of the keys an unknown host offers, the one its forge publishes is marked
        # The machine's own ssh on port 22 is the host, and the stub is the forge that publishes one of its keys there.
        When a script runs:
            """
            cat > ~/published.sh <<'SH'
            file="${XDG_DATA_HOME:-$HOME/.local/share}/porelo/adapters/stub-forge/answers.json"
            known="${XDG_STATE_HOME:-$HOME/.local/state}/porelo/known_hosts"
            SH
            . ~/published.sh
            [ ! -e "$file" ] || cp "$file" ~/published.before
            python3 -I - "$file" "$(cut -d' ' -f1,2 /etc/ssh/ssh_host_ed25519_key.pub)" <<'EOF'
            import json, pathlib, sys
            file = pathlib.Path(sys.argv[1])
            said = json.loads(file.read_text()) if file.exists() else {}
            said["gitAddresses"] = ["https://127.0.0.1/"]
            said["directory"] = {"hostKeys": {"https://127.0.0.1/": [sys.argv[2]]}}
            file.write_text(json.dumps(said))
            EOF
            """
        Then it exits zero
        Given a daemon of this scenario's own
        When a script runs:
            """
            . ~/published.sh
            # Taken back whatever happens below.
            trap 'porelo project default remove published > /dev/null 2>&1
                if [ -e ~/published.before ]; then mv ~/published.before "$file"; else rm -f "$file"; fi; rm -f ~/published.sh' EXIT
            sed -i '/^127\.0\.0\.1 /d' "$known" 2>/dev/null
            porelo project default add "ssh://git@127.0.0.1/published.git" --name published > /dev/null
            ask_daemon 60 TaskControl/CanStart '{"project":"default","agent":"stub","repository":"published"}' > ~/published.answer 2>/dev/null
            python3 -I - ~/published.answer "$(ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub | awk '{ print $2 }')" <<'EOF'
            import json, sys
            said = open(sys.argv[1]).read()
            keys = {key["fingerprint"]: key.get("published") for key in json.loads(said[said.index("{"):])["hostKeys"]}
            print("the published key:", keys.pop(sys.argv[2], "not offered"))
            print("others not said to be unpublished:", sum(said is not False for said in keys.values()))
            EOF
            rm -f ~/published.answer
            """
        Then it exits zero
        And its output contains "the published key: True"
        # A machine may have that one key alone.
        And its output contains "others not said to be unpublished: 0"

    # Standard runtime only: its tasks are in the built-in project, whose file names no runtime.
    @standard-runtime
    Scenario: an upstream that refuses the key is said before anything is made, and reads once the key is stored
        # An sshd of this scenario's own, run as this account on a high port, admits only a key made here and serves a
        # bare repository. The account's own keys are not admitted, so what a start offers by default is refused.
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a daemon of this scenario's own
        When a script runs:
            """
            base=$(mktemp -d)
            repo="drefused$(basename "$base" | tr 'A-Z' 'a-z' | tr -dc 'a-z0-9')"
            known="${XDG_STATE_HOME:-$HOME/.local/state}/porelo/known_hosts"
            git init -q --bare --initial-branch=main "$base/$repo.git"
            git init -q --initial-branch=main "$base/seed"
            git -C "$base/seed" -c user.name=T -c user.email=t@example.org commit -q --allow-empty -m 'first'
            git -C "$base/seed" push -q "$base/$repo.git" HEAD:main
            ssh-keygen -q -t ed25519 -N '' -f "$base/host_key"
            ssh-keygen -q -t ed25519 -N '' -C "porelo-acceptance-$repo" -f "$base/key"
            cp "$base/key.pub" "$base/authorized_keys"
            printf 'ListenAddress 127.0.0.1\nHostKey %s/host_key\nPidFile %s/sshd.pid\nUsePAM no\nStrictModes no\nAuthorizedKeysFile %s/authorized_keys\n' \
                "$base" "$base" "$base" > "$base/sshd_config"
            # Taken back whatever happens below, with what the sshd said, which a red run then keeps.
            trap 'sed "s/^/its sshd: /" "$base"/sshd.log*; kill "$(cat "$base/sshd.pid" 2>/dev/null)" 2>/dev/null; porelo project default remove "$repo" > /dev/null 2>&1
                porelo credentials forget acceptance-refused-key > /dev/null 2>&1; sed -i "/^\[127\.0\.0\.1\]:$port /d" "$known" 2>/dev/null' EXIT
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
            origin="ssh://$USER@127.0.0.1:$port$base/$repo.git"
            porelo project default add "$origin" --name "$repo" > /dev/null
            can_start() {
                ask_daemon 60 TaskControl/CanStart "{\"project\":\"default\",\"agent\":\"stub\",\"repository\":\"$repo\"}" 2>/dev/null
            }
            can_start | grep -oE '"outcome":"[A-Z_]+"' | sed 's/^/before storing: /'
            (cd "$base" && timeout 300 porelo task start early -p default -r "$repo" --agent stub --detach --clearance deny \
                > "$base/early" 2>&1; echo "refused start exit $?")
            grep -o "refused this machine" "$base/early"
            grep -o "nothing was created" "$base/early"
            grep -c "Start a shell" "$base/early" | sed 's/^/shell offered: /'
            podman container exists porelo-default_early && echo "a container exists" || echo "no container"
            porelo credentials check "$origin" > "$base/check" 2>&1; echo "check before storing exit $?"
            # Nothing stored yet: it says so, with the command that stores it, before it would connect.
            head -1 "$base/check" | awk '{ print $1 }' | sed 's/^/check said: /'
            grep -c "porelo credentials declare" "$base/check" | sed 's/^/store command named: /'
            porelo credentials declare --id acceptance-refused-key --instance "git@$origin" --holder PERSON --kind ssh-key < "$base/key" > /dev/null 2>&1
            porelo credentials check "$origin" > "$base/check" 2>&1; echo "check after storing exit $?"
            grep -o "^read " "$base/check" | sed 's/^/the check: /'
            can_start | grep -oE '"outcome":"[A-Z_]+"' | sed 's/^/after storing: /'
            """
        Then it exits zero
        And its output contains 'before storing: "outcome":"UPSTREAM_KEY_REFUSED"'
        And its output contains "refused start exit 69"
        And its output contains "refused this machine"
        And its output contains "nothing was created"
        And its output contains "shell offered: 0"
        And its output contains "no container"
        And its output contains "check before storing exit 70"
        And its output does not contain "check said: ready"
        And its output contains "store command named: 1"
        And its output contains "check after storing exit 0"
        And its output contains "the check: read "
        And its output contains 'after storing: "outcome":"READY"'
