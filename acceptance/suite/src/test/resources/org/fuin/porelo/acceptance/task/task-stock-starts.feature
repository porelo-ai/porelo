@slow
Feature: Starts that draw from a stock of keys certified ahead each make their task

    A program that works through several offers starts one task per offer, each drawing a key the person
    certified ahead. The key the draw keeps in the vault under the task's name is that task's own, so no start
    is refused for the name of the task it makes, and two starts at once never draw the same key.

    Scenario: three starts at once from a stock of three keys make three tasks
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a project called "stocked" of class "guarded" with a file in it
        When 3 tasks are started at once in "stocked" for the stub agent from a stock certified ahead
