# app-messaging

The command line's and the daemon's area for messages and their conversation, in its own package `org.fuin.porelo.app.messaging`. It is one
layer of the `porelo` executable, which [app](../app/README.md) assembles; it is not a program of its own.

- Daemon methods: `MessagingMethods`; their contract is `45-messaging` in
  `tasks-contract/src/main/resources/varlink/org.fuin.porelo.Tasks1/`. File locations: `MessagingPaths`.
- Depends on `app-base` and `app-model`, never on `app-vault` or `app-egress`, as AGENTS.md's area table sets out.
