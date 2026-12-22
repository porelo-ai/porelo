Feature: The shield commands

    What a task may reach, and what happened when it tried.

    Scenario Outline: every shield command answers for itself
        When a script runs "porelo shield <command> --help"
        Then it exits zero

        Examples:
            | command   |
            | read      |
            | watch     |
            | dns       |
            | subscribe |
            | sets      |
            | egress    |

    Scenario: the curated sets are readable without a project
        When a script runs "porelo shield sets"
        Then it exits zero

    Scenario: an unknown set name stops rather than being ignored
        When a script runs "porelo shield egress --add-set no-such-set --dry-run"
        Then it exits non-zero

    Scenario: the resolver's configuration for a project is written without starting a resolver
        Given a project called "resolved" of class "guarded" with a file in it
        When a script runs:
            """
            dir=$(mktemp -d)
            # Only the configuration is written: nothing enters the process, so its start instant is
            # carried as given and never compared.
            porelo shield dns --project resolved --pid 1 --pid-started 1970-01-01T00:00:00Z --allow example.org --config-only "$dir/dns.conf"
            # The names that may resolve are in a servers file beside it, the one part dnsmasq re-reads.
            grep -c '^server=/example.org/' "$dir/dnsmasq.servers" | sed 's/^/example.org is served: /'
            rm -rf "$dir"
            """
        Then it exits zero
        And its output has a line matching "config +/.*/dns\.conf"
        And its output does not contain "example.org is served: 0"

    Scenario: subscribing to a watcher that is not there says where it looked
        When a script runs "porelo shield subscribe --socket /tmp/porelo-acceptance-no-watcher.sock --count 1"
        Then it exits non-zero
        And its output contains "nothing answers at /tmp/porelo-acceptance-no-watcher.sock"
