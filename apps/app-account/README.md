# app-account

What a command needs of the account it runs under, in its own package `org.fuin.porelo.app.account`: its settings, where
its files lie, the names and addresses it reads, its locks, its input, and the vault's connection to the daemon.

- It depends on no app module, and on none of the container runtime, the shield, the gate, the supervisor or the agents, so that
  a program for a machine without a container runtime can be built on it.
- Every other app module may depend on it.
