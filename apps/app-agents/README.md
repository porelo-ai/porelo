# app-agents

The command line's and the daemon's area for agents and providers, in its own package `org.fuin.porelo.app.agents`. It is one
layer of the `porelo` executable, which [app](../app/README.md) assembles; it is not a program of its own.

- Daemon methods: `AgentMethods`; their contract is `Agents` in
  [porelo-contracts](https://github.com/porelo-ai/porelo-contracts). File locations: `AgentPaths`.
- Depends on `app-base` and no other area, as AGENTS.md's area table sets out.
