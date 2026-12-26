# app-kernel

The locations and the values every area of the command line and the daemon shares, in its own package
`org.fuin.porelo.app.kernel`: `PoreloPaths` with each area's paths and the small values two or more areas pass between
them. It names no picocli, writes no file and starts no process.

- Depends on `app-account` alone among the app modules, and there on values only; `app-signing` does not
  need it, every other app module depends on it.
