# The elevator pitch

![An AI coding agent in a locked cage on your machine: it cannot leave, it holds no key, it reaches only the hosts named for it, and in the default class its work leaves only as a branch you approve](images/porelo-pitch.svg)

You want to explain Porelo in a few sentences you can remember rather than read out. Start with the one
sentence; use the rest when someone asks.

## In one sentence

Porelo lets AI coding agents work on your code without letting them reach anything else: each agent runs in a
container it cannot leave, holds no credential, and sends its work back as a branch you review.

## In thirty seconds

You want a quick overview for someone who has half a minute. AI coding agents are useful, and by default they
run with your rights: your keys, your network, and your repositories.

- **Isolated container:** Porelo puts each agent in a rootless container it cannot leave, working on its own
  copy of your repository.
- **No credentials inside:** the agent never holds a key or token; Porelo attaches credentials outside the
  container, on the way out, and only for the provider they belong to.
- **Declared network only:** the task reaches only the hosts declared for it, and everything else is refused.
- **Reviewed work:** in the default class, work comes back only as a branch you look at and approve.

Porelo installs with apt or dnf as one native program and works with any agent.

## For a developer

You want to keep the agent you like and stop watching every step it takes. It runs in a container with its own
copy of the repository, so it can try anything there without touching your working tree, your SSH folder, or
your other projects.

When the agent finishes, its work waits as a branch:

- Run `porelo gate checkout` to open the branch and read the changes.
- Run `porelo approve` to bring a checkout task's work back as its own branch (`porelo/<task>` unless the
  project names another).
- Run `porelo gate approve` to forward a followed repository's work to its `upstream`.

See [Getting started](getting-started.md).

## For a security officer

You want to know what enforces the boundary. Enforcement does not live in the agent:

- **Rootless container:** every Linux capability is dropped except the two Porelo's own session needs, and the
  agent holds none.
- **Restricted egress:** any name the project did not declare does not resolve, and a declared host is
  reachable on ports 80 and 443 only.
- **Vault-backed credentials:** the container holds a stand-in token; a proxy outside the container swaps it
  for the real credential, which stays in an encrypted vault on the machine.
- **Explicit approval:** a reach for anything undeclared is blocked and asks a person.

What Porelo does not close—above all what the model provider sees—is stated as plainly on
[How far a task can get](reach.md). See [Porelo in a company](corporate-security.md).

## For a manager

You want your developers to use AI coding agents on real code without handing them the keys to everything
else.

- A person decides what leaves the machine.
- The agent's reach is written down per project.
- Porelo runs on the Linux machines you already have, installed like any other package.

## The questions that follow

### Why not just Docker?

A container alone keeps the agent's files apart and little more: the agent still needs a credential inside it,
and its network reaches whatever your computer does. Porelo adds what a container lacks: no credential inside, a
resolver and firewall of the task's own that let through only declared hosts, and a gate between the task and
your upstream.

### Can the agent be talked into something?

Yes. Anything that reads text outsiders wrote can be misled, and Porelo does not try to detect it. Instead, it
bounds what a convinced agent is worth: what it can reach, hold, spend, and produce. See
[How far a task can get](reach.md).

### Does my code leave the machine?

To the model provider, yes: an agent sends what it reads to its provider, and no security class closes that.
To anywhere else, code reaches only the hosts the project declares.

### Which agents?

Any agent. Each comes as a package of its own, so another agent can be added without
a new release of Porelo.

### Where does it run?

On Linux: Debian, Ubuntu, Fedora, and RHEL 10. Porelo relies on kernel machinery that a macOS or Windows computer
keeps on the far side of a virtual machine. So on Windows it runs in WSL, and on a Mac with Apple silicon in a Linux VM
that Lima starts.

### Does every change need my approval?

In the default class, `guarded`, yes. A project can choose `offline`, where work stays on the machine, or
`online`, where the task's branch goes on at once and any review happens afterward. See
[Security classes](security.md).
