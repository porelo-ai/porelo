# Why you should use Porelo: a guide for corporate security

This guide is for the person who decides whether a coding agent may run in an organization. It answers the usual security questions and states where Porelo does not help.

## The problem Porelo solves

A coding agent reads and changes files, runs commands, and sends workspace content to a model provider. Normally, its safety depends on **its own configuration**, which the developer controls — and that is why many organizations refuse coding agents.

- **Enforcement moves outside the agent.** Porelo runs the agent in a hardened, rootless container. The project's configuration and the person running Porelo control its network, credentials, and outputs from outside, so how the agent is configured no longer matters.
- **Porelo holds the agent, not the developer.** The developer controls Porelo on their own machine. Holding the developer requires device policy, as for any other software.

## The questions, answered

### Which data does the agent process, and where does it go?

- **One repository only:** the agent sees a single repository cloned inside its container — not the home directory, other projects, ssh keys, or credentials. No private key or agent socket enters the container; the gate (the host-side relay for Git pushes) pushes using what the vault lends it.
- **Prompts and workspace content:** these go to the model provider and to whatever destinations the task is allowed to reach.

### Does it use only the approved AI services?

- **Outgoing network is denied by default.** A task resolves only the names its agent and provider need plus what the project's `egress` allows; the upstream repository is reached by the gate on the host, never from a container. Any other provider is unreachable regardless of how the agent is configured.
- **Provider choice is per task.** The person starting a task chooses the provider. Porelo keeps no organization-wide list of approved providers; restricting that is a matter of device policy.
- **The agent never holds a provider credential.** A broker on the host adds the real key. The container holds a token worthless elsewhere, cannot mint its own, and never sees a credential in an answer. See [authentication](credentials.md).
- **Signed organization projects.** An organization project's configuration is signed by its admins and checked at each start on every machine. A project on one machine alone is judged by nobody and belongs to that person. The built-in project `default` has fixed settings.

### Telemetry, crash reports, analytics?

- **Blocked by default:** any host name that is not allowed does not resolve.
- **Visible in one run:** run `porelo task logs` to see every host name a task asked for, allowed or refused, and which endpoints an agent tried to contact.

### Can it be locked down so a developer cannot override it?

- **The agent, yes.** Nothing inside the container can widen its network, take a credential, or push past the gate.
- **The developer, no.** A developer can choose the provider, allow a repository its own settings in `default`, allow a blocked connection, widen a running task's network, give one run a credential, or run the agent without Porelo. Requiring Porelo is a matter of device policy.

### Does the agent get more rights than today's tools?

No — it gets fewer rights:

- No host access and no real credentials.
- Only allowed network destinations.
- In a `guarded` project, every change is reviewed before it leaves.
- Anything the agent starts (such as a browser or a language server) runs inside the same container. Only [the containers a build starts](security.md#the-containers-a-build-starts) run beside it, from images the project names, with no network but one between themselves.

### Approval per command, or none?

Porelo is built for agents running without per-command approval; the container replaces it. A person stays in control at three points the agent cannot switch off:

1. **The gate.** In a `guarded` project, work leaves only after a person reviews it, riskiest changes first. `offline` work never leaves, while an `online` project's gate passes the task's own branch on at once by choice. See [security classes](security.md).
2. **Clearance prompts.** A connection to an address not yet allowed waits for a person, unless the task refuses such connections (as every task in `default` does).
3. **The message filter.** Messages between agents pass fixed rules (not another model) that hold back encoded payloads, credentials, and similar content. A person can still deliver a refused message, and that decision is recorded.

### Prompt injection

Porelo **does not stop an agent from reading** untrusted content — web pages, READMEs, dependencies, or logs. Instead, **it limits what an injected agent can do:**

| Concern | In Porelo |
|---|---|
| Trust boundary | the container; credentials stay on the host |
| Tool gating | network denied by default; names only from the agent's and provider's needs and the project's configuration |
| Confirmation before network access | a clearance prompt for an address not yet allowed; an undeclared name does not resolve |
| Human in the loop on exfiltration | the gate for code, the filter for messages |

**What remains:** data sent to an allowed destination — above all the model provider, and any MCP server the project names. [How far a task can get](reach.md) lists every bound and every gap.

### Tool poisoning and MCP rug pulls

**Porelo limits the damage and names a changed tool, but does not judge what a tool says.**

- A poisoned tool cannot take a credential, reach an undeclared host, or — in a `guarded` project — slip a change past gate review.
- For a server under `mcp_servers`, `porelo task status` names every tool that changed while the task ran, and a journal holds each call without its arguments. A task lists and calls only what the project file releases and its start was granted; a changed tool under a released name is not held back, and a misleading description goes unnoticed.
- A server over stdio inside the container, or one entered under `credentials` as a plain destination, is not read. Porelo cannot detect that it is an MCP server.

See the [FAQ](faq.md#how-is-porelo-protected-against-tool-poisoning-an-mcp-servers-rug-pull).

## What Porelo does not do

- **It does not replace device management.** An agent run outside Porelo is unprotected, and the developer controls Porelo on their own machine.
- **It does not keep a list of approved providers.** The provider is chosen per task.
- **It does not stop prompt injection.** It limits the consequences.
- **It does not judge MCP tool definitions.** It only compares them with the list before.
- **It does not limit spending.** A task can use whatever the provider account allows.
- **It works only with providers Porelo can broker:** an API key, or a subscription sign-in that the broker [renews on the host](credentials.md#a-sign-in-that-ends-renewed-on-the-host).

## In one sentence

Porelo lets an organization allow a capable coding agent without trusting its configuration: the agent runs in a box it cannot change, credentials never enter it, the network is closed by default, and in a `guarded` project nothing leaves without a person's review.
