# wire

The records that cross a boundary between processes, the host and a task and that the statically linked hooks read:
`Json`, the limits line (`LimitFactors`), a task's sidecar, the helper's pid record, the reader's event file, the
account's directories and the check of a system program. It depends on nothing of Porelo's.

The varlink transport is in [wire-varlink](../wire-varlink/README.md), the adapter protocol in
[wire-adapter](../wire-adapter/README.md) and the daemon's contract in [tasks-contract](../tasks-contract/README.md).
A task's records and the host files read under root's control keep this package but live in
[task-records](../task-records/README.md) and [host-files](../host-files/README.md), which are not published.

Licensed under [Apache-2.0](LICENSE), unlike most of this repository, so that an ecosystem adapter of any license can build on it.
