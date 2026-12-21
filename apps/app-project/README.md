# app-project

The command line's and the daemon's area for projects, following, backups and clearing, in its own package `org.fuin.porelo.app.project`. It is one
layer of the `porelo` executable, which [app](../app/README.md) assembles; it is not a program of its own.

- Daemon methods: `ProjectMethods`; their contract is `20-project`, the function `Projects`, in
  `tasks-contract/src/main/resources/varlink/org.fuin.porelo.Tasks1/`. File locations: `ProjectPaths`.
- Depends on `app-task` and `app-messaging`, as AGENTS.md's area table sets out.
- Also the gathered `host push` and `host pull`, which run Git against the central forge; the command line adds
  them to the `host` group.
