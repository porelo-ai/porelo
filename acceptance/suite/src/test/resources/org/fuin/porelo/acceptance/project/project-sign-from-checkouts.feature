Feature: Signing a repository's file from the checkouts a person keeps

    A person names once the checkouts they keep of the organization's repository and of a project's
    repository. Signing a repository's porelo.yml from its checkout then reads those checkouts where
    they stand, with no project taken on the machine.

    Scenario: the checkouts are named once and kept, and a directory that is no checkout is refused
        When a script runs:
            """
            set -e
            work=$(mktemp -d)
            for name in org demo; do
                git init -q -b main "$work/$name"
                git -C "$work/$name" -c user.name=Person -c user.email=person@example.org \
                    commit -q --allow-empty -m first
            done
            porelo setup --organization-checkout "$work/org" --project-checkout "demo=$work/demo" --json
            cat "${XDG_CONFIG_HOME:-$HOME/.config}/porelo/checkouts.yml"
            mkdir "$work/plain"
            if porelo setup --organization-checkout "$work/plain" --json; then
                echo "a plain directory was taken"
            else
                echo "plain refused: $?"
            fi
            grep -q "$work/org" "${XDG_CONFIG_HOME:-$HOME/.config}/porelo/checkouts.yml" && echo "organization kept"
            rm -f "${XDG_CONFIG_HOME:-$HOME/.config}/porelo/checkouts.yml"
            rm -rf "$work"
            """
        Then it exits zero
        And its output contains "demo: "
        And its output contains "no git checkout"
        And its output contains "plain refused: 64"
        And its output contains "organization kept"

    Scenario: signing from a checkout says what is missing before it reads anything
        When a script runs:
            """
            work=$(mktemp -d)
            git init -q -b main "$work/web"
            git -C "$work/web" -c user.name=Person -c user.email=person@example.org \
                commit -q --allow-empty -m first
            rm -f "${XDG_CONFIG_HOME:-$HOME/.config}/porelo/checkouts.yml"
            porelo project sign-repository-file -C "$work/web" --json
            echo "exit: $?"
            porelo project sign-repository-file -C "$work/web" --yes --json
            echo "exit: $?"
            rm -rf "$work"
            """
        Then it exits zero
        And its output contains "names no checkout of the organization's repository"
        And its output contains "--yes needs --base, the revision you read"
        And its output contains "exit: 64"
        And its output does not contain "organization-projects"

    Scenario: a repository's file is shown as what changed since it was signed, and whole when asked for
        # The project as a start places it, naming the one key that may sign its repositories' files.
        When a script runs:
            """
            set -e
            work=$(mktemp -d)
            ssh-keygen -q -t ed25519 -N '' -C person -f "$work/person"
            git init -q -b main "$work/web"
            cd "$work/web"
            git config user.name Person
            git config user.email person@example.org
            git config gpg.format ssh
            git config user.signingkey "$work/person"
            printf 'egress:\n  domains:\n    - repo.example.org\n    - old.example.org\n' > porelo.yml
            git add porelo.yml
            git commit -q -S -m signed
            signed=$(git rev-parse HEAD)
            printf 'egress:\n  domains:\n    - repo.example.org\n    - n\342\200\213ew.example.org\n' > porelo.yml
            git commit -q -a --no-gpg-sign -m first
            printf '    - more.example.org\n' >> porelo.yml
            git commit -q -a --no-gpg-sign -m second
            read=$(git rev-parse HEAD)
            places="${XDG_STATE_HOME:-$HOME/.local/state}/porelo/organization-projects"
            mkdir -p "$places/signing.git"
            printf 'project:\n  name: signing\n  security_class: guarded\nimage:\n  from: ubuntu:24.04\nrepositories:\n  web:\n    upstream: "%s"\n' \
                "$work/web" > "$places/signing.git/project.yml"
            python3 - "$work/person.pub" "$places/signing.json" <<'PY'
            import json, sys
            key = " ".join(open(sys.argv[1]).read().split()[:2])
            json.dump({"project": "signing", "revision": "c0", "address": "https://forge.example/signing.git",
                       "fetch_from": None, "homeserver": None, "room": None,
                       "signing_keys": [{"login": "person", "role": "developer", "key": key, "valid_from": "2000-01-01",
                                         "valid_until": "2999-01-01", "revoked_since": None}]},
                      open(sys.argv[2], "w"))
            PY
            CLICOLOR_FORCE=1 porelo project sign-repository-file signing web > "$work/changes"
            cat "$work/changes"
            grep -qxF "Compared with the last signed version, $signed:" "$work/changes" && echo "the signed one is named"
            grep -qF -- "--yes --base $read" "$work/changes" && echo "the one read is named"
            if grep -q "$(printf '\033')" "$work/changes"; then echo "a color in a file"; fi
            porelo project sign-repository-file signing web --full | sed 's/^/whole: /'
            test "$(git rev-parse HEAD)" = "$read" && echo "nothing is signed"
            rm -rf "$places/signing.git" "$places/signing.json" "$work"
            """
        Then it exits zero
        And its output contains "the signed one is named"
        And its output contains "@@ line 1 @@"
        And its output contains "-      - old.example.org"
        And its output contains "+      - n<U+200B>ew.example.org"
        And its output contains "+      - more.example.org"
        And its output contains "the one read is named"
        And its output contains "whole: The file, as signing would take it on:"
        And its output contains "nothing is signed"
        And its output does not contain "a color in a file"
