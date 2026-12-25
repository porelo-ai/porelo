Feature: The shield commands

    What a task may reach, and what happened when it tried.

    Scenario Outline: every shield command answers for itself
        When a script runs "porelo shield <command> --help"
        Then it exits zero

        Examples:
            | command   |
            | read      |
            | watch     |
            | serve     |
            | subscribe |
            | sets      |
            | egress    |

    Scenario: the curated sets are readable without a project
        When a script runs "porelo shield sets"
        Then it exits zero

    Scenario: an unknown set name stops rather than being ignored
        When a script runs "porelo shield egress --add-set no-such-set --dry-run"
        Then it exits non-zero

    Scenario: subscribing to a watcher that is not there says where it looked
        When a script runs "porelo shield subscribe --socket /tmp/porelo-acceptance-no-watcher.sock --count 1"
        Then it exits non-zero
        And its output contains "nothing answers at /tmp/porelo-acceptance-no-watcher.sock"
