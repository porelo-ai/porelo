# Getting started in detail

Requirements, setup behavior, task defaults and failure handling.

## Before you start

**Porelo runs on Linux only.** It is built on kernel machinery: an nftables ruleset inside the
container's network namespace, OCI hooks, user namespaces and the kernel keyring. On macOS or
Windows all of that would sit on the far side of a virtual machine.

### Windows and WSL

**On Windows, Porelo runs in a WSL distribution**, which is such a virtual machine: install Ubuntu 26.04 or Debian 13
(`wsl --install -d <distribution>`), since `wsl --install` alone gives Ubuntu 24.04, whose podman is too old (see
below). Everything on this page then happens in that distribution, and [the window](#the-window) runs on Windows
and reaches Porelo there.

### macOS and Lima

**On a Mac with Apple silicon, Porelo runs in a Linux VM that [Lima](https://lima-vm.io) starts**, with a task's
network block in place. Measured with Ubuntu 26.04 for arm64, which Lima ran on macOS' own virtualization (`vz`), with
10 CPUs and 8 GB of memory. Everything on this page then happens inside that VM, as your ordinary user there.

- **Memory.** A task may use up to 8 GB, as much as that whole VM has. In a VM of that size or smaller, set
  [`limits.memory`](project-file.md#limits) in the project to less. An idle task with its helpers took about 320 MB, and
  the VM gives memory back to macOS only when it stops.
- **Images.** A task needs an arm64 image. Porelo refuses one made for another processor, also where an emulation could
  run it, so Rosetta is not needed.
- **gVisor** is not served on arm64.
- **After you leave the VM's shell**, tasks and the daemon go on only with
  [lingering](running-details.md#the-systemd-user-unit) turned on.

`porelo doctor` in the VM names what it lacks. Once a task image is there, its line `network block` says whether the block
held in a throwaway task; before that, the line says `UNKNOWN`. A start whose block does not hold is refused, and no
container runs.

**Rootless podman must work as your own user.** `podman info` must succeed without `sudo`.

### Podman version

**Podman 5 or newer is required.** Podman 4 has no `pasta`, which maps your machine's
loopback into a container. Without it a task could not reach its git gate, which listens on
that loopback alone. Porelo refuses to start a task, and `porelo doctor` says so.
**Ubuntu 24.04 LTS cannot provide it**: it ships 4.9.3, and a stable
release never changes a package's major version. Ubuntu 25.10 and 26.04, Debian 13,
Fedora 43 and 44, and RHEL 10 ship podman 5.
`pasta` must also support `--map-host-loopback`, provided by the distribution's current `passt` package, which
Porelo's packages require. A start or resume is also refused where podman uses another network command, such as
slirp4netns, or where a container reaches this host at another address than `169.254.1.2`, for instance through
`host_containers_internal_ip` in `containers.conf`.

### Supported distributions

**Supported are Ubuntu 26.04, Debian 13, Fedora 43 and 44, and RHEL 10** on x86-64, and all but RHEL 10 on arm64 (aarch64).
apt and dnf take the packages of the machine's own architecture. The packages
declare the C library and zlib their binaries need (glibc 2.34), and the build refuses a binary
that needs more, or a floor above Debian 13's glibc 2.41, so a package that installs also starts.

### OpenSSH version

**OpenSSH 8.9 or newer is required.** Porelo signs and verifies with `ssh-keygen -Y`, and 8.9
adds `match-principals`, which it calls. Below that, `porelo doctor` says so and a task refuses
to start, naming the version found and the version needed. A version Porelo cannot read refuses
nothing, and `porelo doctor` says it could not read it. Every system above ships 9.9 or newer.

### Kernel and nftables version

**Linux 5.16 and nftables 1.0.1 or newer are required.** A task's firewall stands on the `egress` hook of its
network interface, which both have since then. On an older kernel the rules do not load and no task starts, and
`porelo doctor` names the kernel's version beside `nft`. Every system above ships newer ones.

### systemd version

**systemd 254 or newer is required.** Porelo starts what a task leaves running through
`systemd-run`, and tells it to hand every argument on unchanged: without that, systemd 254 and
newer replace `$NAME` and `$$` in a command's arguments. An older `systemd-run` does not know the
option and starts nothing, so a task fails rather than run with changed arguments, and
`porelo doctor` names the version as unsupported. Ubuntu 26.04 ships 259, Debian 13 and RHEL 10
257, and Fedora 43 and 44 258 or newer.

### Host programs and init

Porelo calls `podman`, `nft`, `git` and `nsenter`. Task containers also need
`catatonit`, the default host init used by `podman --init`. The packages declare these needs. The Debian package
requires `catatonit` even when installing without recommended packages. A start checks Podman's rootless
configuration before preparing a task: a missing configured `init_path` is named, and an absent default init
names the `catatonit` package to install. Configured helper directories and `$PATH` are searched as well.
If the configuration cannot be read or interpreted with certainty, Porelo leaves the decision to Podman.

Git must have its `git subtree` command. Fedora ships it as the package `git-subtree`, which the rpm requires;
on Debian and Ubuntu it is part of the package `git`. Where `git subtree` does not answer, `porelo doctor` reports
it as `MISSING`, names the package and says the machine is not ready.

## Installation

Two packages: `porelo` is the tool, `porelo-agent-<name>` is one agent. Porelo finds agents at
runtime, so a new agent needs no new release of Porelo.

The commands name two sources: `releases` holds released versions, `snapshots` every build of
`main`. See [snapshots](#snapshots) for which version is installed.

### Debian and Ubuntu

- **Check the key before trusting it.** Its fingerprint is
  `BF27A2FA637F505CAFBE431768D19D175D904415` (Porelo Packages, RSA 4096, made 2026-10-16, valid to
  2031-10-15). The fingerprint check before `gpg --dearmor` installs it only when the downloaded key has exactly that
  fingerprint; when it does not, nothing is installed and `apt update` refuses the repository. The fingerprint
  is written here, on a page served from elsewhere than the key, so one compromised server cannot change both.

- **Dearmor the key.** `apt` wants the binary form at `/usr/share/keyrings/porelo.gpg`. The armored `.asc` fails
  with a verification error that never mentions the format. `--yes` replaces a key file that is already there;
  without it `gpg` asks, and takes the next pasted line as the answer.

- **What Porelo recommends comes along**: the message filter, the ecosystem adapters
  `porelo-ecosystem-maven`, `porelo-ecosystem-gradle`, `porelo-ecosystem-npm`, `porelo-ecosystem-pip` and
  `porelo-ecosystem-flutter`, and `porelo-host-collection`, the program a window's Installation runs to add or take
  out a feature such as KVM. The package itself sets up no feature. `--no-install-recommends` leaves all of them out.
  The ecosystem adapters and `porelo-host-collection` are in the snapshots repository only.

- **To take only some**, leave the recommendations out and name what you want beside `porelo`. This brings the
  message filter, the host collection and the Gradle adapter alone; without the filter nothing a task sends is
  screened, and Porelo exchanges no message. It needs the [snapshots repository](getting-started.md#snapshots);
  with releases alone `apt` refuses the whole install:

      sudo apt install --no-install-recommends porelo porelo-message-filter porelo-host-collection porelo-ecosystem-gradle

### Fedora and RHEL 10

On Fedora the optional [gVisor](https://gvisor.dev/) runtime uses the same pinned archive as Debian and Ubuntu; on
RHEL the script refuses with exit 3:

    sudo /usr/share/porelo/setup/porelo-gvisor.sh install

No package source or key is added. Only a missing `zstd` is installed from the system's sources.
The runtime stays when Porelo's package is removed; run the script's `remove` action first to remove it.

- **What Porelo recommends comes along**, as with `apt`: the message filter and the same five ecosystem adapters,
  which are in the snapshots repository only. `porelo-host-collection` is not among them, since it is built as no rpm.
  `--setopt=install_weak_deps=False` leaves them out.

- **To take only some**, name them beside `porelo` here too. This also needs the
  [snapshots repository](getting-started.md#snapshots); with releases alone `dnf` refuses the whole install:

      sudo dnf install --setopt=install_weak_deps=False porelo porelo-message-filter porelo-ecosystem-gradle

- **Check the fingerprint before you trust the key**, as with `apt`. Only a key that passes is written to
  `/etc/pki/rpm-gpg/RPM-GPG-KEY-porelo`, and `dnf` asks once more, showing it, before it takes it for each source.

- **`repo_gpgcheck=1` checks the repository's signed metadata** against that key, and the metadata names the
  SHA-256 of every RPM. The RPMs themselves carry no signature, so `gpgcheck=1` would refuse them; `dnf` therefore
  warns that it skipped their check.

### The window

The optional window shows tasks and machines. On Linux it comes from the same repositories as Porelo.

On Windows it is a ZIP to unpack or an MSIX to install, for a Porelo in a WSL distribution. Both, and how to check
them before running them, are in [the window's chapter](https://porelo-ai.github.io/frontend/windows/).

**From a local build**, see [building](build.md). It produces Porelo and no agent; each agent is built in its own repository.

## Account setup

`porelo setup` registers Podman's hooks for the account, starts the daemon, enables it at account login,
and creates the vault. It asks for the vault passphrase twice to catch typing errors.
Each step runs only when needed, so setup can be repeated.

- **The vault needs a terminal**, because only you may type its passphrase. Without one (a
  script, `ssh` without `-t`) `setup` does the rest and says the vault is left for later.
  Then run `porelo vault init` at a terminal.

- `porelo setup --hooks-only` registers the hooks and nothing else. A task start also
  registers or updates them when they are missing or old, and says so.

- The package cannot do this for you. Podman reads hooks per user, and an install script
  running as root does not know whose configuration to write.

## Machine checks

`porelo doctor` reports locations, missing dependencies, and commands to fix them.

The `network block` line is the proof that these parts work together: doctor makes a throwaway task from the
task image built last here, gives it a ruleset as a task gets one, probes it from inside as a task
start does, and removes it whatever the probe showed. `held` means a task's block holds on this
machine; `MISSING` names what the probe reached. Before the first task has built an image, the line
says so and asks for one task start. The throwaway container is named `porelo-doctor-<time>_<pid>`
and is no task: `task list`, a prune and a stop never see it. A doctor ended before its end, by
Ctrl-C say, removes it on the way out, and the next doctor removes one left from an earlier run.

### Debian and Ubuntu

`selinux policy` reads `not needed - this machine does not run SELinux`. Instead, the package loads two AppArmor
profiles from `/etc/apparmor.d`: `porelo`, which Porelo's own binaries wear, and `porelo-task`, which a task runs in
and cannot leave. They do not keep a task from a socket another process of your account bound in the place of
Porelo's ([security](security.md#who-may-stand-in-for-porelos-sockets)). `doctor` reports whether the profiles are in place.

Where it reads `porelo-task is not loaded`, the package could not load the profiles, for instance because
`apparmor_parser` was missing; the line names the command that loads them. Until the profiles load, a task runs outside
`porelo-task`. Installed into your account rather than from the package, load them
with `sudo apparmor/install-apparmor-profile.sh` from Porelo's source tree.

`absent on this kernel` means the kernel does not mediate unix sockets, and there is nothing to load. **Debian 13 is
such a system:** both profiles load there, at the install and at each boot, but its kernel does not hold the rule on
sockets, so a task runs outside `porelo-task`, as on a machine with no second lock
([security](security.md#other-machines)). On Ubuntu 26.04 the lock holds.

### Fedora and RHEL 10

`doctor` reports a missing SELinux policy and names
`sudo /usr/share/porelo/selinux/install-selinux-policy.sh` to compile and load it. A compiled module
is tied to the policy version of the machine that built it. Without the policy, a socket
forward with `ssh -L` onto the daemon's socket is reset, with **nothing in the audit log**.

An upgrade of the package reloads the module where it is loaded. Where that could not happen,
`doctor` names the module as older than the package's and what it refuses, such as sshd for a
socket forward, with the same command.

## Credentials

> [!WARNING]
> **Never log in from inside a task.** If an agent there offers a login prompt or a sign-in
> URL, something is wrong. A login inside the container would mint a fresh key there, which
> is the one thing Porelo exists to prevent. Authenticate on your machine and store the result.

### Login behavior

**`vault login`** builds a throwaway image with the agent and runs the agent's own login in
it, on your terminal, then stores the credential and removes the container. There is no
browser in there: open the printed URL yourself. **Not at this machine?** An agent whose login
answers on `localhost` is refused over ssh: sign in at that machine itself. If the agent's own program is signed in here too, `vault login` says that the
new sign-in may end that one and goes on. If it holds an API key, `vault login` refuses and points to
`vault import`; `--force` logs in anyway.

### Piped input

**`vault put`** reads a key without echoing it. Writing a literal key in a shell pipeline puts it in shell history.
If you must pipe (a script), run `porelo vault unlock` first, because a piped `put` has no
terminal to ask for the passphrase; use `printf '%s'`, not `echo`, whose newline would become
part of the key. Never pass a credential as a command-line argument.

### Credential kinds

**Which kind.** An agent takes an API key (`--type api-key`) or a subscription token
(`--type oauth`); the wrong one fails like a wrong key. The kind is stored with the
credential, so no task repeats it. The name is the provider's: `porelo providers` lists them.

### Lost passphrase

**A lost passphrase cannot be recovered.** `porelo vault clear --force --yes` removes the vault unread,
`porelo vault init` makes a new one, and you store your credentials again.
Unlocking, locking and automation without a prompt are in [credentials](credentials.md).

## Task start

If an ecosystem adapter recognizes the repository, Porelo says what it found and each host it would open, and asks. At your
yes it writes `porelo.yml` here, for you to commit and adapt, and allows the settings it wrote on this machine.
The repository stays in `default`; the following start asks nothing again. Its committed history comes from
this checkout, and approved work comes back here on a branch of its own. You pull and push your `origin` yourself.
At a no, or with `--yes`, no file is written and the start goes on as below.

With no project named, the repository goes into `default`, the project every machine has. Its
defaults are class `guarded`, base image `ubuntu:24.04` with curl, git, ssh,
tmux, dig, `python3` (no pip), `less`, `unzip` and `xz`, and no egress beyond what the agent needs. A repository's `porelo.yml` adds its own
settings; changes outside the image ask for this machine's allowance. The task is named after the repository (`myproject`, then
`myproject-2`, ...); `porelo task start <name>` chooses another name.

The start reports these security properties:

- **`token`**: the agent gets a stand-in token, valid for this task only, never your key.

- **`vault`**: the broker on this host that swaps that token for the real credential on the way out.

- **`provider`**: the provider is reachable, but what the container holds for it is worth
  nothing there.

- **`gate`**: where the agent pushes, on your own machine.

### Several repositories in one new checkout

To work on repositories you have no common checkout of, name them at the start:

```sh
porelo task start --source https://forge.example/you/app.git --source https://forge.example/you/lib.git@main=lib \
    --checkout both
```

Porelo makes the checkout `both` with a directory for each, and the task works in it. Approved work goes to each
repository as a branch of its own; see
[a checkout made of several repositories](how-it-works-details.md#a-checkout-made-of-several-repositories).

### Committed history

**Commit before you start.** The task takes your checkout's committed history, local commits
included; uncommitted changes stay behind. Your remote is yours: Porelo neither pulls from it nor
pushes to it. In a project with no `upstream`, a start from your checkout first brings the gate's
copy of the branch forward to your commit. Where that copy holds commits your checkout does not -
you reset it since, or another checkout of the project moved it - or the two went different ways,
it is never moved back: the start names both commits and starts from the gate's.

A checkout that stands on a task's own branch, `porelo/<task>`, starts the next task from that branch's commit, so it
builds on the earlier task's work. Its own approved work goes to a branch of its own; the one you stand on is not
moved. An [online task](how-it-works-details.md#an-online-local-repository) is the exception: it takes nothing from
your checkout, so merge the work into another branch and publish it, or name a branch with `--from`.

- When the agent exits you get a shell in the workspace. `--attach shell` skips the agent;
  `-P "your prompt"` runs it without a terminal.

- The container is kept when you leave. `porelo task start` puts you back in,
  `porelo task list` shows tasks, `porelo task remove <name>` removes one. `--rm` removes it on
  exit, except after a failure: a failed task is always kept so you can look at it.

- **If something goes wrong and you do not know what**, `porelo panic` stops every task and
  every helper. It removes nothing; everything can be resumed.

## Handing work back

The task's `/workspace` is a clone with its gate remote configured.
The push lands under `refs/porelo/incoming/`, never on a branch. Nothing has left your machine.

## Review and approval

For a task started from this checkout in `default`, `porelo approve` (or `porelo approve myproject`)
shows the commits and up to the first 120 diff lines, asks, and brings the work into that checkout
as branch `porelo/myproject`, never touching your checked-out branch or any remote. It names the full
commit it showed; `--yes --commit <that id>` skips the question for exactly that commit, and a push the
task made since is refused. Merge or cherry-pick `porelo/myproject` when you are ready.

### Forwarding to an upstream

For a `guarded` project whose repository names a remote `central:` in `project.yml`, use
`porelo gate approve -p <project> [-r <repo>] --commit <full-id> <task>`: it pushes the approved work to that `upstream`
(or `--upstream <url>`), onto `--branch` (the task's branch by default, `porelo/<task>` unless its start named another, on every
upstream; `--branch main` for the starting branch; with a [`branch` block](project-file.md#branch), the
task's recorded branch).

On the host's forge it opens or reuses a pull request to the repository's default branch as
the task's forge account and prints its URL for the person who reviews and merges it. An amended
approval there replaces only this gate's last push for that task, with a lease. A failed pull request call
leaves the push on the forge and the approval pending for a retry, and exits non-zero.

With no `upstream` it refuses: "No
upstream is configured for this project". Both approve commands refuse in an `offline` project. Use the full ID and approval command printed by
`gate review`. Omitting `--commit` refuses with exit 70 at a terminal, in a script, or with `--no-input`.
A concurrent push requires another review, and a stopped task follows the same rule.

The next task starting from that repository is brought up to the upstream first, so approved
work is its base. What waits for review is never touched.

## Project settings

A committed `project.yml` sets destinations, the security class, and a conversation between tasks.
It can be kept in either place:

- **In the code's repository**, at its root, when the team keeps it there.

- **In a repository of your own**, which names the code repositories under `repositories:` with their `central:`.
  Nothing is committed to the team's repository, so this is how one developer uses Porelo alone. See
  [a project file beside the code](#a-project-file-beside-the-code).

Porelo does not write `project.yml`. Only `name`, `security_class` and `from` are required.

Every key is in [the project file](project-file.md). **A project needs only the hosts its tasks reach at run time.**
The image is built on the host, outside the task's firewall, so what a `run` line installs needs no set; the gate
fetches and pushes on the host, so the task's own git needs none either. A company's mirror is a `domains:` entry,
not a set.

- The start fetches the project's repository and takes `project.yml` only when its newest change
  is signed by one of the project's admins, by the key your organization holds for them. A later
  commit is picked up the same way, at the next start or shortly before it.

- `--repository` names which of the project's repositories the task works on. A project with
  only its own repository has one, named after the project. Leave it out and Porelo refuses and
  prints the line to type.

The security class decides where work may go. A task cannot raise it.

| Class | The container's `origin` | How work reaches your real remote |
|---|---|---|
| `offline` | the gate on your machine | never |
| `guarded` | the gate on your machine | you review, then `porelo gate approve` |
| `online` | the gate on your machine | the gate passes the task's own branch on to your remote at once, unreviewed |

See [security](security.md) for what each class keeps out, and [running Porelo](running.md)
for the gate's mirror and its seeding.

### A project file beside the code

- **A commit is read, never the working tree.** An edit to `project.yml` is read once it is committed and signed by the
  project's admin; until then the machine keeps the last commit it placed.

- The task works on `backend`, fetched from its `upstream` on the host; `porelo gate approve` forwards approved work
  back there (onto `main` by default, or `--branch <branch>`; the task's own branch where the project has a `branch`
  block). The project's own repository holds only the file, and no
  task is started in it.

### Working alone, with no forge

In `default`, `porelo task start` and `porelo approve` in a local checkout need no forge or project
file at all. When you want a `project.yml` of your own with no forge, your code's repository on this machine
can be the whole setup. Commit `project.yml` into it, start with `-p` and the project's name, and approve onto a separate
branch.

Approving onto the branch you have checked out there fails: git does not let a push move
the branch under your working copy. The work stays pending until one approve succeeds.
`central: "/home/you/myproject"` in `project.yml` saves naming it each time.

## When something is blocked

**A task reaches nothing that is not declared.** The task's resolver answers NXDOMAIN for
every undeclared name, so no connection is even tried. **If your build needs that host, declare it** in `project.yml` rather than allowing it by hand.
The declaration is reviewed and applies to everyone.
`porelo shield egress --add-set maven --add-domain nexus.corp.example` shows the hosts and the
`egress` section to write; it does not change `project.yml`. The change applies to the next task. A declared host is reached over HTTP on port 80 and TLS on
port 443; declaring a forge does not open ssh, on 443 neither. A project in `default` uses Porelo's settings: to reach more, make a project of your
own.

### Clearance and logging

**The clearance prompt** is for the other case: a connection to a bare address nobody allowed yet, never
one by name. You get a desktop notification with Allow and Deny, once per
destination. `--clearance` on `task start` sets `prompt` (default), `allow`, `deny` or `off`.
Without a desktop session, `prompt` puts each question to the interface instead: it waits 60 seconds there, and
`porelo task list` shows the task waiting for it. **On a machine nobody watches, use one of the last three.**

Every connection attempt the firewall stops is one line in `events.jsonl` in the task's state directory
(`/run/user/<uid>/porelo/<container>/`, cleared when your session ends): when it was stopped, where it went, and its
source port. A client sending the same attempt again is not a second line.
What the task asked for by name is in `resolver.log` and `proxy.log` beside it, each name with `allowed` or `refused`. Every decision is in
`$XDG_STATE_HOME/porelo/clearance/<container>.jsonl`, which outlives the task. A resumed task
does not ask again what you already answered. The full picture is in
[what a task can reach](reach.md).

## Removing Porelo

`porelo setup --uninstall` stops the daemon and removes the hooks, the vault, the settings, the copies of projects and
the tasks from your account: [what goes and what stays](running-details.md#taking-porelo-off-an-account). It does nothing
while a task runs, a push waits for your review or a stopped task holds work. To keep the vault, copy `vault.bin` from
`$XDG_DATA_HOME/porelo/` first; nothing brings it back.

No package can remove what lies in your home, so run it before you remove the package. Package removal commands:

- Debian and Ubuntu: `sudo apt purge porelo 'porelo-agent-*'`

- Fedora and RHEL 10: `sudo dnf remove porelo 'porelo-agent-*'`

## Snapshots

`snapshots` holds every build of `main`, published as it passes. With both sources, the package
manager installs whichever is newer: the latest build, and a release on the day it comes out.

- **One file holds both sources**: `porelo.list` for `apt`, `porelo.repo` for `dnf`. The commands in
  [1. Install](getting-started.md#1-install) write it whole, so running them again ends in the same file.

- **A snapshot sorts below its release and above the release before it**
  (`0.4.1` < `0.4.2~snapshot.267` < `0.4.2`), so `apt upgrade` or `dnf upgrade` moves from one
  build to the next and on to the release.

- **Going back to releases only:** remove the snapshot line or section. That installs nothing older
  by itself: `0.4.2~snapshot.267` stays until a release above it comes. To go back at once:
  `sudo apt install --allow-downgrades porelo=<release> porelo-agent-<name>=<release>`, or
  `sudo dnf downgrade porelo porelo-agent-<name>`.
