# Reads porelo's printed form: the start's refusal.
@slow
Feature: An agent's login is stored, through the same chain a real login takes

    'porelo vault login' could never store anything, for any agent, and nobody knew: 'podman cp' copied the
    config directory one level deeper than the extractor looked, and the message blamed the person. No unit
    test sees what podman does, so this logs the stub agent in on a machine: its login writes an oauth-typed
    fixture where its definition says, and Porelo copies it out, reads it with the extractor and stores it -
    nothing in Porelo knows it is a stub. No account, no network, no secret.

    Both moments are their own code: a login stored while it still runs, which needs the vault open, and one
    stored after it ends, when the vault was shut and a passphrase has to be asked for.

    Scenario: work started before anybody signed in is not started, and is told to sign in first
        # Told only what was missing, a new person took the one start that needs no credential - a shell, where the
        # agent said "Not logged in". An agent with a sign-in of its own names it first.
        Given a vault of this scenario's own, unlocked with the passphrase "acceptance"
        When a script runs:
            """
            base=$(mktemp -d)
            repo="early$(basename "$base" | tr 'A-Z' 'a-z' | tr -dc 'a-z0-9')"
            git init -q --bare --initial-branch=main "$base/$repo.git"
            git init -q --initial-branch=main "$base/seed"
            git -C "$base/seed" -c user.name=T -c user.email=t@example.org commit -q --allow-empty -m first
            git -C "$base/seed" push -q "$base/$repo.git" HEAD:main
            git clone -q "$base/$repo.git" "$base/$repo"
            cd "$base/$repo"
            timeout 300 porelo task start early --agent stub --detach --clearance deny; echo "exit $?"
            porelo project default remove "$repo" > /dev/null 2>&1
            """
        Then its output contains "Sign in with 'porelo vault login stub'"
        And its output contains "exit 69"

    # A provider's credential is a record found by its kind: a key kept first and the stub's sign-in after it are two
    # records of one provider side by side, and a start that names no kind is refused naming both, not given one.
    Scenario: a key and a subscription of one provider are both kept and a start naming no kind is refused naming both
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a terminal on the machine
        When I run "porelo vault login stub"
        Then within 600 seconds the terminal shows "stub: logged in"
        And within 120 seconds the terminal shows "Signed in - the credential is stored as 'provider-a'"
        When a script runs:
            """
            base=$(mktemp -d)
            repo="kinds$(basename "$base" | tr 'A-Z' 'a-z' | tr -dc 'a-z0-9')"
            git init -q --bare --initial-branch=main "$base/$repo.git"
            git init -q --initial-branch=main "$base/seed"
            git -C "$base/seed" -c user.name=T -c user.email=t@example.org commit -q --allow-empty -m first
            git -C "$base/seed" push -q "$base/$repo.git" HEAD:main
            git clone -q "$base/$repo.git" "$base/$repo"
            cd "$base/$repo"
            timeout 300 porelo task start kinds --agent stub --detach --clearance deny 2>&1; echo "exit $?"
            porelo project default remove "$repo" > /dev/null 2>&1
            """
        Then its output contains "credentials of two kinds answer"
        And its output contains "'provider-a-api-key' is a api-key"
        And its output contains "'provider-a-oauth' is a oauth"
        And its output contains "name the kind"
        And its output does not contain "exit 0"

    Scenario: a login is stored the moment it is written, while the agent still runs
        Given a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And a terminal on the machine
        When a script runs "touch ~/.porelo-login-began"
        And I run "porelo vault login stub"
        Then within 600 seconds the terminal shows "stub: logged in"
        # Ended by Porelo the moment it was stored, and said once: no "Press Enter" of the agent's beside it. Within two
        # minutes, not thirty seconds: copying the agent's directory out, stopping and removing its container took 31 s
        # with four accounts at once on a leg (both legs), where alone it takes about 16.
        And within 120 seconds the terminal shows "Signed in - the credential is stored as 'provider-a'"
        And the terminal shows "Nothing more to do here."
        And the terminal does not show "the agent exited with"
        And the terminal does not show "porelo-stub-fixture-token"
        # Kept whole: what renews it hidden, the rest as its end and its parameters, which anybody may read.
        When a script runs "porelo vault list"
        Then its output contains "Source:     "
        And its output contains "Expires:    20"
        And its output contains "tokenUrl = https://example.com/porelo-stub/token"
        And its output contains "clientId = porelo-stub"
        And its output does not contain "porelo-stub-fixture-refresh"
        # Each copy the login made of the agent's config directory, its credential among them, is gone with it. Made in
        # memory, under $XDG_RUNTIME_DIR, and never in the system's temporary directory, which may be a disk.
        When a script runs:
            """
            sleep 2
            echo "copies left behind: $(find "$XDG_RUNTIME_DIR/porelo/login" -mindepth 1 -maxdepth 1 -name 'porelo-login*' 2>/dev/null | wc -l)"
            echo "copies on disk: $(find /tmp -maxdepth 1 -name 'porelo-login*' -user "$(id -un)" -newer ~/.porelo-login-began | wc -l)"
            # What the sign-in's terminal showed, a pasted code and the account's name among it, is in no log.
            began="@$(stat -c %Y ~/.porelo-login-began)"
            journalctl -q -o cat --since "$began" | grep -q . && echo "the journal can be read"
            echo "the sign-in in the journal: $(journalctl -q -o cat --since "$began" | grep -c "stub: logged in")"
            rm -f ~/.porelo-login-began
            """
        Then its output contains "copies left behind: 0"
        And its output contains "copies on disk: 0"
        And its output contains "the journal can be read"
        And its output contains "the sign-in in the journal: 0"

    # Measured with an agent's device-code page that ignored Ctrl-C: nothing in the terminal ended the login, and its
    # container stayed up until stopped from a second connection. The stub's waiting login ignores Ctrl-C the same way;
    # Ctrl-] is Porelo's own way out, pressed once. podman takes the detach key only when it arrives alone in one read:
    # two presses that the terminal's connection hands over together are passed on to the login, which then never
    # ends (both legs, 2026-11-13). The exit's word is typed in two quoted halves, so the echoed line never matches it.
    Scenario: a login whose screen ignores Ctrl-C is ended from its terminal with Ctrl-] and stores nothing
        Given a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And a terminal on the machine
        When a script runs "touch ~/.porelo-login-began"
        And I run "PORELO_AGENT_STUB_LOGIN_WAIT=yes porelo vault login stub; echo 'login''-ended' $?"
        Then within 600 seconds the terminal shows "stub: waiting for sign-in"
        When I press the key "Ctrl+C"
        And I press the key "Ctrl+C"
        And a script runs "sleep 3"
        Then the terminal does not show "login-ended"
        When I press the key "Ctrl+]"
        Then within 120 seconds the terminal shows "login-ended 130"
        And the terminal shows "cancelled  the login was ended from this terminal"
        And the terminal does not show "stub: logged in"
        When a script runs:
            """
            sleep 2
            echo "login containers: $(podman ps --all --format '{{.Names}}' | grep -c '^porelo-login-')"
            echo "copies left behind: $(find "$XDG_RUNTIME_DIR/porelo/login" -mindepth 1 -maxdepth 1 -name 'porelo-login*' 2>/dev/null | wc -l)"
            echo "copies on disk: $(find /tmp -maxdepth 1 -name 'porelo-login*' -user "$(id -un)" -newer ~/.porelo-login-began | wc -l)"
            rm -f ~/.porelo-login-began
            porelo vault list
            """
        Then its output contains "login containers: 0"
        And its output contains "copies left behind: 0"
        And its output contains "copies on disk: 0"
        And its output does not contain "porelo-stub/token"

    # Asked before the login, so a wrong passphrase stops it before anything ran - not after a login nobody can store.
    Scenario: a login asked for while the vault is shut asks for the passphrase first, then logs in and stores
        Given a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And a terminal on the machine
        When I run "porelo vault lock"
        And I run "porelo vault login stub"
        Then within 30 seconds the terminal shows "Vault passphrase"
        And the terminal does not show "stub: logged in"
        When I type "acceptance"
        Then within 600 seconds the terminal shows "stub: logged in"
        # Two minutes, as the first scenario's wait for the same store and for the reason measured there.
        And within 120 seconds the terminal shows "Signed in - the credential is stored as 'provider-a'"
        And the terminal shows "Nothing more to do here."
        And the terminal does not show "porelo-stub-fixture-token"
        # The passphrase typed for a sign-in is the person opening the vault: it stays open, as 'vault unlock' leaves it,
        # so the daemon and a window waiting on the sign-in read the agent signed in (the operator, 2026-11-09).
        When a script runs "porelo vault status >/dev/null; echo after-the-login $?"
        Then its output contains "after-the-login 0"
