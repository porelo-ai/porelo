# app-cli

What the command line's areas share at the terminal, in its own package `org.fuin.porelo.app.cli`: the error lines
(`CliErrors`), the version (`PoreloVersion`), the console's text and input (`TerminalText`, `StandardInput`) and the
suggestions for a mistyped name (`Suggests`).

- Depends on `app-kernel` only among the app modules; `app-base` and the areas that print depend on it.
