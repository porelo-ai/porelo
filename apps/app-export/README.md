# app-export

The command line's and the daemon's area for sending the event log's lines about a task's life and its numbers to the
collectors a person names, in its own package `org.fuin.porelo.app.export`. It is one layer of the `porelo` executable,
which [app](../app/README.md) assembles; it is not a program of its own.

- It has no daemon methods: destinations are chosen in the command line alone. `porelod` runs its `ExportSender`.
- Lines leave as log records, ended runs as spans and their numbers as metrics, each with a position of its own.
- It reads the event log and nothing of a task, and is apart from Porelo's own telemetry; what is sent is in
  [the documentation](../../doc/telemetry.md#sending-task-records-to-a-collector).
- Depends on `app-base`, `app-cli` and `app-kernel` and no other area.
