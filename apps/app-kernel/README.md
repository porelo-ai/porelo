# app-kernel

The locations and the values every area of the command line and the daemon shares, in its own package
`org.fuin.porelo.app.kernel`: `PoreloPaths` with each area's paths, the account's configuration and the small values
two or more areas pass between them. It names no picocli, writes no file and starts no process.

- Depends on no app module; every app module depends on it.
