# wire

The records that cross a boundary between processes, the host and a task and that the statically linked hooks read:
the limits line (`LimitFactors`), a task's sidecar, the helper's pid record, the reader's event file, the interfaces a task's firewall stands on (`EgressInterfaces`), the account's
directories, the check of a system program and the socket files: `SocketContext` labels a socket so a task container
may connect to it under SELinux, and `LiveSocket` refuses to bind over a socket something still answers on. It also
holds what starting another program needs on each system: who may write to it (`ProgramWriters`), a folder closed to
the account alone (`OwnerOnlyFolder`), its bound of memory (`BoundedCommand`) and its process group (`ProcessGroup`).
A program that runs on Windows brings `WindowsCalls`, since this module makes no foreign call. It reads
and writes JSON with `porelo-contracts-base` and depends on nothing else of Porelo's.

What every adapter shares is in [wire-adapter](../wire-adapter/README.md), the contracts and the HTTP library that
carries them in [porelo-contracts](https://github.com/porelo-ai/porelo-contracts).
A task's records and the host files read under root's control keep this package but live in
[task-records](../task-records/README.md) and [host-files](../host-files/README.md), which are not published.

Licensed under [Apache-2.0](LICENSE), unlike most of this repository, so that an ecosystem adapter of any license can build on it.
