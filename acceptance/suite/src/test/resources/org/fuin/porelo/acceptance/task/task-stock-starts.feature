@slow
Feature: Starts that draw from a stock of keys certified ahead each make their task

    A program that works through several offers starts one task per offer, each drawing a key the person
    certified ahead. The key the draw keeps in the vault under the task's name is that task's own, so no start
    is refused for the name of the task it makes, and two starts at once never draw the same key. A key draws
    only for a start its release covers: a start in a repository the keys left are not released for spends none.

    Scenario: three starts at once from a stock of three keys make three tasks
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a project called "stocked" of class "guarded" with a file in it
        When 3 tasks are started at once in "stocked" for the stub agent from a stock certified ahead

    Scenario: a start outside the release spends no key, and one inside a later release starts
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a project called "released" of class "guarded" with a file in it
        And a daemon of this scenario's own
        When one key of "released" is certified ahead to read the whole project only
        Then a start in "released" from its stock is refused as not released, spending no key
        When one key of "released" is certified ahead for its repository too
        Then a start in "released" from its stock makes its task
