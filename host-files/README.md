# host-files

Host files read only when root controls their whole path (`RootOwnedFile`, `RootOwnedAuthority` for a CA bundle),
and where AppArmor's lock on a task's sockets holds (`AppArmorProfile`). The classes keep wire's package,
`org.fuin.porelo.wire`, depend on [wire](../wire/README.md) alone and use package-private parts of its
`SystemProgram`, which works on the class path only; the module is not published.

Licensed under [Apache-2.0](LICENSE), as the classes were in wire.
