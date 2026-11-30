# app-gate

The command line's and the daemon's area for the gate and review, in the package `org.fuin.porelo.app` like every area. It is one
layer of the `porelo` executable, which [app](../app/README.md) assembles; it is not a program of its own.

- Daemon methods: `GateMethods`; their contract is `35-gate` in
  `wire/src/main/resources/varlink/org.fuin.porelo.Tasks1/`. File locations: `GatePaths`.
- Depends on `app-messaging`, as AGENTS.md's area table sets out.

`ScannerImports` runs on a caller-owned background thread and imports reports through a bounded Porelo worker; it has no daemon wiring.
