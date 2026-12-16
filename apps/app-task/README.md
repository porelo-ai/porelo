# app-task

The command line's and the daemon's area for tasks, in its own package `org.fuin.porelo.app.task`. It is one
layer of the `porelo` executable, which [app](../app/README.md) assembles; it is not a program of its own.

- Daemon methods: `TaskMethods`; their contract is `15-task` in
  `tasks-contract/src/main/resources/varlink/org.fuin.porelo.Tasks1/`. File locations: `TaskPaths`.
- Depends on `app-base`, `app-model`, `app-agents`, `app-vault`, `app-messaging` and `app-egress`, as AGENTS.md's area table sets out.
