# app-task

The command line's and the daemon's area for tasks, in its own package `org.fuin.porelo.app.task`. It is one
layer of the `porelo` executable, which [app](../app/README.md) assembles; it is not a program of its own.

- Daemon methods: `TaskMethods`; their contracts are `TaskControl` (the core), `TaskHistory`, `TaskReports`, `TaskFiles`,
  `TaskCertificates` and `TaskCare` in [porelo-contracts](https://github.com/porelo-ai/porelo-contracts). File locations: `TaskPaths`.
- Depends on `app-base`, `app-model`, `app-agents`, `app-identity`, `app-certify`, `app-vault`, `app-messaging`, `app-egress` and `app-export`, as AGENTS.md's area table sets out.
