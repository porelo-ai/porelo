# app-mailbox

A task's mailbox and the adapters messages pass through, in its own package `org.fuin.porelo.app.mailbox`: the
mailbox and its message files (`Mailbox`, `Mailboxes`, `MessageFile`), and the transports and filters installed for
the account (`TransportDirectory`, `TransportContracts`, `FilterDirectory`, `FilterContracts`).

- Depends on `app-kernel` only among the app modules; the areas that deliver or read messages depend on it.
