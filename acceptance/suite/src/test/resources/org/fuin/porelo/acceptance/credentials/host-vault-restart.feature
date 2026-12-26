Feature: A host's vault stays open while porelod restarts

    Only the person's key on their own computer opens a host's vault. An end of porelod must not shut it, and a lock
    must shut it for good, whether porelod runs or not. The 32 bytes stand in for the share the person's key gives.

    Background:
        Given a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And a terminal on the machine
        And a script runs:
            """
            porelo vault lock && rm -f "$PORELO_VAULT" "$PORELO_VAULT".* && echo "no vault is left"
            """
        And a daemon of this scenario's own
        And a script runs:
            """
            share=$(mktemp); head -c 32 /dev/urandom > "$share"
            porelo vault init --share-stdin < "$share"; echo "init exit: $?"
            rm -f "$share"
            """
        Then its output contains "init exit: 0"

    Scenario: a stop, a restart and a crash of porelod leave the vault open
        When a script runs "porelo vault status; echo status: $?"
        Then its output contains "status: 0"
        When the daemon's unit is stopped
        And the daemon is started again
        And a script runs "porelo vault status; echo status: $?"
        Then its output contains "status: 0"
        When the daemon crashes and systemd restarts it
        And a script runs "porelo vault status; echo status: $?"
        Then its output contains "status: 0"
        # The scenario's share is not left in the account's keyring.
        When a script runs "porelo vault lock; echo lock: $?"
        Then its output contains "lock: 0"

    Scenario: a lock while porelod runs is not undone by its restart
        When a script runs "porelo vault lock; echo lock: $?"
        Then its output contains "lock: 0"
        When the daemon's unit is stopped
        And the daemon is started again
        And a script runs "porelo vault status; echo status: $?"
        Then its output contains "status: 3"

    Scenario: a lock while no porelod runs is not undone by its start
        When the daemon's unit is stopped
        And a script runs "porelo vault lock; echo lock: $?"
        Then its output contains "lock: 0"
        When the daemon is started again
        And a script runs "porelo vault status; echo status: $?"
        Then its output contains "status: 3"

    Scenario: a vault file put in the place of the opened one stays shut
        When the daemon's unit is stopped
        And a script runs:
            """
            mv "$PORELO_VAULT" "$PORELO_VAULT.first"
            share=$(mktemp); head -c 32 /dev/urandom > "$share"
            porelo vault init --share-stdin < "$share" >/dev/null 2>&1
            rm -f "$share"; [ -f "$PORELO_VAULT" ] && echo "another vault is there"
            """
        Then its output contains "another vault is there"
        When the daemon is started again
        And a script runs "porelo vault status; echo status: $?"
        Then its output contains "status: 3"
        When a script runs:
            """
            mv "$PORELO_VAULT.first" "$PORELO_VAULT"; porelo vault status; echo "the first vault again: $?"
            """
        Then its output contains "the first vault again: 3"
