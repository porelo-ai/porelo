# Porelo

<img src="doc/images/crazy-chicken.svg" width="350" alt="Crazy chicken - just hatched">

> **Crazy chicken - just hatched.** Interfaces, formats and even the purpose may change any day. Use it only to try
> ideas, never to build on.

### Sandboxing AI agents in YOLO mode using Podman and native Java/GraalVM.

Porelo lets an AI agent work in YOLO mode - editing and deleting files, installing packages and running commands
without asking you first - and keeps your machine safe while it does.

- **A hardened, rootless container per agent**, with outbound network denied by default.
- **Real keys stay on the host**, in a credential vault.
- **A git checkpoint for every run.**
- **Live allow or deny decisions** through a desktop notification.
- **Interactive or unattended:** in a shell, or headless.
- **A Flutter client supervises the agents**, wherever they run :construction:

For example, a test in your repository fails and you ask Claude Code to fix it:

```sh
cd ~/src/my-repository
porelo task start --agent claude   # Claude Code starts in a container with this repository
porelo approve                     # afterwards: shows what it changed and asks before taking it
```

Only on your yes does its commit arrive in your checkout, as a branch of its own beside yours.

**Documentation: [porelo-ai.github.io/core](https://porelo-ai.github.io/core/)**, one chapter of
[all of Porelo's documentation](https://porelo-ai.github.io).

> [!NOTE]  
> **Porelo runs on Linux only.** The containment is kernel machinery — an nftables
> ruleset loaded into the container's network namespace, OCI hooks, user namespaces,
> the kernel keyring — none of which exists on macOS or Windows, where a container
> runtime would put all of it on the far side of a virtual machine.

## Supported providers and agents

<table>
<tr>
<td valign="top">

<table>
<tr><th>Provider</th><th>State</th></tr>
<tr><td><a href="https://docs.anthropic.com">Anthropic</a></td><td>:white_check_mark:</td></tr>
<tr><td><a href="https://openrouter.ai">OpenRouter</a></td><td>:white_check_mark:</td></tr>
<tr><td><a href="https://platform.openai.com">OpenAI</a></td><td>:white_check_mark:</td></tr>
<tr><td><a href="https://chatgpt.com">ChatGPT sign-in</a></td><td>:white_check_mark:</td></tr>
<tr><td><a href="https://ai.google.dev">Google</a></td><td>:white_check_mark:</td></tr>
<tr><td><a href="https://antigravity.google">Google sign-in</a></td><td>:white_check_mark:</td></tr>
<tr><td><a href="https://github.com/features/copilot">GitHub Copilot</a></td><td>:white_check_mark:</td></tr>
<tr><td><a href="https://docs.x.ai">xAI</a></td><td>:construction:</td></tr>
<tr><td><a href="https://z.ai">Zhipu</a></td><td>:construction:</td></tr>
</table>

</td>
<td valign="top">

<table>
<tr><th>Agent</th><th>State</th></tr>
<tr><td><a href="https://github.com/anthropics/claude-code">Claude Code</a></td><td>:white_check_mark:</td></tr>
<tr><td><a href="https://github.com/earendil-works/pi">Pi</a></td><td>:white_check_mark:</td></tr>
<tr><td><a href="https://github.com/openai/codex">Codex CLI</a></td><td>:white_check_mark:</td></tr>
<tr><td><a href="https://antigravity.google/cli">Antigravity CLI</a></td><td>:white_check_mark:</td></tr>
<tr><td><a href="https://github.com/github/copilot-cli">GitHub Copilot CLI</a></td><td>:construction:</td></tr>
<tr><td><a href="https://github.com/xai-org/grok-build">Grok Build</a></td><td>:construction:</td></tr>
<tr><td><a href="https://github.com/sst/opencode">OpenCode</a></td><td>:construction:</td></tr>
<tr><td><a href="https://github.com/can1357/oh-my-pi">Oh My Pi</a></td><td>:white_check_mark:</td></tr>
</table>

</td>
</tr>
</table>

## Getting started

The packages come for x86-64 and arm64 (aarch64); the same lines install either.
They name two sources, `releases` and `snapshots` (builds of `main`), and the newer version is installed: see
[snapshots](doc/getting-started.md#snapshots).

**Debian and Ubuntu**

```sh
sudo apt install -y ca-certificates curl gnupg
curl -fsSL https://fuinorg.jfrog.io/artifactory/api/security/keypair/porelo-packages/public -o /tmp/porelo.asc \
  && [ "$(gpg --show-keys --with-colons /tmp/porelo.asc | grep '^fpr:')" = 'fpr:::::::::BF27A2FA637F505CAFBE431768D19D175D904415:' ] \
  && sudo gpg --yes --dearmor -o /usr/share/keyrings/porelo.gpg < /tmp/porelo.asc \
  || echo "The key was not fetched or is not Porelo's, so none was stored." >&2
sudo tee /etc/apt/sources.list.d/porelo.list <<'EOF'
deb [signed-by=/usr/share/keyrings/porelo.gpg] https://fuinorg.jfrog.io/artifactory/porelo-dist-deb releases main
deb [signed-by=/usr/share/keyrings/porelo.gpg] https://fuinorg.jfrog.io/artifactory/porelo-dist-deb snapshots main
EOF
sudo apt update
sudo apt install -y porelo porelo-agent-claude
```

**Fedora and RHEL 10**

```sh
sudo dnf install -y curl gnupg2
curl -fsSL https://fuinorg.jfrog.io/artifactory/api/security/keypair/porelo-packages/public -o /tmp/porelo.asc \
  && [ "$(gpg --show-keys --with-colons /tmp/porelo.asc | grep '^fpr:')" = 'fpr:::::::::BF27A2FA637F505CAFBE431768D19D175D904415:' ] \
  && [ "$(grep -o 'BEGIN PGP' /tmp/porelo.asc | wc -l)" = 1 ] \
  && sudo install -m 644 /tmp/porelo.asc /etc/pki/rpm-gpg/RPM-GPG-KEY-porelo \
  || echo "The key was not fetched or is not Porelo's, so none was stored." >&2
sudo tee /etc/yum.repos.d/porelo.repo <<'EOF'
[porelo]
name=Porelo
baseurl=https://fuinorg.jfrog.io/artifactory/porelo-dist-rpm/releases
enabled=1
gpgcheck=0
repo_gpgcheck=1
gpgkey=file:///etc/pki/rpm-gpg/RPM-GPG-KEY-porelo

[porelo-snapshots]
name=Porelo snapshots
baseurl=https://fuinorg.jfrog.io/artifactory/porelo-dist-rpm/snapshots
enabled=1
gpgcheck=0
repo_gpgcheck=1
gpgkey=file:///etc/pki/rpm-gpg/RPM-GPG-KEY-porelo
EOF
sudo dnf install -y porelo porelo-agent-claude checkpolicy policycoreutils
sudo /usr/share/porelo/selinux/install-selinux-policy.sh
```

**Then, as the user who will run agents:**

```sh
porelo setup                  # hooks, the daemon, and the vault (asks for a passphrase twice)
porelo doctor                 # says what this machine still lacks, and what to do about each
porelo vault login claude     # the agent's own sign-in, stored in the vault - never in a container
cd ~/src/my-repository
porelo task start             # a task on this repository, in the built-in project 'default'
```

Porelo renews that sign-in on your machine. An API key
goes in with `porelo vault put anthropic --type api-key`. A project with settings of its own comes from your organization at each
start, or from a `project.yml` you write: see [the project file](doc/project-file.md).

**The window**, a graphical view of your tasks, is optional. On Linux it comes from the same repositories:
`sudo apt install porelo-frontend` or `sudo dnf install porelo-frontend`. On Windows, Porelo runs in a WSL
distribution (Ubuntu 26.04 or Debian 13; `wsl --install` alone gives Ubuntu 24.04, whose podman is too old), and the
window runs on Windows, as a ZIP or an MSIX: see [the window's chapter](https://porelo-ai.github.io/frontend/windows/)
for both and how to check them. On a Mac with Apple silicon, Porelo runs in a Linux VM that Lima starts: see
[macOS and Lima](doc/getting-started-details.md#macos-and-lima).

[Getting started](doc/getting-started.md) explains each step and what goes wrong without it.

## How it keeps an agent in its place

- **Fail-closed egress** — a default-deny firewall is loaded into the container's network namespace before the
  agent runs; if it cannot be loaded, the container does not start. A project names what its build may reach,
  e.g. `egress: {sets: [maven]}`, and nothing else resolves.
- **The key stays on the host** — the container holds a task-scoped stand-in token; a proxy swaps in the real
  credential on the way out, and a subscription sign-in is renewed on the host. No task holds a key for git.
- **Work leaves only through the gate** — a task pushes to a gate on the host; in a `guarded` project nothing
  reaches your repository until you approve it, and an `online` one passes only the task's own branch on.
- **Nothing to escalate to** — a rootless container, every capability dropped but the two Porelo's own session needs, none for the agent, `no-new-privileges`.
- **An agent is a package** — its own `.deb`/`.rpm` with its CLI pinned by checksum; Porelo names no agent in its
  code.

> Porelo is inspired by [Terok AI](https://github.com/terok-ai/terok) — not a fork and not a port, but it owes that
project a great deal: the architecture, and a lot of hard-won knowledge about how podman, nftables and D-Bus actually
behave. Big kudos to its developers. If you are more at home in Python, use it. It's a cool project!
Why build this rather than use it? See [why](doc/why.md)

## Documentation

The pages of this repository's chapter on [the site](https://porelo-ai.github.io/core/), readable here as well:

- [How it works](doc/how-it-works.md) — tasks, projects, the gate, the vault and egress, and a glossary
- [Commands](doc/commands.md) — every command, and what to type for a given job
- [The project file](doc/project-file.md) — everything a `project.yml` can say
- [Security](doc/security.md), [what a task can reach](doc/reach.md) and [credentials](doc/credentials.md) — how
  an agent is kept in its place
- [For whoever decides whether an agent may run in an organization](doc/corporate-security.md)
- [Running it](doc/running.md) — preparing a machine, the daemon, your own tooling in a task
- [FAQ](doc/faq.md), [ways of working](doc/way-of-working.md), and
  [the host's own forge](https://github.com/porelo-ai/porelo-host/blob/main/doc/local-forge.md)
- [Adding an agent](agents/README.md#onboarding-a-new-agent), [requirements](https://github.com/porelo-ai/porelo/issues),
  [building from source](doc/build.md)
- [Contributing](CONTRIBUTING.md), and [reporting a vulnerability](SECURITY.md)

## Modules

What each Maven module is, in a few sentences of its own:

- [bom](bom/README.md), [wire](wire/README.md), [wire-adapter](wire-adapter/README.md),
  [task-records](task-records/README.md), [host-files](host-files/README.md), [core](core/README.md),
  [core-file](core-file/README.md), [core-process](core-process/README.md), [testing](testing/README.md) - the
  versions, the records that cross a boundary, what every adapter shares, a task's records, the host files read under
  root's control, the domain records, the project file's format, starting and hardening processes, the tests' fixtures.
  The contracts of the daemon and the adapters are in [porelo-contracts](https://github.com/porelo-ai/porelo-contracts)
- [runtime](runtime/README.md), [shield](shield/README.md), [clearance](clearance/README.md),
  [vault](vault/README.md), [gate](gate/README.md), [supervisor](supervisor/README.md),
  [containers](containers/README.md) - what runs around a task
- [organization](organization/README.md) - who may do what, behind an API
- [agents](agents/README.md), [builds](builds/README.md), [ecosystems](ecosystems/README.md) - the contracts agents,
  build readers and ecosystem adapters are written against
- [apps](apps/README.md) - the `porelo` command line, area by area
- [build](build/README.md) - the native-image checks built and published with Porelo
- [client](client/README.md) - `porelo-client`, the organization's and the person's answers without a container runtime
- [daemon](daemon/README.md), [hooks](hooks/README.md) - `porelod` and the OCI hooks
- [host](host/README.md) - the host's own privileged `porelo-host` program
- [acceptance](acceptance/README.md) - scenarios at a real terminal; [legs](acceptance/legs/README.md) builds and runs them on a rented machine (with `-Ptools`)
- [dist](dist/README.md) - the packages; [package-check](dist/package-check/README.md) checks them (with `-Ptools`)
- [ci-check](ci-check/README.md) - tests of the CI helper scripts and the reactor's profiles (with `-Ptools`)
- [architecture-tests](architecture-tests/README.md) - the rules that hold across the modules
- [docs-check](docs-check/README.md) - the tests that read the pages

## License
GNU General Public License v3.0 or later — see [LICENSE](LICENSE). [wire](wire/README.md),
[wire-adapter](wire-adapter/README.md), [task-records](task-records/README.md), [host-files](host-files/README.md)
and [ecosystems/api](ecosystems/api/README.md) are under Apache-2.0. Each carries its own `LICENSE`.

-----

> [!NOTE]  
> <img src="doc/images/ai-powered.svg" alt="A little robot peeking out of its sandbox" align="left" height="62">
> This project is fundamentally powered by AI.
> <br clear="left"/>
