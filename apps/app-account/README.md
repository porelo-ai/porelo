# app-account

What a command needs of the account it runs under, in its own package `org.fuin.porelo.app.account`: its settings, where
its files lie, the names and addresses it reads, its locks, its input, git asked about the person's own checkout, the
ssh hosts it trusts, the public keys its ssh agent serves, the vault's connection to the daemon and its held share, the
organization's forge with the adapters that serve it, a forge's credential from its declaration to its loan to git, the
renewal of a sign-in, and the project it proposes from a checkout through the installed build-tool adapters.

- It depends on no app module, and on none of the container runtime, the shield, the gate, the supervisor or the agents, so that
  a program for a machine without a container runtime can be built on it.
- Every other app module may depend on it.
