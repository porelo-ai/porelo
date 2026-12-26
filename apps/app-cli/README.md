# app-cli

What the command line's areas share at the terminal, in its own package `org.fuin.porelo.app.cli`: the error lines
(`CliErrors`), the version (`PoreloVersion`), the console's text (`TerminalText`), the
suggestions for a mistyped name (`Suggests`), and the two calls that `porelo` and `porelo-client` both answer:
`settings` (`SettingsCommand`) and git's credential protocol (`VaultCredentialCommand`).

- Depends on `app-account` only among the app modules; the areas that print depend on it.
