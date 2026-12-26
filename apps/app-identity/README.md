# app-identity

The command line's area for a person's identity, in its own package `org.fuin.porelo.app.identity`: `porelo identity`, which makes,
shows, renews and revokes the person's keys and card, and `porelo credentials trust-host`. It is a layer of the `porelo` executable,
which [app](../app/README.md) assembles; it is not a program of its own.

- It depends on `app-account`, `app-kernel`, `app-base` and `app-model` among the app modules, never on `app-vault`, which uses it, and reaches the
  organization through [organization/access](../../organization/access/README.md).
- Its answers are a contract the interface reads: field names, reasons and exit codes change only by agreement.
