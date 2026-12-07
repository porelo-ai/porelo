@slow @pr-review
Feature: A forge credential is stored by one sign-in

    The person signs in at a forge instance with the grant its adapter names, instead of pasting a token.
    The adapter is the stub forge adapter, which serves the review service's optional function sign-in from
    its answers file; the forge's authorization side is a stub authorization server on loopback that grants
    a device sign-in a token. The instance's address is the stub git forge's. No token appears in any line
    the sign-in writes.

    Scenario: a sign-in stores a confirmed credential named after the account, and a task writes under it
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And the stub git forge serves pull requests to the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        And the credentials hold the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "stub-forge-git" for the instance "git@{forge}/" of kind "token"
        And at the stub forge the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is the token of "porelo-reviewer"
        And a stub authorization server grants the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" to a device sign-in
        And the stub forge adapter grants a sign-in at "{forge}/" from the stub authorization server
        And the account's settings name the client "stub-client" for the instance "{forge}/"
        And a daemon of this scenario's own
        And the scenario's vault is open to its daemon
        When the person signs in at the instance "stub-forge@{forge}/"
        Then it exits zero
        And its output contains "porelo-reviewer"
        And its output contains "confirmed"
        And its output does not contain the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        When a script runs "porelo credentials list"
        Then its output contains "porelo-reviewer-127-0-0-1"
        And its output contains "Holder:     Person"
        Given a guarded project called "signed" whose upstream is "{forge}/shop/app"
        And the stub forge has the pull request "{forge}/shop/app/pull/60", opened by "octocat"
        And in its next run the stub agent submits "submitted-comment.sarif.json"
        When the task "reviewer" is run by the stub agent with the rights "reply, openThreads" at "{forge}/shop/app/pull/60"
        Then it exits zero
        When the owner account releases what the task "reviewer" holds
        Then the stub forge's write log for "{forge}/shop/app/pull/60" shows "comment"
        And every write in the stub forge's log for "{forge}/shop/app/pull/60" went out under "porelo-reviewer"
        And no log the task left contains the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        And a script runs "porelo task remove {task} --force" about the task

    Scenario: a sign-in keeps the id the person names
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And the stub git forge serves pull requests to the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        And at the stub forge the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is the token of "porelo-reviewer"
        And a stub authorization server grants the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" to a device sign-in
        And the stub forge adapter grants a sign-in at "{forge}/" from the stub authorization server
        And the account's settings name the client "stub-client" for the instance "{forge}/"
        And a daemon of this scenario's own
        And the scenario's vault is open to its daemon
        When the person signs in at the instance "stub-forge@{forge}/" with "--id my-forge"
        Then it exits zero
        And its output contains "my-forge"
        When a script runs "porelo credentials list"
        Then its output contains "my-forge"
        And its output contains "Holder:     Person"

    Scenario: a denied grant exits non-zero and stores nothing
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And the stub git forge serves pull requests to the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        And a stub authorization server denies a device sign-in
        And the stub forge adapter grants a sign-in at "{forge}/" from the stub authorization server
        And the account's settings name the client "stub-client" for the instance "{forge}/"
        And a daemon of this scenario's own
        And the scenario's vault is open to its daemon
        When the person signs in at the instance "stub-forge@{forge}/"
        Then it exits non-zero
        When a script runs "porelo credentials list"
        Then its output does not contain "porelo-reviewer"
        And its output does not contain "127-0-0-1"
        And its output does not contain "stub-forge"

    Scenario: an account that differs exits non-zero and stores nothing
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And the stub git forge serves pull requests to the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        And at the stub forge the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is the token of "porelo-reviewer"
        And a stub authorization server grants the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" to a device sign-in
        And the stub forge adapter grants a sign-in at "{forge}/" from the stub authorization server
        And the account's settings name the client "stub-client" for the instance "{forge}/"
        And a daemon of this scenario's own
        And the scenario's vault is open to its daemon
        When the person signs in at the instance "stub-forge@{forge}/" with "--account somebody-else"
        Then it exits non-zero
        When a script runs "porelo credentials list"
        Then its output does not contain "porelo-reviewer"

    Scenario: an instance without a client id in the settings is refused, naming the setting
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And the stub git forge serves pull requests to the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        And a stub authorization server grants the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" to a device sign-in
        And the stub forge adapter grants a sign-in at "{forge}/" from the stub authorization server
        And a daemon of this scenario's own
        And the scenario's vault is open to its daemon
        When the person signs in at the instance "stub-forge@{forge}/"
        Then it exits non-zero
        And its output contains "sign_in.clients"

    Scenario: an adapter without a sign-in is refused by name, naming the paste
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And the stub git forge serves pull requests to the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        And the stub forge adapter does not serve "sign-in"
        And a daemon of this scenario's own
        And the scenario's vault is open to its daemon
        When the person signs in at the instance "stub-forge@{forge}/"
        Then it exits non-zero
        And its output contains "stub-forge"
        And its output contains "porelo credentials declare"
