# app-messaging

The command line's and the daemon's area for messages and their conversation, in its own package `org.fuin.porelo.app.messaging`. It is one
layer of the `porelo` executable, which [app](../app/README.md) assembles; it is not a program of its own.

- Daemon methods: `MessagingMethods`; their contract is `Messaging` in
  [porelo-contracts](https://github.com/porelo-ai/porelo-contracts). File locations: `MessagingPaths`.
- Depends on `app-base` and `app-model`, never on `app-vault` or `app-egress`, as AGENTS.md's area table sets out.
