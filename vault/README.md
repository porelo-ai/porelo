# vault

The credential store, and the brokers that use secrets without handing them out. A secret never enters a task.
`org.fuin.porelo.vault.oauth` signs in to an authorization service and buys and renews its tokens, for a login kept in the store.
