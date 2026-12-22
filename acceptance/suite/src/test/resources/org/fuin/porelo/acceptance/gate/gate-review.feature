@slow
Feature: Work waiting at the gate, reviewed, backed up and restored

    What an agent pushed exists in the gate's mirror and nowhere else until somebody approves it, so
    the mirror is the one copy of that work. This hands the gate a real push from a real task and then
    does to it what a reviewer does. Later pushes must keep their own review and approval, including
    after a task stops.

    Scenario: a push waits for review, names what is dangerous first, opens where nothing in it runs, and its mirror is backed up
        # The deploy and other scenarios' scripts write here under the account's own umask. Cleared first, so what is
        # found loose below is what Porelo wrote in this scenario.
        When a script runs "porelo tighten"
        Then it exits zero
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a project called "gated" of class "guarded" whose project file also says:
            """
            reviews:
              adapter: "stub"
              address: "https://forge.example/"
              ci_paths: [".github/workflows/"]
            """
        When a task called "reviewed" is started in "gated" for the "stub" agent and left running
        And a script runs about the task:
            """
            podman exec --user agent {task} sh -c 'cd /workspace && echo change >> README.md && mkdir -p .github/workflows && echo "on: push" > .github/workflows/ci.yml && git add -A && git -c user.email=agent@localhost -c user.name=agent commit -qm "acceptance: a change to review" && timeout 30 git push -q porelo HEAD:"$PORELO_TASK_REF"'
            """
        Then it exits zero
        When a script runs "porelo gate pending --project gated"
        Then its output has a line matching "reviewed +\S+ +[0-9a-f]+ +acceptance: a change to review"
        # A one-line workflow beside an ordinary change: the workflow is what a reviewer must meet first,
        # however small, and the patch follows the same order.
        When a script runs "porelo gate review reviewed --project gated"
        Then it exits zero
        And its output contains "asked: "
        And its output contains "READ FIRST - dangerous by kind, however small:"
        And its output has a line matching "A  \.github/workflows/ci\.yml  \+1 -0  a CI definition.*"
        And its output has a line matching "M  README\.md  \+1 -0"
        When a script runs:
            """
            dir=$(mktemp -d)
            porelo gate checkout nope --project gated --into "$dir/nope"; echo "exit $?"
            test -e "$dir/nope" && echo "a directory was made for nothing"
            porelo gate checkout reviewed --project gated --into "$dir/reviewed"
            grep -c change "$dir/reviewed/README.md" | sed 's/^/lines changed: /'
            rm -rf "$dir"
            """
        Then its output contains "There is no pending push named 'nope'"
        And its output does not contain "a directory was made for nothing"
        And its output contains "opened"
        And its output contains "hooks     off in this copy"
        And its output contains "lines changed: 1"
        # Whatever umask the person has: under 022 a checkout, a mirror and a registry were readable by anyone
        # who could get to them. Open on purpose: what a task mounts, and an agent's tree staged for an image.
        When a script runs:
            """
            umask 022
            dir=$(mktemp -d)
            porelo gate checkout reviewed --project gated --into "$dir/reviewed" >/dev/null
            find "$dir/reviewed" -perm /077 ! -type l | sed 's/^/loose: /'
            rm -rf "$dir"
            data=$(porelo doctor | sed -n 's/^data  *//p')
            state=$(porelo doctor | sed -n 's/^state  *//p')
            test -n "$data" && test -n "$state" && echo "looked in both"
            find "$data" "$state" \( -path "$state/mail/*/box" -o -path "$state/guides/*" \
                -o \( -type d -path "$data/build/*/*" \) \) -prune -o \( -type f -o -type d \) -perm /077 -print \
                | sed 's/^/loose: /'
            porelo doctor | grep '^private files'
            """
        Then its output contains "looked in both"
        And its output does not contain "loose: "
        And its output contains "this account's alone"
        # A restore that wrote over the mirror would discard whatever was pushed since the backup.
        When a script runs:
            """
            dir=$(mktemp -d)
            porelo gate backup "$dir/gated.bundle" --project gated
            porelo gate restore "$dir/gated.bundle" --project gated; echo "exit $?"
            porelo gate restore "$dir/missing.bundle" --project gated; echo "exit $?"
            rm -rf "$dir"
            """
        Then its output contains "backed up"
        And its output contains "verified  true"
        And its output contains "A mirror already exists"
        And its output contains "No bundle at"
        And its output does not contain "exit 0"
        And a script runs "porelo task remove {task} --force" about the task

    Scenario: approval forwards only a named reviewed revision for running and stopped tasks
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a project called "bound" of class "guarded" with a file in it
        And a script runs:
            """
            set -eu
            git init -q --bare -b main ~/bound/.git/upstream.git
            git -C ~/bound push -q ~/bound/.git/upstream.git HEAD:main
            sed -i "/^project:/a\  upstream: \"file://$HOME/bound/.git/upstream.git\"" ~/bound/project.yml
            git -C ~/bound commit -qam "name the upstream"
            """
        Then it exits zero
        When a task called "reviewed" is started in "bound" for the "stub" agent and left running
        And a script runs about the task:
            """
            set -eu
            mirror="${XDG_DATA_HOME:-$HOME/.local/share}/porelo/mirrors/bound.git"
            upstream="$HOME/bound/.git/upstream.git"
            base=$(git --git-dir "$upstream" rev-parse refs/heads/main)
            podman exec --user agent {task} sh -ec 'cd /workspace; echo first >> README.md; git add -A; git -c user.email=agent@localhost -c user.name=agent commit -qm "first review"; timeout 30 git push -q porelo HEAD:"$PORELO_TASK_REF"'
            review=$(porelo gate review -p bound reviewed)
            printf '%s\n' "$review"
            first=$(printf '%s\n' "$review" | sed -n 's/^reviewed  //p')
            test -n "$first"
            test "$first" = "$(git --git-dir "$mirror" rev-parse refs/porelo/incoming/reviewed)"
            podman exec --user agent {task} sh -ec 'cd /workspace; echo unseen >> README.md; git add -A; git -c user.email=agent@localhost -c user.name=agent commit -qm "push after review"; timeout 30 git push -q porelo HEAD:"$PORELO_TASK_REF"'
            if porelo gate approve -p bound reviewed; then exit 1; else test "$?" = 70; fi
            if porelo gate approve -p bound --commit "$first" reviewed; then exit 1; else test "$?" = 70; fi
            test "$base" = "$(git --git-dir "$upstream" rev-parse refs/heads/main)"
            review=$(porelo gate review -p bound reviewed)
            printf '%s\n' "$review"
            second=$(printf '%s\n' "$review" | sed -n 's/^reviewed  //p')
            test -n "$second" && test "$first" != "$second"
            porelo gate approve -p bound --branch main --commit "$second" reviewed
            test "$second" = "$(git --git-dir "$upstream" rev-parse refs/heads/main)"
            if git --git-dir "$mirror" show-ref --verify --quiet refs/porelo/incoming/reviewed; then exit 1; fi
            echo "running revision forwarded"
            podman exec --user agent {task} sh -ec 'cd /workspace; echo stopped >> README.md; git add -A; git -c user.email=agent@localhost -c user.name=agent commit -qm "review after stop"; timeout 30 git push -q porelo HEAD:"$PORELO_TASK_REF"'
            porelo task stop {task}
            test "$(podman inspect --format '{{.State.Running}}' {task})" = false
            review=$(porelo gate review -p bound reviewed)
            printf '%s\n' "$review"
            stopped=$(printf '%s\n' "$review" | sed -n 's/^reviewed  //p')
            test -n "$stopped" && test "$second" != "$stopped"
            if porelo gate approve -p bound --no-input reviewed; then exit 1; else test "$?" = 70; fi
            if porelo gate approve -p bound --commit "$second" reviewed; then exit 1; else test "$?" = 70; fi
            test "$second" = "$(git --git-dir "$upstream" rev-parse refs/heads/main)"
            porelo gate approve -p bound --branch main --commit "$stopped" reviewed
            test "$stopped" = "$(git --git-dir "$upstream" rev-parse refs/heads/main)"
            if git --git-dir "$mirror" show-ref --verify --quiet refs/porelo/incoming/reviewed; then exit 1; fi
            echo "stopped revision forwarded"
            """
        Then it exits zero
        And its output contains "running revision forwarded"
        And its output contains "stopped revision forwarded"
        And a script runs "porelo task remove {task} --force" about the task

    # Guards a reviewer throwing away, as unreviewed, work somebody already carried to the upstream by hand: past the
    # gate, the push still waits there, and a reject would record work the upstream has as discarded. The upstream is
    # a bare repository beside the project; the hand push is plain git from the gate's mirror.
    Scenario: work pushed to the upstream by hand is marked already upstream, and is rejected only with --force
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a daemon of this scenario's own
        # Guarded, so its work waits at the gate: an online task's push is passed on at once and never waits. Its
        # upstream is a bare repository beside it, named in its local project file.
        And a project called "carried" of class "guarded" with a file in it
        And a script runs:
            """
            set -e
            git init -q --bare -b main ~/carried/.git/upstream.git
            git -C ~/carried push -q ~/carried/.git/upstream.git HEAD:main
            sed -i "/^project:/a\  upstream: \"file://$HOME/carried/.git/upstream.git\"" ~/carried/project.yml
            git -C ~/carried commit -qam "name the upstream"
            """
        Then it exits zero
        When a task called "past" is started in "carried" for the "stub" agent and left running
        And a script runs about the task:
            """
            podman exec --user agent {task} sh -c 'cd /workspace && echo carried >> README.md && git add -A && git -c user.email=agent@localhost -c user.name=agent commit -qm "acceptance: work carried past the gate" && timeout 30 git push -q porelo HEAD:"$PORELO_TASK_REF"'
            """
        Then it exits zero
        When a script runs:
            """
            mirror="${XDG_DATA_HOME:-$HOME/.local/share}/porelo/mirrors/carried.git"
            git --git-dir "$mirror" push -q "$HOME/carried/.git/upstream.git" refs/porelo/incoming/past:refs/heads/main
            printf '%s\0' '{"method":"org.fuin.porelo.Tasks1.SyncUpstream","parameters":{"project":"carried"}}' \
                | timeout 120 porelo daemon connect | tr -d '\0'
            """
        Then its output contains "MEASURED"
        When a script runs "porelo gate pending --project carried"
        Then its output has a line matching "past .*already upstream.*"
        When a script runs:
            """
            mirror="${XDG_DATA_HOME:-$HOME/.local/share}/porelo/mirrors/carried.git"
            porelo gate reject past --project carried --commit "$(git --git-dir "$mirror" rev-parse refs/porelo/incoming/past)"
            """
        Then it exits non-zero
        And its output contains "--force"
        When a script runs "porelo gate pending --project carried"
        Then its output has a line matching "past .*already upstream.*"
        And a script runs "porelo task remove {task} --force" about the task

    # A reject names the commit the person reviewed. A push that came after it is not discarded unseen: the reject
    # answers NewerPushWaits with what waits now, and with nothing once nothing waits.
    Scenario: a reject of a commit that no longer waits discards nothing and says what waits
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a daemon of this scenario's own
        And a project called "stale" of class "guarded" with a file in it
        When a task called "twice" is started in "stale" for the "stub" agent and left running
        And a script runs about the task:
            """
            podman exec --user agent {task} sh -c 'cd /workspace && echo one >> README.md && git add -A && git -c user.email=agent@localhost -c user.name=agent commit -qm "acceptance: the reviewed push" && timeout 30 git push -q porelo HEAD:"$PORELO_TASK_REF" && git rev-parse HEAD' > "$HOME/stale-reviewed"
            podman exec --user agent {task} sh -c 'cd /workspace && echo two >> README.md && git add -A && git -c user.email=agent@localhost -c user.name=agent commit -qm "acceptance: the newer push" && timeout 30 git push -q porelo HEAD:"$PORELO_TASK_REF" && git rev-parse HEAD' > "$HOME/stale-newer"
            """
        Then it exits zero
        When a script runs:
            """
            porelo gate reject twice --project stale --commit "$(cat "$HOME/stale-reviewed")"; echo "exit $?"
            printf '%s\0' "{\"method\":\"org.fuin.porelo.Tasks1.Reject\",\"parameters\":{\"project\":\"stale\",\"name\":\"twice\",\"reviewed\":\"$(cat "$HOME/stale-reviewed")\"}}" \
                | timeout 120 porelo daemon connect | tr -d '\0' > "$HOME/stale-answer"
            cat "$HOME/stale-answer"
            grep -q "\"now\":\"$(cat "$HOME/stale-newer")\"" "$HOME/stale-answer" && echo "NOW IS THE NEWER PUSH"
            """
        Then its output contains "exit 70"
        And its output contains "org.fuin.porelo.Tasks1.NewerPushWaits"
        And its output contains "NOW IS THE NEWER PUSH"
        When a script runs "porelo gate pending --project stale"
        Then its output has a line matching "twice .*"
        When a script runs "porelo gate reject twice --project stale --commit $(cat $HOME/stale-newer)"
        Then it exits zero
        When a script runs:
            """
            printf '%s\0' "{\"method\":\"org.fuin.porelo.Tasks1.Reject\",\"parameters\":{\"project\":\"stale\",\"name\":\"twice\",\"reviewed\":\"$(cat "$HOME/stale-newer")\"}}" \
                | timeout 120 porelo daemon connect | tr -d '\0' > "$HOME/stale-answer"
            cat "$HOME/stale-answer"
            grep -q '"now"' "$HOME/stale-answer" || echo "NOTHING WAITS NOW"
            """
        Then its output contains "org.fuin.porelo.Tasks1.NewerPushWaits"
        And its output contains "NOTHING WAITS NOW"
        And a script runs "porelo task remove {task} --force" about the task
        When a script runs "rm -f $HOME/stale-reviewed $HOME/stale-newer $HOME/stale-answer"
        Then it exits zero
