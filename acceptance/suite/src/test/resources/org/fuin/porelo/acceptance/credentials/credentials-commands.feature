Feature: The credentials commands

    Commands that decide which secret a destination gets and where it lives. What matters is that
    each says what it did, refuses what it cannot do, and never leaves a record behind that nobody
    asked for. Every address here is under .invalid, so nothing is ever reached or presented to.

    Scenario Outline: every credentials command answers for itself
        When a script runs "porelo credentials <command> --help"
        Then it exits zero

        Examples:
            | command    |
            | list       |
            | declare    |
            | forget     |
            | check      |
            | keys       |
            | trust-host |
            | try-push   |

    Scenario: a declared credential is listed, checked and forgotten
        # A vault of its own clears the account's records first and puts them back after: the last list
        # below needs no record left once this scenario's own is forgotten, and a record that an earlier
        # scenario or run left on the account would show there.
        Given a vault of this scenario's own, unlocked with the passphrase "acceptance"
        When a script runs:
            """
            PORELO_ACCEPTANCE_TOKEN=marker porelo credentials declare --id acceptance-declared \
                --instance git@https://porelo-acceptance.invalid/declared/ --holder PERSON --kind token \
                --source environment --location PORELO_ACCEPTANCE_TOKEN
            """
        Then it exits zero
        And its output contains "porelo-acceptance.invalid/declared"
        And its output contains "not confirmed"
        And its output contains "this machine does not protect it"
        When a script runs "porelo credentials list"
        Then its output contains "porelo-acceptance.invalid/declared"
        And its output contains "Source:     PORELO_ACCEPTANCE_TOKEN"
        And its output does not contain "this machine does not protect it"
        When a script runs "porelo credentials check https://porelo-acceptance.invalid/declared/repo.git"
        Then it exits non-zero
        And its output contains "missing_value"
        When a script runs "porelo credentials forget acceptance-declared"
        Then it exits zero
        And its output contains "forgot"
        When a script runs "porelo credentials list"
        Then its output does not contain "porelo-acceptance.invalid/declared"
        And its output contains "only through a record"
        And its output does not contain "named after its host"

    Scenario: forgetting what was never declared says so
        When a script runs "porelo credentials forget acceptance-never"
        Then it exits non-zero
        And its output contains "no credential has the id"

    Scenario: a declaration whose secret is not given is refused and records nothing
        Given a vault of this scenario's own, unlocked with the passphrase "acceptance"
        When a script runs "porelo credentials declare --id acceptance-nowhere --instance git@https://porelo-acceptance.invalid/nowhere/ --holder PERSON --kind token < /dev/null"
        Then it exits non-zero
        And its output contains "MISSING_VALUE"
        When a script runs "porelo credentials list"
        Then its output does not contain "porelo-acceptance.invalid/nowhere"

    Scenario: a kind the adapter does not take is refused rather than guessed
        When a script runs "porelo credentials declare --id acceptance-kind --instance git@https://porelo-acceptance.invalid/kind/ --holder PERSON --kind password --source environment --location PORELO_ACCEPTANCE_NEVER_SET"
        Then it exits non-zero
        And its output contains "KIND_REFUSED"
        When a script runs "porelo credentials list"
        Then its output does not contain "porelo-acceptance.invalid/kind"

    Scenario: a second credential for one need is refused naming the first, and another holder's is stored
        Given a script runs "porelo credentials forget acceptance-first; porelo credentials forget acceptance-second; porelo credentials forget acceptance-task"
        When a script runs:
            """
            export PORELO_ACCEPTANCE_TOKEN=marker
            declare_one() {
                porelo credentials declare --id "$1" --instance git@https://porelo-acceptance.invalid/need/ --holder "$2" --kind token \
                    --source environment --location PORELO_ACCEPTANCE_TOKEN --json
                echo "$1 exit $?"
            }
            declare_one acceptance-first PERSON
            declare_one acceptance-second PERSON
            declare_one acceptance-task TASK:acceptance-task-one
            porelo credentials forget acceptance-first > /dev/null
            porelo credentials forget acceptance-task > /dev/null
            """
        Then its output contains "acceptance-first exit 0"
        And its output contains '"outcome":"COLLIDES"'
        And its output contains '"collidesWith":"acceptance-first"'
        And its output contains "acceptance-second exit 65"
        And its output contains "acceptance-task exit 0"

    Scenario: the account's ssh keys are named without being read
        When a script runs "porelo credentials keys"
        Then it exits zero
        And its output mentions one of "No SSH keys, .ssh/, SHA256:"
        And its output does not contain "PRIVATE KEY"

    Scenario: a host's keys are shown, and nothing is recorded without a fingerprint
        # The machine's own sshd: every machine this runs on has one, and no other host is reached.
        When a script runs "porelo credentials trust-host localhost"
        Then it exits zero
        And its output contains "localhost offers:"
        And its output contains "porelo credentials trust-host localhost --fingerprint"

    Scenario: a fingerprint the host does not offer records nothing
        When a script runs "porelo credentials trust-host localhost --fingerprint SHA256:porelo-acceptance-not-a-key"
        Then it exits non-zero
        And its output contains "offers no key with that fingerprint right now"
        And its output contains "Nothing was recorded"

    Scenario: git gets the token for an https remote by what it needs, with no name given
        # Asked through git itself, which runs the helper chain the way a fetch does, rather than
        # through an imitation of its protocol. The token is public by construction.
        Given a vault of this scenario's own, unlocked with the passphrase "acceptance"
        When a script runs:
            """
            printf 'a-token-for-the-acceptance-run' | porelo credentials declare --id acceptance-forge --instance git@https://forge.invalid/ --holder PERSON --kind token --account acceptance --json >/dev/null
            printf 'protocol=https\nhost=forge.invalid\n\n' \
                | git -c credential.helper="$(command -v porelo) vault credential --for https://forge.invalid/" credential fill
            """
        Then it exits zero
        And its output contains "password=a-token-for-the-acceptance-run"

    Scenario: a credential declared against the vault is ready, and forgetting it leaves the value
        # The secret is read on standard input and stored with its record in one update.
        Given a vault of this scenario's own, unlocked with the passphrase "acceptance"
        When a script runs:
            """
            porelo credentials forget acceptance-acme >/dev/null 2>&1
            printf 'a-token-for-the-acceptance-run' | porelo credentials declare --id acceptance-acme \
                    --instance git@https://forge.invalid/acme/ --holder PERSON --kind token \
                && porelo credentials check --no-connect https://forge.invalid/acme/x.git \
                && porelo credentials forget acceptance-acme
            """
        Then it exits zero
        And its output contains "ready"
        And its output contains "still in the vault"
        And its output does not contain "a-token-for-the-acceptance-run"
