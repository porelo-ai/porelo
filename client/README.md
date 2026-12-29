# client

`porelo-client`, the program that answers for the organization and for the person's identity on a machine without a
container runtime and without a daemon, in its own package `org.fuin.porelo.client`.

- It holds the same classes as `porelo` and no copies of them.
- Its calls are `org`, `identity`, `project`, `credentials trust-host`, `setup --organization`, `settings` and `task certify --host`,
  each answering as `porelo` does; `ClientAnswersTest`, `ClientChangesTest`, `ClientChangesRefusalsTest` and
  `ClientChangesCredentialsTest` compare the two programs.
- `vault credential` answers git with the token this program lends it; it is hidden, since git runs it and no person.
- It depends on none of the runtime, the shield, the gate, the supervisor, the daemon and the agents, directly or
  through another module; `ClientModulesTest` names every module it may reach.
- The native profile builds `target/porelo-client`.
