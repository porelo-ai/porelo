# app-certify

Certifying a task's key with the person's own agent, in its own package `org.fuin.porelo.app.certify`: the checks a certificate is held
to, the signing through the agent here, and the ssh connection over which a host asks for one. The task area and `porelo-client` use it;
it has no command and is not a program of its own.

- It depends on `app-account` and `app-identity` alone among the app modules, never on `app-task`, core's runtime or a container runtime.
- The agent is never forwarded: a host asks on its output, and what it asks for is checked here before anything is signed.
