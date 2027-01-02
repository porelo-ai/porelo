# Running Porelo on a machine in detail

This reference covers machine preparation, daemon behavior, task runs, and image construction.
For procedures and the agent guide text, see [Running Porelo on a machine](running.md).

## Preparing a machine

A machine reachable over SSH by an account that can become root is prepared with `porelo-setup.sh`. It is published beside the packages and versioned with them, as
`porelo-dist-deb/setup/porelo-setup-<version>.sh` and `porelo-setup-latest.sh`. Use the script matching the version to install.

The script runs before Porelo's packages, daemon, and service account exist, so it is distributed as a file.

**The download is checked only by HTTPS.** Its `.sha256` comes from the same server, so it proves nothing
against that server. Where that matters, as on a host a program prepares, take the script from the `porelo`
package instead, which apt checks against the repository's key:

See [Preparing a machine](running.md#preparing-a-machine) and
[Getting started](getting-started.md#debian-and-ubuntu) for the commands.
The script finds the key and Porelo in place, reports them as already configured, and completes the remaining steps.
It writes the source file with one source, the one the installed Porelo came from, in place of a file that names
both, and on Fedora and RHEL 10 without the two lines that let `dnf` check the metadata. The commands in Getting started,
run again, write both sources and those lines.

On Fedora and RHEL 10 `dnf` checks the package the same way, by the repository's signed metadata, when the source is set
up [as Getting started shows](getting-started.md#fedora-and-rhel-10).

A program that prepares a server brings the script along instead of downloading it there: one copy, pinned by version
and SHA-256. Where Porelo is installed already, it runs the packaged script.

### What it does, as root

See the example in [What it does, as root](running.md#what-it-does-as-root).

- **Keeps the distribution the installed Porelo came from**, `snapshots` for a snapshot, unless
  `--distribution` names one, so running it again never moves a machine to another. Without Porelo installed
  it takes `releases`. It says which, and why.

- **Configures Porelo's package repository** and installs Porelo, the message filter, and every package
  `--with` names. `--list` says what there is to choose from: agents, transports and homeservers.
  `--list --json` says it as one JSON object, for a program. It changes nothing: the package lists are read in a
  throwaway folder, which takes up to half a minute.
- **Creates the account tasks run as**, `agents` by default (`--user` names another; one that is there is taken as it
  is), with **linger**, so its user services survive a logout, and with **subuid and subgid ranges**, without which
  rootless podman cannot map a container's users. These are where a hand-made account usually goes wrong. A range is
  65536 long and lies above every range and every account's own number on the machine, so no two accounts share one.
  For a further person, run the script again with their `--user`.
- **Sets up the base alone** where asked: `--without account` makes no account, linger or ranges, and
  `--without porelo` installs no package of Porelo, only the package key, the source and podman's parts.
- **Checks what no package can promise**: that the repository really offers Porelo (an already installed
  package would hide a broken source).
- **`--show` prints every command and runs none of them**, so you see what root will do before you give it
  root.

#### What it writes down

Before the script adds a package, an account, linger, a range or the package source, it writes a line for it into
`/var/lib/porelo/added.jsonl`. What was there before gets no line, so taking Porelo off again can leave it alone.

- A package's line stands for each package newly installed, those it brought along included.
- A line whose thing is gone is taken out by the next run.
- The record is root's. When another account could write it, when it is a link, or when a line has another form, the
  script stops with 5 and changes nothing.
- A machine set up before there was a record gets none made up.

The form of a line is in the [setup contract](https://github.com/porelo-ai/porelo-contracts/blob/main/doc/setup.md).

#### Results and repeat runs

- It reads `/etc/os-release` and **refuses an operating system it does not know** instead of trying its best:
  a half-prepared machine is worse than an unprepared one, because the next step believes it. **Running it
  twice changes nothing the second time**, and says so, so a run abandoned halfway can simply run again. Its
  last line is `nothing changed` or `changed: <the parts>`, `would change` under `--show`.
- With `--json` the one object on standard output is `{"v":1,"changed":false,"parts":[]}`, and everything else
  goes to standard error. It installs what is missing and upgrades nothing: an installed package older than
  the repository offers is said, and stays until you run your package manager. The parts are `key`, `source`,
  `packages`, `porelo`, `filter`, `with`, `account`, `linger`, `subids`, `between-users`, `drop`, `ssh` and
  `firewall`.

#### Exit codes

| Exit | Meaning |
|---|---|
| 0 | the machine is prepared, or already was |
| 2 | the arguments do not make sense |
| 3 | this operating system is not one Porelo knows how to prepare |
| 4 | not running as root |
| 5 | a check failed, and the machine is not usable as it stands; or the record of what was added cannot be trusted |
| 6 | systemd is not running, which Porelo needs; nothing was changed |
| 7 | something blocks taking Porelo off; nothing was changed |
| 8 | taking Porelo off would do something else than what `--shown` names; nothing was changed |
| 75 | another change of this machine still ran after 15 minutes; nothing was changed, try again later |

It waits up to five minutes for the package manager's lock, and asks a server that does not answer again.

The acceptance tests prepare their rented machines with this script and nothing else, so the path you
take is the path that is tested.

### What is on a machine

`porelo-setup.sh --inspect` prints one JSON object on one line of standard output, for a program that decides what a
machine still needs. It changes nothing, needs neither root nor Porelo, and ends with 0 on a system Porelo does not know
too, which has `supported` false.

```json
{"v":1,"system":{"id":"debian","version":"13","name":"Debian GNU/Linux 13 (trixie)","processor":"x86_64"},"supported":true,"systemd":true,"processors":8,"memory":16777216000,"freeDisk":120000000000,"porelo":{"version":"0.5.2"},"accounts":[{"name":"agents","vault":true}]}
```

- **What cannot be read is left out, never told as "no".** Sizes are in bytes; `freeDisk` is that of the file system the
  home of the first account Porelo runs for lies on, or `/home` where it runs for none.
- **`supported` says that the script knows how to prepare this system**, not that every package it needs is offered.
- **`accounts` names each account that has a uid from 1000 on, lingers, and has a folder `.local/share/porelo`,
  `.config/porelo` or `.local/state/porelo` in its home.** Where a home cannot be read, as another account's without
  root, the whole member is left out. An empty list says that Porelo runs for no account.
- **`vault` says whether the account's vault file is there**; the file is never opened. It is left out where it cannot be
  read, where a link leads to what belongs to another account, and where the account's shell or service files set
  `PORELO_VAULT` or `XDG_DATA_HOME` or name an `EnvironmentFile`. Without root it is told for the caller's own account
  alone.

### Closing a server

`--close-server` is for a server of one's own. It is never done unasked, and the script never guesses what kind of
machine it is on.

**What it writes**

| File | What it does |
|---|---|
| `/etc/ssh/sshd_config.d/00-porelo.conf` | No password, keyboard-interactive, GSSAPI or host-based login, for every account. A root login with a password becomes one with a key; one that was stricter stays |
| `/etc/porelo/firewall.nft` | The nftables table `porelo_firewall`: other machines reach only the ports sshd listens on, over IPv4 and IPv6 |
| `/etc/systemd/system/porelo-firewall.service` | Loads the table before the network is up |
| `/etc/systemd/system/nftables.service.d/porelo-firewall.conf` | Loads it again whenever `nftables.service` has emptied all tables |

**What stays open and what closes**

- Open are replies, loopback, ICMP, DHCP answers and sshd's ports: those it really listens on, or systemd's socket for
  it, and those its settings name. An address sshd is bound to stays part of the rule.
- Published ports of root's containers close too, and so does a direct route to a container of podman, or of docker on
  its own bridge `docker0`. A network you made in docker has a bridge of another name: a machine that routes to such a
  container's own address still reaches it. Containers still reach out, each other and podman's name service.
- Other tables stay as they are. What firewalld or ufw opens is closed all the same, since a packet one table drops is
  dropped.
- Virtual machines of libvirt get their address and names from the server as before, and nothing else of it.
- Any other service on the server closes, a VPN's port included.

**It is refused with 5, before SSH or the firewall is changed**, where

- no key can log in as the account the run came from: root, or the one behind `sudo`. sshd itself is asked for the
  settings of that login. Only a line of nothing but a key counts, without options before it, and no file others can
  write or the account itself cannot read;
- a `Match` block lets somebody in without a key, or holds for addresses while the run came through no connection. The
  file and the line are named;
- sshd reads another setting before its folder `sshd_config.d`, was not started by systemd, or waits behind a socket and
  would be started another way than the system ships it;
- the ports cannot be told, or the one the run came through is not among them;
- the run came through a tunnel that ends on this server, such as a VPN's, since closing its port would lock you out. A
  VPN without a network interface of its own, such as IPsec by policies alone, is not seen;
- a file or a table with one of the names above is there and the record does not name it.

**The script does not try a login.** It cannot know whether the other half of the key is still in your hands, so log in
from a second window before you end the session.

- **When sshd does not come back** after reading the new file, sshd gets its old settings, those of an earlier closing
  included, and the script ends with 5.
- **Run again** it compares the files, the loaded table and the unit, and mends what is missing.
- **Before you move sshd to another port**, change its settings, run `--close-server` again, and only then restart sshd.
- **When `nftables.service` loads its rules again**, the table is gone for a moment, and a connection made in it stays.
- **If the table cannot be loaded at a start**, the machine starts without it and `porelo-firewall.service` is shown as
  failed: a server nobody can reach would be no better.
- **Stopping the unit opens nothing.** `--take-off --undo firewall` and `--undo ssh` do; the latter only while everybody
  who stays and can log in has a key. An account whose shell is `nologin` or `false`, as a service has, needs none.

### Taking Porelo off

`sudo sh porelo-setup.sh --take-off --show` prints one line of JSON and changes nothing: what blocks, what is lost for
good, what goes, what stays and why, and what could be undone beside it. `--take-off` alone makes that answer anew and
then takes Porelo off, unless something blocks. The [setup contract](https://github.com/porelo-ai/porelo-contracts/blob/main/doc/setup.md)
names every entry.

- **It blocks** while a task runs, commits were not pushed or wait for a release, another account uses Porelo too, or a
  part cannot say what it holds. A home that is not the account's alone, because another account's home or a mounted
  disk lies in it, counts as such a part.
- **With several accounts**, take them off one by one with `--only-account <name>`. With one left, `--take-off` takes
  the rest too.
- **The order:** what porelo-host set up, Porelo in each account, linger, ranges and the accounts the script made, the
  package source, the packages, the record last. A run that broke off says what is left and is run again. The packages
  take the script along; where removing them fails or the run is ended, it puts itself back at `/usr/share/porelo/setup/porelo-setup.sh`.
- **An account's part is looked at, not believed:** where one of Porelo's folders is still in its home afterwards, the
  run names it and ends, before any package goes.
- **An account the script made goes with its home.** One that stood before stays with the person's own files; Porelo's
  vault, settings, copies of projects and tasks in it are gone. Podman's folder `.local/share/containers` stays and is
  named, since nothing says who had it made.
- **A package goes** when the record names it, or when it is Porelo's own, and nothing that stays needs it.
- **Without a record** only Porelo's own packages and its package source go; the rest is named and stays. A source file
  that is neither in the record nor has Porelo's own content stays too.
- **What porelo-host set up is taken off by porelo-host alone**; with `--only-account` it stays and is named so.
- **An account whose processes still run after they were stopped stays**, and the run says so and ends.
- Start it from a login of an account that stays, since a session ends with its account.
- `--shown <sha256>` goes on only while the answer is still the one that was shown: the SHA-256 of that line without
  its line feed. A program that shows the answer to a person always gives it.
- The lock file `/var/lib/porelo/added.lock` stays.

### Then, as each user: `porelo setup`

**The script does not start the account's daemon.** A root script starting another user's service would
be wrong about the session it runs in. What is left belongs to the account, and is one command in its own
session, at a terminal (over ssh: `ssh -t`):

```
porelo setup
```

It registers podman's hooks, starts the daemon and creates the vault (see
[the command reference](commands.md#setup)). The script's exit code says its steps ran; only
`porelo doctor` can say the machine works.

### Taking Porelo off an account

`porelo setup --uninstall` takes off what belongs to one account and leaves the machine as it is. Look first at what
blocks and what would be lost, with [`--json`](commands-details.md#setup). It asks nothing, and what it removes cannot be
brought back.

It holds the locks every start and every push that is passed on take, and asks again what blocks. Then these go:

1. the daemon: it is stopped and no longer starts with the account;
2. what the kernel's keyring holds of the vault;
3. the hooks and podman's drop-in;
4. the containers of Porelo's tasks and sign-ins, and the images Porelo built;
5. Porelo's folders below `$XDG_CONFIG_HOME`, `$XDG_DATA_HOME`, `$XDG_RUNTIME_DIR` and `$XDG_STATE_HOME`: the vault, the
   settings, the copies of projects, the agents you installed yourself, and what tasks said and printed.

These stay:

- your own containers and images. An image of Porelo's that a container of yours uses stays with it, and so does one
  without the mark Porelo's builds leave; both are named.
- your own files, the checkouts Porelo made for you in your home among them;
- a vault outside these folders: one `PORELO_VAULT` names, or the one `vault.bin` links to;
- a homeserver of your own account. `porelo clear` takes it off, so run that first;
- the packages, which your package manager removes.

A folder that is a link, or one of another account, is not followed: it stops the run before anything goes. So
does a daemon that systemd did not start and that still answers: stop it first.

## The daemon

`porelod` serves what the CLI does over HTTP/1.1 on an owner-only Unix socket, so an interface on this machine, or on
another one through ssh, can use it. **Nothing in the CLI needs it running**, except `porelo daemon connect`, which
only forwards to it.

See the example in [The daemon](running.md#the-daemon).

It takes no other options, and an option it does not know is refused, not ignored.

### The systemd user unit

`porelod.service` is a **user** unit, on purpose. **A Porelo node is an OS user, not a machine**: the vault,
the containers in rootless podman's per-user storage, the hooks podman reads and the socket under
`$XDG_RUNTIME_DIR` all belong to one user. Two people with their own logins are two nodes, and each runs
their own daemon.

```
porelo setup                      # enables and starts it, unless it already runs
systemctl --user status porelod
```

`porelo setup` runs `systemctl --user enable --now porelod`. The package installs the unit but enables
nothing: starting a daemon is each account's own decision.

**A daemon that must outlive your session needs lingering**, or systemd stops everything you run when you
log out. `porelo-setup.sh` turns it on for the account it creates; for any other account:

```
loginctl enable-linger "$USER"
```

#### Unit choices

The unit restarts the daemon when it fails. It deliberately leaves out three things:

- **No `NoNewPrivileges=yes`.** The first rootless podman call after a boot needs the setuid `newuidmap`
  and `newgidmap`, which no-new-privileges forbids. With it, the daemon works only while something else
  has already run podman, and reports podman missing on a fresh boot (`newuidmap: write to uid_map failed:
  Operation not permitted`).
- **No `RuntimeDirectory=porelo`.** The same directory holds each task's state, and systemd removes what
  it created when the unit stops. A stopped daemon would take running tasks' state with it.
- **No `porelod.socket`, so no socket activation.** The first connection does not start the daemon by
  itself. Start it with `systemctl --user start porelod`, over ssh if need be.

It sets `TimeoutStopSec=20`: the daemon itself ends well within a second of a stop, and a program it ran that does not
end at SIGTERM is killed after 20 seconds, not after systemd's usual 90.

It sets `OOMScoreAdjust=100`, the lowest value an account's own manager may give. What the daemon starts as a helper is
put back to the account's 200 with `choom` where that is installed. A task's container, an agent's run, a session and
what they start have 300, so when memory runs out, the kernel ends one of these first and the daemon last. So does the small
helper the container's hooks start, the reader of its firewall's log. Porelo's own questions
into a container and the recording of its screen keep the daemon's value.

### A task ended for memory

When the kernel ends a task's agent because memory ran out, `porelo task status` names the bound that was reached, and
`--json` carries its word in `endedBy`:

| `endedBy` | What was reached | What helps |
|---|---|---|
| `memory_limit` | The task's own limit. | Raise `limits.memory` in the project. |
| `person_memory_limit` | The bound a host sets for all of a person's work together. | Stop another task. |
| `machine_memory` | No bound; the machine had no memory left. | Free memory on the machine. |

- The reason comes from the kernel's counts, read as the agent begins and again at its end. Where they cannot be
  read, no reason is given; that does not say that memory was not the reason.
- A build or another program the agent started may be ended for memory while the agent goes on. That is no end of the
  task, and nothing is said. Once Porelo has seen the agent go on for ten seconds, what the kernel ended before explains
  no later end.
- Porelo looks once a minute, and at every listing. Where a program is ended for memory and the agent is killed by
  something else before the next look, as while `porelod` is not running, memory is named all the same.
- Of a container that is gone, the runtime tells only that some program in it was ended for memory. Where Porelo knew of
  one before the container ended, no reason is given.
- In an attended task the shell after the agent goes on. The reason stands beside it until Porelo starts its next
  session.
- How an attended agent ended is read from a file in its container, which the agent can change: it can hide that memory
  ended it, but not claim it where the kernel ended nothing.
- A push whose own git the kernel ended for memory in the task's gate is refused with that reason. A reason the forge or
  the check of the commits gave stands as it is.
- The reason survives a restart of the daemon and is gone when the task's next run or session begins.

#### A helper ended for memory

When memory ends a helper of a running task, `porelo task status` says which helper and which memory was short. `--json`
and the task's row in `List` and `Watch` carry the same in `helpersEnded`, a list of `name` and `endedBy` in the order
the helpers were recorded in:

| `name` | The helper |
|---|---|
| `gate` | Takes the task's pushes. |
| `broker` | Lends the agent its provider's credentials. |
| `repository` | Lends the credentials of the package repositories. |
| `clearance` | Watches the connections the network block stops. |
| `mcp` | Serves the task's MCP tools. |

| `endedBy` | What was short |
|---|---|
| `helper_memory_limit` | The helper reached the bound Porelo sets for it. |
| `person_memory_limit` | The bound a host sets for all of a person's work together was reached. |
| `machine_memory` | The machine had no memory left. |
| `memory` | Memory was the reason; which bound is not known. |

- The helper that follows the builds is never in the list: `buildProblem` says in words why it ended.
- `porelod` looks once a minute and asks the account's journal when a recorded helper is gone, once more a minute later
  where the first answer names no memory. A list and `Watch` never ask the journal. A helper that was stopped, or that
  ended for something else, has no entry.
- `helpersEnded` is absent while nothing is known, as on an account without a journal. That does not say that every
  helper is well.
- `memory` stands where systemd left no record of the most the helper took, as for one that took little; where that lies
  just below the helper's own bound, less than one part in 64; where the count of the person's bound cannot be read; and
  where `porelod` had not looked at the task's present run before the helper ended and its own bound was not the reason.
- Where the kernel ended a program the helper had started, and the helper ended for something else, memory is named all
  the same when both fall between two looks, or into the ten seconds before the last look that found the helper running.
  Where `porelod` had not looked before, memory is named only when the two lie at most ten seconds apart, and nothing is
  said when the journal does not tell when the helper ended.
- An entry goes when its helper runs again, and all go with the task's next start. A stopped task keeps them, and so
  does a restart of `porelod`.
- Until `porelod` has looked, `porelo task status` asks the journal itself about the MCP endpoint and the helper that
  follows the builds, and names no bound as the cause.

### After an update

**Nothing to do.** The package starts nothing when it installs, so the daemon restarts itself: within a few
seconds of an update it notices that its binary was replaced, and asks the account's own systemd to reload the unit
definitions and restart it. Every account that runs `porelod` as its unit does this by itself. Running tasks keep
running; they take the new version when they are next started.

Upgrade the CLI, daemon and hooks together. Existing tasks keep their actual container names for their entire
lifetime, including across a daemon restart and a task stop and resume. Their workspaces, agent sessions, mail,
credential routes and MCP children stay with that container. Starting an existing task by its project and logical
task name finds it under its original name.

- New tasks in project `porelo` use `porelo_<task>`; in another project they use `porelo-<project>_<task>`.
  Optional project and task short names supply the corresponding parts for new tasks. An existing
  `porelo-porelo-pi` or `porelo-pi` stays so until removed; a new task `pi` in project `porelo` uses
  `porelo_pi`. There is no renaming command. Use the actual name that `porelo task list` reports when
  addressing a container directly.
- Where the changelog says that the parts call each other in another way, stop the running tasks before the update
  and start them again after it. One kept running keeps its container and workspace, but its network questions are
  denied and its agent's calls to Porelo fail, so nothing is let through.
- The [package upgrade acceptance run](build.md#testing-a-package-upgrade-in-one-account) checks old and new
  tasks together.

`porelo doctor` says when the daemon runs another version than the command - a daemon started by hand, which nothing
restarts, says so once in its own output. By hand it is:

See the example in [After an update](running.md#after-an-update).

Without `daemon-reload` first, systemd warns that the unit file changed on disk, and runs the new binary under the
old definition.

### A task outlives the daemon

- Stopping a unit stops every process in its control group. So everything a task leaves running - the
  container's monitor (`conmon`), its network, its resolver and proxy, its other helpers, the client of an unattended
  run - is started in a scope of its own under `porelo.slice`, by the daemon and by the CLI alike.
- Stopping, restarting or losing the daemon does not end a task. `systemctl --user status porelo.slice` shows
  one scope per helper, one for the container's monitor and one for a run, each named after its task. A scope ends by itself
  once nothing in it runs, so removing a task leaves none behind. On a machine without a user manager the
  processes are started without a scope.
- **Each helper also has a session of its own, so no terminal ends it.** Closing the window, losing the ssh connection,
  ending the shell or detaching with Ctrl+B D leaves a started task its gate, its credential proxy and its other
  helpers. A start that is interrupted or fails ends the helpers it had started. Only a start ended by `SIGKILL`
  leaves them: `porelo task remove TASK --force` ends them with what the start had made.
- A run whose waiter is gone gets its end from the daemon within a pass, about a minute, unless the machine is known
  to go down. Where `systemctl` does not answer, the machine may be going down, so a run whose client was ended by a
  signal and left no exit code keeps its record open until the daemon settles it or the task's next start does. Without
  a daemon the record stays open until that start. A start refuses with exit 75 while a run that ended within the last
  ten seconds cannot be read yet; started again after that, it settles it first.
- The daemon's first podman call, made before it starts anything that could call podman beside it, has a scope of
  its own too, so that stopping the daemon while podman starts its pause process does not leave podman unusable.
  Without a user manager that call is made as it is; a scope that cannot be made is said in the daemon's log, and
  the calls after it are made as they are.

### The socket

The daemon binds `$XDG_RUNTIME_DIR/porelo/porelod.sock`, readable only by its owner.

- **A daemon that is stopped or signalled removes it.** Only `SIGKILL` can leave one behind.
- **A second daemon does not take the socket from the first.** Starting one while another listens is
  refused, naming the path.
- **A socket left by a `SIGKILL` or a reboot is taken over** by the next start, which removes it only after
  checking that nothing answers on it.

### What the daemon shows of itself

The daemon reads the vault, so it cannot be core-dumped or read by a debugger, not even by its own user. Its entries
under `/proc/<pid>` belong to root, so `readlink /proc/<pid>/exe` and `ss -p` show you nothing of it. Ask it
instead, or ask the kernel by the unit's control group:

See the example in [What the daemon shows of itself](running.md#what-the-daemon-shows-of-itself).

The first answers its pid and the executable it runs. The second lists any network port the unit listens on, and
prints nothing.

### What runs unchecked is marked

- There is no switch that turns Porelo's checks off. What already runs without one is named instead, read
  from state the machine has: a task without a certificate is `unsigned`, and a task of a project whose file
  nothing verified is `unverified` (the project `default` has no file, so it is only ever `unsigned`).
- The daemon's `Task` carries `certified` and `verified`; a waiting push carries `arrival`, the gate's
  verdict when it came (`accepted` or `accepted, unsigned`); and each message event, `Held` and `ReadHeld`
  carry `mark`, this machine's own verdict on the sender, never what the message says.
  [Commands](commands.md) says how `task list` and `task status` show it.

### A daemon that answers nothing

If `porelod` accepts a connection but answers no call, have it print where its threads are before restarting it:

```
systemctl --user kill -s QUIT porelod
journalctl --user -u porelod
```

The dump goes to the daemon's journal, names its background work (`porelo-upstream`,
`porelo-messages`, `porelo-room-sweep`), and the daemon keeps running under the same pid. Keep that dump with the report of the hang.

### Where a start spends its time

`porelo` and `porelod` write a line to the account's journal when a step of a task's start begins and another when it
ends, always and with the level `debug`. Read them, follow them, or ask only for those since the machine started:

```
journalctl --user -t porelo-steps -o cat
journalctl --user -t porelo-steps -o cat -f
journalctl --user -t porelo-steps -o cat -b
```

```
2026-01-02T03:04:05.060Z porelo[4711] step=2 task=porelo-shop_fix-login start-image start
2026-01-02T03:04:17.295Z porelo[4711] step=2 task=porelo-shop_fix-login start-image end result=ok ms=12234
```

- **A line holds** the time in UTC, the program with its process ID, the step's number in that process, the task's
  container name, the step's name, and `start` or `end`. An end adds its result and the milliseconds the step took,
  measured apart from the clock. The task is `-` until the start has read its project.
- **A start as a whole is the step `start-task`**, from the moment the command or the daemon takes the start up until
  its task is up or the start has failed. Its end line says the result and the whole time, a person's answers in it
  included, and it comes before the agent's first run. It stands around all other steps of the start. `canceled` can be
  followed by a further `start-task` of the same command, when the person chose another way to start. A preview with
  `--dry-run` ends `ok` and makes no task.
- **The steps within it are** `start-request`, all a start does before the next one begins, `start-checkout`,
  `start-source`, `start-checks`, `start-credentials`, `start-workspace`, `start-conversation`, `start-image`,
  `start-container`, `start-files`, `start-helpers` and, after its end, `start-agent`. A start writes only those it
  takes, `start-checkout` once for each repository.
- **A start of a task that exists already**, running or stopped, writes `start-task` and `start-request` alone, and
  `--restarted` does so for each task it brings back. They end once the task is up; what the start then does in it, such
  as a run with a prompt, can still be refused.
- **The parts of the image** stand within `start-image`, whose own two lines go around them: `image-prepare` all a start
  does in this step before it asks for the image, such as the task's mailbox, its credential broker and its other
  helpers for the network, without a `cache=`, `image-base` the image it starts from, with the fetching of every image
  the build needs, `image-packages` the packages and settings every task needs, `image-agent` what the agent brings,
  with the user and the paths it runs under, `image-project` the packages and commands the project or its ecosystem
  adapter names, and `image-end` the labels and the writing of the image. `image-agent` stands twice where a project
  names something, once before `image-project` and once after it, in the order the image is built.
- **The end of a part says what came from podman's cache**: `cache=all`, `cache=some` or `cache=none`, counted in steps.
  For `image-base` it is Porelo's own answer, not podman's, counted in images: whether the base image and those a line
  copies from were on this machine when the image's building began. A project's base image that is missing is fetched
  before that, when the start checks how a container reaches this machine: that time is in `start-source`, and
  `image-base` then says `cache=all`.
- **A part's time** runs from podman's line for its first step to its line for the first step of the next part, or to
  the end of the build. `image-base` begins earlier, before Porelo looks for the images and fetches the missing ones.
  `image-prepare` runs from the beginning of `start-image` until the start asks for the image.
  Waiting for another build of the project is in `start-image` alone.
- **`image-other`** stands for the whole build after the fetching where podman counts other steps than Porelo wrote, as
  with a second `FROM` or a here-document among the project's lines. A command that prints a line exactly like one
  of podman's can begin a part too early or have its step counted as taken from the cache.
- **An image built without a start**, as `porelo task prepare` does, writes none of these lines.
- **The check before a start**, the daemon's `CanStart`, writes lines for its parts, with the task `-`: `check-machine`,
  `check-credentials`, `check-upstream`, and for each repository `check-source-branches`, `check-source-history` and
  `check-source-push`. Repositories are asked at the same time, so their lines overlap and only the number tells them
  apart; none names a repository. A push asked beside the branches shows only what was still waited for. A start makes
  these checks inside its own steps and writes none of them.
- **A check takes over a repository's good answer** from a check before it for thirty seconds from the moment it came,
  without a line, when the question is the same: the address, the branch and the task's branch. A refusal is never taken
  over. Every answer ends at once when something on this machine changes that decides who reaches a repository, such as
  the vault, whether it is open, the credentials, a confirmed host key, a kept address, the project's file or a forge
  adapter. Nothing is taken over where such a change does not show: with a key of your ssh agent, a credential from a
  file or an environment variable, or a token the host's own forge lends. The answers are only in the daemon's memory.
- **A start asks every repository anew**, whatever a check heard a moment before. It asks each once, for its branches
  and tags together, and fetches only what its copy on this machine lacks.
- **A start that reads every repository** brings up to six of them up to date at the same time, says their lines in the
  project's order and counts each one as it ends. Each is read at its newest main or not at all: one whose host does
  not answer is named with those words and left out, also where this machine keeps an older copy, and one whose host
  refuses is named with the refusal. The count ends at the full number either way. Without a network the task starts
  with none of them; a start with a repository of its own goes on with its older copy and warns, as `--read-only` does.
- **A start that draws its key from a stock with no certified key left** is told so first, before its project is taken
  and any credential is checked.
- **A start checks its credentials once**, and one check opens the vault once, and again after a sign-in.
- **A listed start names a step from its acceptance on**: `CHECKOUT` with a new checkout, `SOURCE` otherwise. The log
  keeps the time before the launch in `start-request`.
- **A check whose caller has gone ends**, with the questions it asked, and nothing of it is taken over.
- **A wait for a person's answer** is a step of its own, begun before the question is shown: `wait-question` for a
  question at a terminal, `wait-passphrase` for a passphrase, `wait-secret` for a token or a key typed in,
  `wait-clearance` for a blocked connection, `wait-sign-in` for a sign-in at a service or with an agent, and
  `wait-certificate` for a certificate from the person's own computer. It is `ok` when an answer came, a refusal too,
  `canceled` when the time ran out, the input ended, or whoever was asked went away, and `failed` when the question could
  not be put or its answer not be read. A pasted key of many lines is one wait. The task is named for a clearance question,
  for attaching to a stopped task and for what a start or a task's return asks once its container's name is known, and is
  `-` everywhere else. A wait within a step of a start counts in that step's milliseconds too.
- **No wait is written** where nobody is asked: without a terminal, for an answer given beforehand such as `--yes`, and for
  clearance that allows or denies everything by itself. `porelo-host` writes none, nor do questions of the programs Porelo
  only starts, such as `ssh-keygen`, `keepassxc-cli` or an agent's own login screen. A start over ssh, whose certificate
  the person's computer signs by itself, writes none for it either.
- **The result is** `ok`, `failed`, or `canceled` when it was called off or a start begins again with other options. `check-machine`,
  `check-credentials` and `check-upstream` failed when they refuse the start, the lines for a repository when it gave no
  answer, `check-source-history` also when the repository lacks the commit. A branch that is missing or taken refuses the
  start after an answer, so its line says `ok`. A check for a new checkout looks at the machine twice and writes
  `check-machine` twice.
- **Two lines are one step** when program, process ID and number are the same within one start of the machine: an end
  belongs to the latest open start before it. `step=1` of a process ID begins a new process.
- **A start line without an end** is a step still running while its process lives. When the process is gone, the step was
  cut off: Ctrl-C and a kill leave no end.
- **No line holds** a directory, a repository, a prompt, a cause or anything else a step says of itself. Whoever may read
  the account's journal can read the lines, and the journal's own settings say how long it keeps them.
- **A line with `event=`** in the place of `step=` tells a change of a running task, not a step: see
  [status and activity](commands-details.md#status-and-activity).
- **Without a journal there are no lines**, and the start goes on. A line that takes longer than a second is given up, and
  that process tries none for a minute.

### Reaching it from another computer

Nothing listens on the network. You reach the daemon through ssh as the account it runs for, in one of two
ways:

- **Through the ssh session itself.** `porelo daemon connect` joins its standard input and output to the
  socket, so `ssh HOST porelo daemon connect` (or the same as an ssh `ProxyCommand`) gives a client the
  daemon's connection, over which it speaks HTTP/1.1. No socket file is made on your side, and the connection lasts as long as the ssh
  command: once nobody reads its standard output any more, the bridge closes the daemon's connection and exits with 70
  within seconds, though the daemon is silent or goes on sending. Silence alone never ends it, and a client that ends
  its input after the request still gets the whole answer. It is one connection, so each stream a client keeps open,
  such as a watch and two log tails, is an ssh session of its own. If no daemon runs, it says so on standard
  error and exits with 69.
- **Through a forwarded socket.** `ssh -L` can forward a local socket file to the remote
  `$XDG_RUNTIME_DIR/porelo/porelod.sock`, and a client then opens the local file, as many times as it likes over
  the one forward. The socket file and the forward's lifetime are yours to manage. Where SELinux enforces, the
  forward needs this package's policy module loaded, and `porelo doctor` names an older one.

If the daemon is not running, `ssh HOST systemctl --user start porelod` starts it under systemd, supervised
and restarted on failure, instead of leaving an unsupervised process behind an ssh command. For it to keep
running after you disconnect, the account needs lingering.

## The terminal in a task

- An agent in a task runs in a tmux session inside its container: that is what lets you close the window and
  come back to it. Porelo sets the session up to feel like the terminal outside. Esc arrives within 10 ms,
  and Shift+Enter, Ctrl and Alt keys arrive. Focus, true color, the clipboard (OSC 52), links and the window
  title pass.
- The mouse wheel goes to an agent that asked for the mouse. Measured with tmux 3.4, the version of the
  default base image, these differences remain:

- **Scrolling back.** The session's history is tmux's, not your terminal's: your terminal's own scrollback holds
  nothing of it. The wheel, PageUp and Shift+PageUp scroll tmux's history wherever the agent writes into it, and
  PageDown and Shift+PageDown scroll back down. While scrolled back, keys go to tmux rather than to the agent, until
  you scroll to the bottom or press `q`.
  An agent that draws its own screen, as Oh My Pi does, gets the wheel and PageUp itself and scrolls its own view.
- **Selecting text with the mouse** selects in tmux and copies to your clipboard. Your terminal's own selection is
  reached with Shift held, in most terminals.
- **Shift+Enter in xterm's form** arrives at the agent in the CSI u form.
- **Images** reach the terminal only from a program that wraps them for tmux; most agents do not.

- **Leaving without ending it.** Press Ctrl+b, then d: tmux detaches, the session and the agent go on, and
  `porelo task attach TASK` or `porelo task start TASK` at a terminal brings you back. The task's status line
  always says so, at its right end. Porelo sets no prefix of its own, so this is tmux's default; a prefix set
  in your own `$XDG_CONFIG_HOME/porelo/tmux.conf` (below) takes its place, and the status line names it.
- Ctrl+z does not leave: it stops the attach in your terminal, and the task waits there until `fg`. Closing
  the terminal window detaches the same way. Leaving the agent itself, with its own quit command, ends the
  session.

- **Your own settings.** A file `$XDG_CONFIG_HOME/porelo/tmux.conf` is copied into each task you start,
  read-only for the agent, and read after Porelo's settings: key bindings, the prefix, the mouse and colors,
  set once for all your tasks with no image rebuilt. It takes effect for tasks started after you change it.
- These settings are applied again after it, because Porelo depends on them: how much a session remembers
  (`history-limit`), which `porelo task attach` states, the terminal the agent is told it has
  (`default-terminal`), and the way to leave: the status line is on, `d` after the prefix detaches, and the
  hint is added to the end of your own `status-right`.

## Handing a file to a running task

A task's work comes from its repository, but some things a task needs never belong in git: a build log, a
screenshot, a specification, a data extract. `porelo task give TASK FILE` hands such a file to a running task, and
the agent finds it in `/porelo/files`.

- **`/porelo/files` holds nothing else**, in every task, whatever the agent and the image, from the moment the task
  starts. So a prompt can say "read what arrives in `/porelo/files`" before anything has arrived, and an agent can be
  told to read all of it.
- **A file appears whole or not at all**, owned by root and readable by the agent, which cannot change or remove
  it. It is never in `/workspace`, so nothing the agent commits takes it out through the gate.
- **The same name replaces the file**, and `porelo task take-back TASK NAME` removes it.
- **It lives as long as the container**: a stop and a start keep it, since the container keeps its files, and
  removing the task removes it. A task created again under the same name starts with an empty `/porelo/files`.
- **The largest file a task takes** is `limits.hand_in` in the [project file](project-file.md), 64 MiB unless it
  says otherwise, fixed when the task starts like its other limits.
- **Work leaves through the gate**, never by this way; a single file is
  [taken out by a person](#taking-a-file-out-of-a-task).
- **Every hand-in is written down**: who, when, which task, the name, the size and the sha256, never the content.
  `porelo task files TASK` shows it, also after the task is gone, and `porelo task status TASK` lists what the task
  holds now. It records what Porelo did: a file copied into a container with `podman cp` is not in it.
- **A base image that already has `/porelo` is refused** when the task's image is built, naming the image: Porelo
  keeps that directory for itself, so that everything in it arrived the same way.

An interface on another computer hands a file over the daemon's socket in parts, so the same works from wherever
the socket reaches.

**A task's own porelo-mcp hands in what it fetched**, such as a file somebody attached, through the call
`HandInFetched`. Only the task's own socket has it, and only for that task; it is never a tool of the agent's.

- **The address is written down and shown**: `porelo task files`, `porelo task status` and the event log name
  it as "fetched from"; the daemon's `Review` and `ReviewPage` carry it as the `from` of a file's `origin`. It is what
  porelo-mcp reported: nobody verified it, and Porelo never opens it. It is `https`,
  at most 2048 characters, without a user, a query or a fragment. A secret in its path cannot be recognized: the
  address is kept and shown as it is.
- **`by` names the account the daemon runs as**, as for a file handed in by hand; only the address tells a fetched
  file apart.
- **A fetched file replaces only a fetched one.** A name that a person's or Porelo's file holds is refused, and so is
  every fetched file while the task's record of hand-ins does not read. A person's file replaces a fetched one.
- **One fetched file is on its way at a time** per task; one nobody continues is dropped after 10 minutes. A person's
  hand-ins are not counted and do not wait for it.
- **The line typed to an agent at rest counts fetched files and never names them**: their names come from outside, and
  what is typed is a turn the agent acts on.
- **Another task of the project is not told the address** in its list of tasks or in a child's record. A task that
  reviews the work is, so that it does not take the file for one a person handed in.

## Taking a file out of a task

`porelo task take-out TASK PATH [DESTINATION]` copies one file of a task into a new file on this machine. `PATH` is the
file's whole path in the task. `DESTINATION` is the new file or a folder that is there; without it the file goes into
the current folder. It works for a running task and for a stopped one, which stays stopped.

- **You are reminded each time** that the file comes from an agent and may do harm when it is opened or run. Only `y`
  takes it; otherwise nothing is read or written. Without a terminal the command refuses, unless `--accept-reminder`
  says that you know.
- **Porelo does not open, unpack or check the file.** It prints the size and the sha256 of what it wrote.
- **The new file replaces nothing**, a link that leads nowhere included, is yours alone to read and cannot be run. It is
  there whole or not at all: until then its content is in a file beside it whose name begins with `.porelo-` and ends
  with `.part`.
- **Its name is the one you typed**, never one the task chose. A folder whose file system has no hard links, such as
  that of many USB sticks, is refused; take the file into another folder and copy it from there.
- **Only a plain file comes out**, one at a time: a folder, a pipe, a socket or a device is refused. So is a path
  through a folder with a `*` in its name, for which podman could find another folder.
- **The largest file** is `limits.take_out` in the [project file](project-file.md), 64 MiB unless it says otherwise,
  fixed when the task is made. The bytes that come are counted, whatever size the file says it has. A task whose limit
  cannot be read lets nothing out.
- **Under gVisor** a running task gives out only a file its agent can read, by a path without a link; for any other,
  stop the task first.
- **Every file is written down** before any of it is handed over: who, when, which run, the path, the size and the
  sha256, never the content, in `$XDG_STATE_HOME/porelo/taken-files/` and in the [event log](security.md#the-event-log).
  The record outlives the task. A copy made with `podman cp` is not in it.

An interface on another computer takes a file out over the daemon's socket in parts, with the calls `TakeOut` and
`FilesOf`, which lists a folder to choose from, a directory of the host a person had mounted included, and names a place
Porelo itself mounted into the task as one it does not read. Only the person's socket has them, never a task's.

## Sharing a directory of the host with a task

`--host-directory DIR` at a task's first start mounts a directory of the host the task runs on at `/porelo/exchange`. The
person and the task both read, change and delete what is in it. [What this opens](security.md#a-directory-of-the-host-in-a-task)
is why Porelo asks first.

- **You are reminded once** for a task and its directory: a later start of the same task asks nothing. Without a terminal
  the start is refused, unless `--accept-reminder` says that you know; `--yes` does not.
- **The path is absolute and one of the host the task runs on**, which for a task on another host is that host.
- **Refused are** a directory that is not there, a file, a directory that stays closed (Porelo's own, the containers' and the
  SSH directory, with all that hold them or lie in them), and one on a file system without access lists.
- **It is chosen at the first start only.** A task that exists takes no other directory and none later.
- **A file that is there already keeps its rights.** One closed to others, and one that either side closes later (mode
  `0600`), stays closed to the other side. What is made in the directory from then on is open to both.
- **A stop, a start and a restart of the machine keep the directory.** Where it is gone, or another one stands at its path,
  the start is refused, names it, and the task stays stopped with its work. Put the directory back to go on.
- **Several tasks may use the same directory.**
- **A task under gVisor has none: the start is refused.** gVisor judges by owner, group and mode alone, and Porelo opens
  the directory by its access list. Give such a task files with `porelo task give` and fetch them with
  `porelo task take-out`, or start it in a project without `runtime: gvisor`. Where podman itself is set to run every
  container with `runsc`, the start is refused too.
- **Removing the task leaves the directory and every file in it**, and takes Porelo's entries from the directory's access
  list, unless another task still uses it. Files the task made keep belonging to the agent's user of the container, and
  the entries of the files themselves stay.
- **`porelo task status` names the directory.**

## Being told what the build of a push did

- The task listing takes review waiting from the gate's waiting list, using the task's recorded security
  class. An online push that passed on asks for no review, even while its ref remains in the mirror. Guarded
  and offline work keeps its review signal until the gate no longer lists its recorded ref.
- Rescued work remains in the gate's review queue; a name ending in `-rescued` alone does not associate it
  with another task. A clearance question remains a separate reason a running task needs an answer.

### Forwarding a push

- A task in an `online` project pushes to its gate, which passes the task's own branch on to the upstream at
  once as `porelo/<task>`, or as the name the project's [`branch` block](project-file.md#branch) makes, or, in
  `default`, onto the [branch its start took](commands-details.md#making-one-task-online), and
  the forge builds it somewhere the task cannot see. A forge that has not taken the push within
  `limits.pass_on`, two minutes unless the project file says otherwise and fixed when the task starts, is
  ended there.
- The gate then asks the forge whether its branch holds the push, since a forge may set it and stall after -
  for 30 seconds at most, or the limit when that is shorter, so the agent waits that much longer: if it does,
  the agent's push succeeds; if not, or if the forge does not say, the push fails with "the forge did not
  answer" and which of the two it was, the gate keeps nothing of it, and the agent pushes again.
- The forge may still take that push after the gate asked, so the push again first asks the forge what the task's
  branch holds. It replaces that only when this gate sent it, the stalled push included; a commit anybody else put there
  stays, and the push is refused.
- A task that [goes on in a pull request](how-it-works-details.md#going-on-in-a-pull-request) pushes to that pull
  request's branch. Its refused work is kept at the gate and waits for you.
- A person's approval forwards within the same limit, and on a silent forge it ends with the same words,
  telling the person to approve again: that sends the same reviewed commit to the same branch.
- When the project file names the forge, Porelo follows every commit the task pushes and hands the build's
  verdict into the task as it changes - the task asks for nothing and holds no forge credential:

See the example in [Being told what the build of a push did](running.md#being-told-what-the-build-of-a-push-did).

### Build delivery and polling

- **Only in `online`**: in `guarded` the forge builds nothing until a person approves the work at the gate, and in
  `offline` there is no build. A project of either class with a `builds` section is refused when it is read.
- **What arrives in `/porelo/files`**, with `by` "porelo": `build-<first 12 of commit>.txt`, the verdict - one of
  `queued`, `running`, `success`, `failure`, `cancelled`, `unknown`, or the gate's `none` - one line per workflow run with its state, and,
  once it is `failure` or final, one line per job with its result and its log's file.
- **Log files:** `build-<first 12 of commit>-<n>.log`, the last 64 KiB of a job's log
  as text - less when more than 32 logs share 2 MiB - for each failed job, or for every job with `logs: all`. `<n>` is
  the job's place in that list, so the failed job's log is the file its `job:` line names, not `-1.log`. The file is
  replaced as the verdict changes.
- **The gate's `none` is said at the push**, at once, when no build of that push is reported while the task runs: the
  push waits at the gate for a person, the project follows no builds, or the watch that reports the task's builds did
  not start or is no longer running. `detail` says which.
- **A verdict is final only when every workflow is**: one that finishes first, a Shared rules check, is not the
  Build. A final commit is still asked every two minutes, so a workflow started later, by hand too, is followed and
  replaces `build-<commit>.txt`. A run's change of state alone does not replace the file, so it does not wake the
  agent: it is written down for the window, which shows one line per run. A failure while
  another run still goes on keeps the build asked every 20 seconds.
- **A wait ends**: two hours after the last change of a finished commit's verdict, after two hours of a build without
  a verdict, or when the task stops.
  A rate limit, a credential the forge refused, a repository it does not show and a shut vault are each said in the
  verdict's detail, never as a failed build.
- **Porelo keeps no copy of a log.** What it writes down is which builds it delivered - commit, verdict, each job's
  result and its log's name, size and sha256 - and that outlives the task. `porelo task status TASK` shows the builds.
- **The forge is read from the host**, by a build reader Porelo starts beside the task; its API host is not something
  the task can reach. Readers are packages of their own, installed beside Porelo from the same repositories - for
  GitHub, `sudo apt install porelo-adapter-github` or `sudo dnf install porelo-adapter-github`, which puts it at
  `/usr/libexec/porelo/adapters/github/adapter`. Writing one is in [writing a build reader](build-readers.md).

### Builds of a checkout's sources

- **In an `online` project, each source a task's work was pushed to is followed**, beside the checkout's own repository.
  In `guarded` and `offline` none is: its row shows its push alone.
- **Its files name its directory:** `build-<directory>-<first 12 of commit>.txt`, with a `directory` line, and
  `build-<directory>-<first 12 of commit>-<n>.log` for each failed job. In `<directory>` every character that is neither
  a letter, a digit, a dot nor an underscore is `-`, and 40 characters are kept.
- **The helper that follows a source starts when it is first pushed to**, not with the task. A resume starts it again
  for each source that holds a commit of the task, and goes on without one that does not come up. It ends with the task.
- **A source nothing can read is named**, in its `buildProblem` and in `porelo task status TASK`: no build reader serves
  its address, or its credential is missing. The others are followed. Once that is put right, the task's next push or
  start follows it.
- **The task counts as built** (`built` in its row) once the newest commit of each followed source, and of the checkout's
  own repository where its builds are followed, is `success`. One `failure` or `cancelled` makes it `failure`; anything
  else is `pending`, a source the newest work did not reach included. A source without changes is left out, and so is one
  that nothing can read, which its `buildProblem` names.

### Missing build credentials on a host

- On a host, a project without its own `builds` declaration can use the builds named in the host's current
  project file. This applies to `guarded` and `online` tasks with an upstream branch. If no credential answers
  what the builds need, or the one that does holds no value in this account's vault, work can still start without
  a build reader.
- The daemon's `CanStart` keeps `ready: true` and returns one entry in `missing`, with `for: "builds"`, the
  `need` (the instance of the adapter that reads the builds, the service `build`, the function `read-status` and
  the holder, the person), the id of the credential found whose value is missing in `credential` (absent when
  none answers the need), the adapter in `forge` (as the project's `builds.adapter` names it), and
  `afterStore: "ask-again"`. `storeCommand` is `["porelo", "host", "forge-token"]` for the person's token at the
  host's own forge, which that command declares, and a `porelo credentials declare` command for any other
  instance. Run that command, then ask `CanStart` again.
- The list is empty when a credential answers and its value is held, off a host, or when no project is chosen;
  a shut vault answers `VAULT_LOCKED` with `missing` empty. Show unknown `for` and `afterStore` values as they
  come.

- A task that started without that credential carries the same fields in its optional `buildsCredential`,
  with `afterStore: "restart"`. Storing the credential alone does not start its build reader: restart the
  task. `buildProblem` keeps the sentence for clients that show text; it names the instance, the service and the
  holder. These fields describe the recorded start and do not read the vault again during a task listing. Task
  records that name no need carry no typed credential.
- A person's `porelo build status` query on the host gives the same sentence in its unknown verdict's
  `detail`, without a structured credential field.

## Asking what a branch or a commit built

Ask the same forge reader without starting a task:

See the example in [Asking what a branch or a commit built](running.md#asking-what-a-branch-or-a-commit-built).

- The project must name `builds:` and be `online`. The default log policy is `failure`; `--logs=all` asks for
  every job's log and `--logs=none` asks for none. Human output lists runs by trigger and id, with their jobs
  under them; jobs without an unambiguous matching run are listed apart. A failed job's named failed tests
  replace its log, one line per test, at most 50 lines of 200 code points each.
- Its HTTPS page is shown only on the selected repository upstream's host. JSON carries the run and job
  metadata; a failed job with named tests has an empty `log` field. In a checkout of a project, omit `-p` and
  `-r` to use the project and repository its origin matches. A query never adds a checkout to `default`.
- The token stays on the host, in the vault and the reader's socket calls; human output escapes terminal
  controls in the forge's text.

A failed or cancelled build exits 1; a queued, running, successful or unknown build exits 0. A refused query exits
separately and names the next action; the [command reference](commands.md#build) lists every code and the JSON
fields.

## The reasoning effort a task is started with

An agent whose definition declares an `effort` section takes a reasoning effort, one of the values it lists in its
own words (`porelo agents --verbose` shows them). `porelo task start --effort high`, or `Start`'s `effort` from a
window, hands it over as the definition says; without one nothing is passed and the agent runs on its own.

- **Checked before anything is made.** A value the agent does not list, or any for an agent that lists none, refuses
  the start with exit code 64, naming the values it takes. The daemon's `CanStart` answers the same,
  `EFFORT_REFUSED`.
- **Fixed for the task's life.** The task keeps its effort for every later run and `task attach`; starting it again
  with another is refused.
- **Shown** on the task's row in `List` and `Watch` and in its record.

## The parts and place of a task's run

The ideas behind the parts, and the rules Porelo keeps itself, are on [What a task may do](rights.md#the-parts-of-a-start).

### Parts and defaults

A task records four parts besides its workspace at its first start:

| Part | Meaning |
|---|---|
| `rights` | What it may do: `push`, `reply`, `openThreads`, `resolveThreads`, `start`, `stop`, `done`, `report`, `reject`. |
| `readLanded` | The tasks of its project whose landed work it reads. |
| `projectServices` | Whether it gets the project's credentials, package repositories, hosts, and the containers its builds may start. |
| `toolGrants` | What it may call of each service the project file lists under `signed` and each server under `mcp_servers`. |

The daemon's `Start` and `CanStart` take them as members of their own, as `porelo task
start` takes `--right` (repeatable), `--read-landed` and the `--grant-` options; `projectServices` is a member of the
contract alone.

A task with a gate works at a place: a gate push, named by its task's name and, for a repository
other than the project's own, by that repository; a pull request by its https address; or its own pull request
(`ownPullRequest`, `--place own`). A start naming no part and no place, as `porelo task start` and the window do,
works at its own gate push with `push`, `reply` and the project's services.

Absent and empty differ: an absent member takes its default, an empty list holds nothing. Any named `rights` replace
the default set. Which defaults apply is decided by the workspace, which Porelo reads from the place and never from
what the start claims:

- **Its own work**: its own gate push, or the pull request open from its branch. Absent rights are `push` and
  `reply`, the services are on, and absent `toolGrants` are all the project file releases.
- **Another task's work**: another task's push that waits at the gate of the project, or a pull request of the
  project that is not the task's own, the one its forge names as open from the task's branch being another, or the
  task being new or having recorded another task's work. It has no default rights, and a start there naming none
  is refused; its services are always off, and it may call nothing of a signed service.
- **No gate** (`--read-only`, `--all-repositories`, `--no-gate`): absent rights are none, the services are on, and absent
  `toolGrants` are all the project file releases.

### Start validation

A task writes at every pull request as the forge instance's account, whoever opened it and whichever branch it is
open from; the vault is asked only for the instance's token. `writeAs`, `role` and `reads`, which no start takes, are
refused as `InvalidParameter`, never ignored; a record of a task made before, which still keeps `writeAs`, is read
and the member ignored.

A start is refused before anything is made, whether the task runs or not. Porelo's own start rules refuse it as
`StartRuleBroken` with the rule and the part that breaks it: `foreignWorkNamesNoRights` (another task's work with no
rights named), `foreignWorkLeadsOut` (`push`, the project's services, a grant or another way out at another
task's work), `serverNotListed` and `toolNotReleased` (a grant the project file does not release),
`rejectWithPush`, `rejectOverOwnWork` (`reject` anywhere but at another task's work) and `pushWithoutOwnWork` (`push` for a task
without a gate).

### A waiting gate push

- Another task's push is taken where it waits at the gate of the task's own project (`--place push:NAME`,
  `gatePush` with `name` and, for another repository, `repository`): the push named by the task's own name in
  another repository is another task's too.
- A push in a repository the project does not name is refused as `PlaceUnreadable` (`NotInProject`), a name
  nothing waits under as `PlaceUnreadable` (`NoSuchPush`), and a project file that does not read as
  `PlaceUnreadable` (`NotInProject`).
- Once the task is made, its run begins there: the push's head and base are pinned into the task's own
  repository, which its gate alone serves, and its workspace moves to that head; the push's threads at the
  gate are its conversation, and its items go into them as `task NAME`, without an account and without
  leaving the machine.
- A push that moves while the task reads it leaves the task at the commit it was pinned to; a start of the
  task again pins the head that waits then.

### Pull request access and identity

- A pull request named by its https address is refused for a task without a gate, at a repository the project
  does not name (`PlaceUnreadable`, `NotInProject`), before any token is lent, at a host whose forge this
  machine cannot resolve from its project, credential metadata or installed adapter descriptions (`UnknownForge`),
  and as `PlaceUnreadable` when its adapter is not installed (`ForgeAdapterMissing`) or no credential can be lent
  for `review: read` (`MissingForgeToken`). Missing and colliding credentials name the complete need; a collision
  also names both credential ids.

- The task's own pull request is the one open from the task's branch, the one its builds are read from, at
  the upstream of its repository: the forge's adapter is asked at each start, with the forge's token lent for
  that call alone, and the answer is never kept.
- A task whose repository names no upstream, or from whose branch none is open, is refused as `NoPullRequest`
  with the branch, and a pull request named by its address is never taken for another task's work because
  that lookup failed; an adapter or a forge that does not answer is refused as `PlaceUnreadable`
  (`Unreachable`), and a token the forge refuses as `PlaceUnreadable` (`MissingForgeToken`).
- A repository is named by its key or its full name.

### Persistence and held review items

The task keeps its parts and place through a stop and a reboot. Starting it again with no part named keeps them;
naming different ones is refused as `RightsChanged`. An act its rights lack is refused with the rule
`RightMissing: <right> (<act>)`: in the refusal of what the task handed to its mailbox, and in its gate's log for a
push, which git shows the task only as a refused request.

Its row in `List` and `Watch` and its record in `porelo task records --json` carry `workspace`
(`own`, `foreign`, `readOnly`, `allRepositories` or `none`), the five parts, each written out, `place` and `held`,
the number of review items held back from the run, which only a pull request holds: every item at a `guarded`
project's, and a submission no certified key signed at an `online` project's.

At a gate push a task's items go at
once, signed or not, and at an `online` project's pull request a signed submission's items go at once, each an
`unheld` line of the event log with its task and place; a task without a gate has no place. A task
whose hold journal cannot be read is listed without `held`, and the daemon's log and the `holds` line of `porelo
doctor` name it; the other tasks are listed as before.

A task that runs again at its place says before it starts how many held items of its earlier run nobody decided on,
comments withheld from it included: `3 held items of the earlier run lapse`. A new task at the same place lapses
nothing.

### Rejecting a waiting push

A task that reads another task's waiting push and holds the right `reject` may discard that push, as `porelo gate
reject` does: it sends one submission to its mailbox's review address holding one result with `porelo/judgment`
`reject`, whose message is the reason, at most 2000 characters.

Its start records the right only with another
task's work and without `push`; any other start holding it is refused as `StartRuleBroken` (`rejectWithPush`,
`rejectOverOwnWork`).

The reject is judged before anything of the submission goes on, by what the task's start
recorded and never by what the submission names, signed or not: a task without the right is refused with the
rule `RightMissing`, naming `reject`, a push of its own container, one its place does not name, one that moved since
the run was pinned, one gone, and one the upstream already has (read anew when it acts) are refused, and nothing is
discarded.

Its comments and replies go first and the push is discarded last, only while it still points at the
commit the run was pinned to. The task that pushed that commit is told the reason in a note from the rejecting task,
`task:PROJECT:TASK`, never from a person; the event log's `rejected` entry names the rejecting task in its detail,
and `review open` answers `rejectedBy` with it.

## Values a task is started with

A project can declare values a task of it is started with, under `parameters` in the
[project file](project-file.md): the kind of work, a ticket, a label. Each is handed in at the start:

- `--set type=bugfix` gives the value itself.
- `--set ticket` takes the value of the declaration's variable (`env`, `PORELO_PARAM_TICKET` by default) from your
  shell.
- `--set-file values.yml` reads `NAME: VALUE` lines from a file; repeatable, the last file winning.
- `--set-env` takes every declared variable your shell has set.

Nothing is taken from your shell without `--set NAME` or `--set-env`, so a variable left over from yesterday does not
name today's task. Given more than once, `--set` wins over a file, a file over your shell, your shell over the
declaration's `default`.

- **Checked before anything is made.** A value outside its declaration, a name the project does not declare, or a
  required value missing refuses the start, naming what is allowed. The daemon's `CanStart` answers the same,
  `PARAMETER_REFUSED`.
- **Fixed for the task's life.** The task holds its values in its environment and its record; a later change to the
  project file does not reach it, and starting a stopped task again with `--set` is refused.
- **Shown with where each came from**: `porelo task status TASK` says `type=bugfix (command line)`, and the daemon's
  `Task` carries the same.
- **Seen by the agent, never changed by it**, in the declared variable and in its guide, below.
- **Not secrets.** They stand in the task's record, its listing and its environment. A credential belongs in the
  vault.

## What a task's agent is told

### Rights and completion

Within what the project's MCP endpoint allows, each task's endpoint carries `Start`, `Stop`, `Done` and `Report` only
where the rights its start recorded hold `start`, `stop`, `done` and `report`; a method its rights lack answers as
one the endpoint does not have. The project file's `mcp` section stays the upper bound for every task.

- A task whose MCP endpoint carries `Done` can declare its own work complete with `Done(task: CONTAINER)`. It
  still sends the room the completion message its instructions ask for. Porelo records completion on the
  host, outside the task's mailbox mount. Once the task stops or its observed activity is `IDLE`, its state
  is `done`, with no waiting reason.
- New output reports working again while keeping the declaration; an ended run keeps its `ENDED` activity. A
  later start clears completion. See [task status](commands.md) for the activity values.

### Reports

- A task whose MCP endpoint carries `Report`, and whose project file sets
  [`limits.reports`](project-file.md#limits), can report back to whoever started it with
  `Report(task: CONTAINER, kind: ..., text: ...)`: a kind of one line and 1 to 64 characters with no format
  character, the word the caller's brief asks for, which Porelo passes on unread, and a plain text of at most
  65536 characters, with no control characters but line breaks and no line separators or bidi controls.
- It is told the report's number, `1`, `2` and so on, in the sequence of the task's name: a later task of the
  same name goes on with it, so no number is given twice. Porelo keeps the reports on the host with the
  task's work records, outside the task's mounts, also after the task is removed, and knows nothing of what
  they say or who read them.
- The task's row in List and Watch carries `reports`, the number of its last report, 0 before the first, so a
  watcher is sent the row again when one arrives; `Reports(task, after)` on the person's socket, and
  `porelo task reports TASK --after N --json`, answer the reports numbered after `after` (all when it is
  absent), oldest first, at most 1 MiB of them, with `last`, the task's last number, and `more` when some
  were left out: the caller keeps the last number it read and asks again after it.
- Each record of `porelo task records --json` carries its task's reports, and `callerKey`, the key its start
  was given, when it was given one, so a caller finds the reports of the tasks it started. Its `task` is the
  container name and its `name` the task's own: the name of its branch `porelo/<name>` and of a start's
  `readLanded`. A call naming
  another task is refused with `NotItsOwn`, one where the project allows none or past its bound with
  `NotAllowed` naming `limits.reports`, and a kind or text out of these bounds with `InvalidParameter`, never
  trimmed or cut.
- Another task of the project is sent `reports: 0` in its own listing unless its endpoint reads output
  (`Logs` or `Tail`), and no task endpoint carries `Reports`.

### A task's screen

- A task whose [`view`](project-file.md) holds runs a virtual X screen of 1280 by 800 with a small window manager from
  its start on, `$DISPLAY` in the container naming it. It is started again when the task is brought back, and is empty
  then. One that cannot be started does not stop the task: the start says so in its line `view`.
- What the screen needs is a layer of the image, for bases with `apt`, `dnf` or `apk`: the X server, the window
  manager, fonts, and `xdotool` and ImageMagick's `import`, with which the agent uses and checks the screen itself. The
  image of a project without `view` is unchanged.
- With `browser: true` the image also holds `chromium`. Ubuntu has none as a package, so it comes from Debian's
  archive, for Ubuntu 24.04 and 26.04; on another Ubuntu release the image's build stops and names these two.
- `porelo task view TASK --stdio` speaks RFB, the protocol of VNC, on its standard input and output. It ends with its
  viewer, with the task, or when the daemon's `CloseView` ends it. It exits 69 when the task is not running, has no
  screen, runs under gVisor, or has a view open already.
- `List` says whether a view is open, in the row's `view`, which a task without a screen does not have.
- The keyboard is set to the layout `eu`, so that umlauts and accents arrive from the first key on.
- Who reaches the screen is in [security](security.md#the-screen-of-a-task).

### Shown pictures

- A task whose MCP endpoint carries `Show`, and whose project file sets
  [`limits.shown`](project-file.md#limits) above 0, can show its person a picture with
  `Show(task: CONTAINER, path: ...)`: a file in its `/workspace`, by an absolute path under it or one relative
  to it. Porelo reads it in the container as the agent's user, through no link at all, at most
  `limits.shown_bytes` of it, and keeps a copy only when its bytes are a PNG, JPEG, WebP, GIF or SVG. An SVG
  is parsed on the host and written anew from an allowlist, and only that cleaned SVG is kept; see
  [what a shown SVG can hold](security.md#what-a-shown-svg-can-hold). It answers the picture's number in the
  sequence of the task's name.
- An endpoint without `Show` does not carry the method at all. A path with `..`, outside the workspace or
  through a link is refused with `FileNameRefused`; a file of another kind with `NotAPicture`, naming what
  its bytes were read as, `svg` for an SVG Porelo refuses to clean; so is a picture whose header states more
  than 16384 pixels a side or 100000000 in all, or whose bytes end with its header, naming its kind; a larger
  one, or an SVG larger once cleaned, with `PictureTooLarge`; a project that allows none with `NotAllowed`
  naming `limits.shown`; a call naming another task with `NotItsOwn`. Past `limits.shown` the oldest picture
  is pushed out.
- Porelo keeps its copies on the host with the task's work records, outside the task's mounts, also after
  the task is removed: neither `porelo task remove` nor `records.kept_days` removes them, only
  `limits.shown` pushes them out. What a person opens is always Porelo's copy, named by Porelo's number;
  the name the agent gave is shown as text only.
- `Shown(task)` on the person's socket answers the kept pictures, oldest first, and, called with `more`, each
  change after, once: a new picture, or a pushed-out one again with `dropped: true`. `ShownContent(task, number,
  offset)` answers a picture's bytes in parts of at most 256 KiB. `porelo task shown TASK` lists them and
  `--save DIR` writes the copies. No task endpoint carries `Shown` or `ShownContent`.

### Guide file and notifications

- An agent learns what Porelo gives it in its task from one guide, which it takes into its standing
  instructions at every start when its definition declares how (`instructions`): Porelo writes it to
  `/run/porelo/guide/README.md`, mounted into the task and read only there. Where the task has a mailbox, the
  mailbox's text from [messages between tasks](messages.md#what-the-agent-is-told) follows it in the same
  file.
- A task with only a mailbox guide keeps that guide until it is made again.

- When a file arrives in `/porelo/files` - handed in by a person, or a build's verdict and its logs - and the
  agent waits at its prompt, Porelo hands it one line naming it, as it does for a message: never while a
  question to a person is open, and never for an agent whose definition says nothing about what its screen
  shows at rest.
- A file that arrived while the agent worked is announced once it rests; a verdict that changes is announced
  again.

The text is the same for every task of one Porelo version, word for word; a task started with
[values](#values-a-task-is-started-with) has a part naming each, and the variable it is in, after all of it:

The shared guide text is in [Porelo in this task](running.md#porelo-in-this-task).

## A file the task hands back

A task started with `--result NAME` (the daemon's `Start` takes `result`) finds `/run/porelo/result/` writable, and
its guide ends with a part naming the file:

The guide text is in [A file the task hands back](running.md#a-file-the-task-hands-back).

The name is one file's: no directory part, not `.` or `..`, no control character, at most 255 bytes of UTF-8;
anything else is refused before anything is made (exit 64). A task brought back keeps the name it was made with.

### Collecting a result

- The host takes the file at the task's end: when the task declares `Done`, when a prompt run ends, when a
  listing finds its agent ended or its container stopped, at a stop and when the task is removed; and on
  request, when the daemon's `Result` is called with `now`, while the task runs or after it ended, as long as
  its box is there. A take on request is made on the host, never inside the container.
- It moves the file out of the agent's reach before it looks at it, so a link or a pipe is never followed or
  opened, and puts it back afterwards by a hard link, which refuses to replace a file the agent wrote
  meanwhile; where the link is refused, as the kernel's `protected_hardlinks` refuses it for a file the agent's
  subordinate id owns under rootless podman, by a move that does not replace one either.
- What it took is kept on this machine, owner-only and outside every task mount, as one of four states:
  `handed` (with its text), `missing`, `too-large` (with the size the file's attributes give) or `unreadable`
  (a link, a directory, a file the host may not read, or one that is not UTF-8 text or holds a control
  character other than tab, line feed and carriage return).
- A newer file handed back replaces the one kept, and the time it was taken (`takenAt`, RFC 3339 UTC) moves
  only when its bytes differ. A take that finds no file to hand back keeps an earlier handed one; on request
  it is answered with what that take found (`found`: `missing`, `too-large` or `unreadable`), which is never
  kept. The file taken when the task declares `Done` is final for that run: no later take replaces it, and a
  `Done` that finds no file keeps the earlier one as the final one. A file written in place, not under another
  name and renamed, may be taken half written.
- A file left in the box by an earlier run of the task is that run's file at the next run's end: the box is not
  emptied between runs; each run's start forgets what was taken, its finality included.

### Result lifetime

What was taken outlives the container and the task's removal, so a person or an interface on another computer
reads it through the daemon's `Result` afterwards. The next start of the task forgets it, and so does the next
creation of its name; `porelo prune` removes one a removed task left.

### Where the container shares no folder with this machine

Under podman and gVisor the box is a folder of this machine, and nothing here applies. A runtime that shares no
folder keeps the box in the container:

- Porelo fetches the file before it stops or removes the container, after it ended every process of the agent's
  user. At the end of a run that leaves the task running, at `Done` and on request it fetches the file and ends
  nothing.
- **A task that dies without a stop, as when the machine loses its power, loses a result that was not fetched
  before.** What was fetched earlier stays.
- A listing does not fetch: it shows what was fetched before.
- **A fetch that fails holds a removal back until one succeeds.** The task stops all the same, and its file stays in
  the container. `task remove` is refused then, for a running and for a stopped task, and names the cause. Two ways
  lead on: start the task again and stop it once the cause is gone, which fetches the file and lets the task be
  removed, or `--force`, which removes it and says that the result is lost.
- Porelo's own removals never lose the file either. At the end of a start with `--rm` the task is kept, stopped, and
  the start says why; where porelod ends the task, its log says why, and `task remove` says it again. Clearing a
  project without `--force` stops at such a task.
- A container left running with only a part of what it is given, as when Porelo was killed while it put the files
  in, is stopped by the next `task start`; the one after that gives it everything.
- A task brought back keeps the file of its last run, with the time it was taken, until this run's own is fetched.
  What that fetch finds replaces it, also where it finds no file.
- A fetch that fails is said and never replaces what was kept. A file larger than 1 MiB is `too-large` with a size
  of one byte more than that, since only so much of it is read.
- `--host-directory` is refused, and the task has neither a mailbox nor a screen.

### A result that could not be saved

A file that could not be kept, on a full disk for instance, stays where it is, and no agent is started that could
write over it. Each of these tries to save it first:

- `task start` on a stopped task, or with a prompt on one whose run has ended, is refused (exit 70, reason
  `last_run_not_kept`), naming the cause and where the file is.
- `task attach`, and a `task start` at a terminal that goes into a running task, open a shell of the person's own
  where they would have started the agent again, and say so. Leaving that shell ends nothing; once the file can be
  saved, the next attach starts the agent.
- `task attach` on a stopped task whose session starts no agent opens its session, and says where the file is.

A file that can never be kept, being larger than 1 MiB or no readable text file, holds no start back. The run's end
and `task stop` say so and where it is, since the next run can overwrite it; `Result` and `task status --json` name
its state.

## A task that only reads, and files it is given

A planning stage that only thinks, such as an analysis or an estimate, runs as a task that reads its project's code,
reads what its service gives it, writes one result file, and changes nothing in any repository. The service, not the
agent, keeps what it found.

- `--read-only` (the daemon's `Start` takes `readOnly`) gives the task the repository `-r` names, to read
  instead of to work on: its main as this machine takes it, under `/workspace/<repository>/`, read only and
  without `.git`, with that repository's own agent, image and egress. It has no gate and nothing it can push,
  and its end asks nothing about work: without `--rm` it is stopped and kept, with its result, until
  `task remove`.
- It takes no `--all-repositories`, `--branch`, `--from`, `--no-gate` or `--upstream` (exit 64), and comes
  back only as it was made. `--all-repositories` is the same for every repository of the project.

### Given files

- `--given <name>=<file>` (the daemon's `Start` takes `given`, file name to text) gives the task a file to
  read at `/run/porelo/given/<name>`, read only.
- The name is one file's, as a result file's is; at most 16 files, each at most 1 MiB of UTF-8 text, and all
  of them, written as JSON, under the 4 MiB one daemon message carries; anything else is refused before
  anything is made (exit 64).
- The host keeps them owner-only and forgets them when the task is removed or its name made anew; a task
  brought back keeps them, and refuses `--given`.
- Porelo never reads what they hold, nor what a result file holds: `analysis.json` and `estimate.json` are
  the service's to check. `porelo task start --host` takes no `--given`, since a file's text goes there only
  on the start's input, never as arguments, and a task's own MCP start offers neither option.
- A window that starts a task on a host calls that host's own daemon's `Start`, over a forwarded socket or
  `porelo daemon connect`, and its `given` is taken there as on this machine.

The guide of a task that reads one repository, hands back `NAME` and was given `FILE` ends with these parts:

The guide text is in [A task that only reads, and files it is given](running.md#a-task-that-only-reads-and-files-it-is-given).

A task that reads every repository and hands back a file is told the same of its result file.

## A task with commit trailers

- A task of a project whose file names `commits.trailers` and that pushes through a gate pushes only commits
  that carry the filled lines, in the trailer block at the end of the message, below the subject and a blank
  line. Each template is filled from the task's values, once for every value of a list parameter, and one
  accepted line of a key is enough.
- Its gate, given each line as a repeatable `--trailer "Key: value"`, refuses a push that brings a commit
  without one, naming the first such commit, and puts its ref back, so the agent amends and pushes again; the
  trailers are read as git parses them, with the host's git configuration shut out. Only the task's own
  commits are judged: what a branch, a tag or another task's landed work already holds is not.
- The task's rescue, which Porelo pushes before removing it, is never refused for it. The lines are kept on
  the gate's recorded command line, so a task brought back is judged and told the same.

The guide text is in [A task with commit trailers](running.md#a-task-with-commit-trailers).

## A task's commit hook

- A task's image names Porelo's one `commit-msg` hook in its system git configuration (`core.hooksPath`), so
  inside a task it **replaces the repository's own hooks**: a hook under the workspace's `.git/hooks` does not run.
- For an agent whose definition names `commit_trailer.arguments` (see the
  [agent definition](https://github.com/porelo-ai/porelo/blob/main/agents/README.md)), the hook runs that command
  within 30 seconds and applies the trailer lines it prints, such as `Assisted-by: <tool>, <model>`. A command
  that fails or takes longer, a line that is no `Key: value`, or a key starting with `Porelo-` refuses the commit.
- Every `Co-Authored-By` line is removed. A message git would abort as empty is left alone.
- A commit made as root changes nothing and runs no command; the rescue's own commit runs no hook at all.
- The rescue takes what git sees: files git is told to ignore (`.gitignore`, `info/exclude`,
  `core.excludesFile`) and the content of a nested repository are not taken, and tracked files marked
  assume-unchanged or skip-worktree stop it with a message that says so.

## A task's MCP endpoint in its guide

- A task whose project gives it an [MCP endpoint](project-file.md#a-tasks-mcp-endpoint) is told so in its
  guide, in a part after all of the above, so the shared beginning stays the same: where the endpoint is, the
  header its own token goes in, how to speak MCP to it with nothing but `curl`, and the methods it carries,
  by name.
- Where it carries `Report` and the project's [`limits.reports`](project-file.md#limits) is above 0, the part
  ends with how to report back to whoever started the task: its own name, the bounds of a kind and of a text,
  how many times it may report, the refusals, and a worked call.
- The methods and the bound are read from the project's file at every start, so a task brought back is told
  what it has then; a task without an endpoint is told nothing of one. The part names the token's variable,
  never its value.

For a task `porelo-shop-fix` whose endpoint carries `List`, `Done` and `Report`, with `limits.reports: 2`:

The worked guide text is in [This task's MCP endpoint](running.md#this-tasks-mcp-endpoint).

## Adding your own tooling to a task

Two things are called "the agent", and they live in different places:

- **The agent package** (for example `porelo-agent-<name>`) installs **on the host**, as
  `/usr/libexec/porelo/adapters/<name>/adapter`. It is Porelo's adapter: it knows the agent's flags, where it keeps its
  credentials and how to read its output.
- **The agent's CLI** (for example `agent-a`) runs **inside the task image**.

### Agent distribution

- How the CLI gets into the image is up to the agent package. An agent's package (about 6 MB) carries a
  pinned URL and SHA-256, which Porelo puts into the generated `Containerfile`; podman's layer cache then
  downloads the CLI (about 320 MB) once per pinned version.
- Pi's package (about 70 MB) carries the tool itself, verified once where the package is built against a
  lockfile that pins every dependency by hash, so the image build downloads nothing for it.

### Image layers and rebuilds

A task image is built in three layers, in this order:

1. **base**: the distribution image the project names, plus an unprivileged `agent` user, `/workspace`,
   and `curl` with CA certificates;
2. **agent**: the pinned, verified download the agent package asked for, or a copy of what it carries;
3. **project**: your own lines.

`porelo task prepare -p PROJECT` builds a project's task image without starting a task, and
`--rebuild` says how much of it to discard:

| `--rebuild` | What it keeps |
|---|---|
| `CACHED` (the default) | whatever podman's cache still considers valid, exactly as a task start does |
| `AGENT` | the base image and its packages; the agent's tooling is rebuilt |
| `EVERYTHING` | nothing: the base image's packages are downloaded again |

- `CACHED` still runs the build and lets the cache decide layer by layer, so preparing and starting never
  disagree about what the image should contain. An unknown depth is refused rather than taken as the
  cheapest. `--agent` names whose tooling to install; with none installed, the image is prepared without an
  agent, for working inside the container by hand.
- The build's output is shown line by line while it runs, and `--dry-run` says what it would do.

Layer 2 needs network access **while the image is built**, to the vendor's download host, for an agent that
downloads its CLI. The egress firewall governs the running task, not the build. An air-gapped machine
needs a mirror for that URL, or an agent whose package carries the tool.

### Project tooling

Your tooling goes in layer 3, either inline in `project.yml`:

See the inline example in [Adding your own tooling to a task](running.md#adding-your-own-tooling-to-a-task).

or, for anything longer, in a file beside it:

```yaml
image:
  from: "ubuntu:24.04"
  run_file: "tooling.dockerinclude"
```

Use one or the other; Porelo refuses both together. Either holds `RUN`, `ARG` and `ENV` lines only, and
`COPY --from=<image>@sha256:<digest>` from an image pinned by its digest.

- **Your lines run as root**, before the image switches to the `agent` user, because installing packages is
  what they are almost always for.
- **They run after the agent layer**, so the agent's CLI is already there.
- `porelo task start --dry-run` shows what would be built without building it. The generated
  `Containerfile` is kept in `$XDG_DATA_HOME/porelo/build/<project>/` for you to read. It also lists the hosts the
  task may reach, each with who granted it, and a host the agent named with `--agent` or the project refuses as
  "refused on purpose", never as reachable - as the running task enforces it.

Nothing you add escapes the rest of the model: the container still starts with no capabilities and with
`NoNewPrivs`, and installing something does not widen what the task may reach.

### Network access at build and run time

**Build time and run time differ.** Your lines run while the image is built, which the firewall does not
govern, so they can fetch from anywhere. While the task runs, its resolver answers NXDOMAIN for every name
the project has not declared, so a tool that reaches out then fails to resolve. Two remedies, and you may
need both:

- fetch what the tool needs here, in the build, so the running task needs no network for it;
- if it really must reach out while the agent works (a package registry is the usual case), name the host
  in the project's `egress` section, where the grant is reviewed like any other change. See
  [what a task can reach](reach.md) and [the project file](project-file.md).

**A 401 on an anonymous fetch is not the vault's.** A `git clone` or `pip install` from a public forge inside a task
carries no credential of Porelo's, so Porelo's broker never sees it and cannot have refused it. A 401 there comes from
the forge or from the tool's own client. Look at the tool first, for example its HTTP version (`git -c
http.version=HTTP/1.1 clone …`), not at the vault.

## Containers a build starts for its tests

What to write and what a person sees is in [Running](running.md#containers-a-build-starts-for-its-tests); what such a
container may do, and what stays open, is in [security](security.md#the-containers-a-build-starts).

### What the task gets

- **Two variables:** `DOCKER_HOST=tcp://127.0.0.1:2375`, and `TESTCONTAINERS_RYUK_DISABLED=true`, since Porelo does that
  clean-up container's work itself. A build needs no setting of its own.
- **Only with images named:** a task of a project without `containers.images`, or one started without the project's
  services, has neither the variables nor the server.
- **The images, loaded at the start:** the start names each image this machine does not have before it loads it, which
  can take minutes, and says the digest of each. One that cannot be loaded stops the start, with its name and the reason.
  For a registry that wants a sign-in, the account's podman must hold it, as for `image.from`.
- **The list as it was at the start:** a task keeps it for its life, through a stop and a resume. A changed list needs a
  new task.

### What a first start proposes

The answer names the kinds of project recognized, the tools and versions known, and each project's request with its
source. Equal kinds and tools appear once with all their sources; a failure stays beside another adapter's success.
A discarded setup value makes its supplying adapter's tool version unknown and says why in the tool's failure. Other failures stand in
`failures`, apart from the remarks in `notes`. The terminal shows every failure once, with a tool's name where it
belongs to one, before asking, both in the short output and with `--notes`. These reports do not change the hash of
the proposed files ([the adapter answer](ecosystem-adapters.md#what-the-prompt-shows)).

An ecosystem adapter that finds an image a build starts puts it into the draft's `containers.images`, and the question
shows it as `container image  postgres:16`. An image without a tag is proposed with `:latest`, which is what the build
gets. Where the adapter cannot read the name, Porelo names each place and shows once what to write:

```
a build starts a container image that could not be read, at src/test/java/ShopTest.java:12; write each image it starts into the file:
  containers:
    images:
      - "postgres:16"
```

In `default`, each image is a setting like any other: a start asks before it allows a new one
([a repository's own settings](project-file-details.md#a-repositorys-own-settings-in-default)).

### What a refused build prints

The words reach the build as the answer of its container tool, which prints them in its own error:

| The build asks for | It prints |
|---|---|
| An image the project does not name | `the image 'redis:7' is not one of this project's: name it in the project file under containers.images and start the task anew` |
| A folder of the host | `HostConfig.Binds is refused: a task's containers get no folder, volume or mount` |
| A privileged container | `HostConfig.Privileged is refused: a task's containers are never privileged` |
| The host's network, or another container's | `HostConfig.NetworkMode is refused: a container joins no network but one its build made, and its ports are reached at the task's localhost` |
| To copy a link, or a device, into a container | `the archive is refused: 'bin/tool' is a link or a device, and only files and folders are copied into a container` |
| To copy a compressed archive | `the archive is refused: it is compressed with gzip, and only a plain one is read` |
| A second network for a container | `a container joins one network` |
| To join a running container to a network | `POST /networks/shop/connect is refused: a container joins its network when it is created, and stays in it` |
| To rename a container to a name in use | `the name 'db' is in use by another container` |
| To rename a container in a network to a name that is not among its aliases | `the container one is not renamed to 'db': in the network shop it takes only a name it was given as an alias when it was created` |
| To remove a network with containers in it | `the network shop has containers in it: remove them first` |
| One network too many | `a task has at most 16 networks at once: remove one first` |
| A listing filtered by a pattern of names | `filters.name is refused: a name is compared as it is, whole between ^ and $, and no other pattern is read` |
| A health check | `Healthcheck is refused: Porelo runs no healthcheck, so nothing here ever becomes healthy` |
| A UDP port | `the port 53/udp is refused: only TCP ports reach a task's container` |
| To start an ended container again | `the container db has ended, and an ended one is not started again: create a new one` |
| To build an image | `an image is not built in a task: name a ready one in the project file under containers.images` |
| One container too many | `a task has at most 32 containers at once: remove one first` |
| A call that is not served | `POST /volumes/create is not served in a task` |

### Files copied into and out of a container

Testcontainers' `withCopyFileToContainer`, `copyFileToContainer` and `copyFileFromContainer` work as with Docker: before the
container's start, such as a script PostgreSQL runs when it starts, and while it runs. The files belong to root.

- **The task's image does the copying:** Porelo uses its `tar`. An image without one starts containers all the same, and a
  copy says that `tar` is missing.
- **A variable with a `.` or a `-` in its name**, such as `discovery.type`: when the task's image has no `bash`, files are
  copied into such a container only after its start, and an earlier copy is refused with the variable's name. The image
  Porelo builds on Ubuntu, Debian, Fedora or Alpine is not affected. The same holds with any shell for a container whose
  image or build sets `PWD`, `OLDPWD` or `SHLVL`, since a shell sets these itself.
- **An ended container** takes no files and gives none.

The bounds are in [security](security.md#files-copied-into-and-out-of-a-container).

### What an inspect gives

An inspect of a container gives the variables the build set, exactly as it set them, and those of its image, as with
Docker; Spring Boot reads a database's password there. A variable both set has the build's value. A list of containers
and an inspect of an image give none. Who else can read them is in [security](security.md#the-variables-of-a-container).

### A new name for a container

A build can rename a container, before its start, while it runs and after its end. docker compose does so each time it
makes a container anew, so a build that uses it can run again in the same task.

- **A name is given once:** the new one is refused while another container of the task has it or is being made with it.
- **In a network** the new name must be one of the aliases the container was given when it was created, as docker compose
  gives it, since it is reached there by these alone. Its old name stays an alias in that network until the container is
  removed.

### Networks between containers

A build can make networks and create its containers in them, as Testcontainers does with `withNetwork` and
`withNetworkAliases`. Containers in one network find each other by their aliases, and by their names where the build
gave them.

- **Internal, whatever the build asks:** such a network leads nowhere outside, and an inspect of it says so.
- **One network for each container**, chosen when it is created, with at most 16 aliases.
- **The ports stay where they are:** a container in a network is reached from the task at the task's `127.0.0.1`, like
  any other.
- **Its addresses are Porelo's choice:** a subnet, a fixed address and a driver's options are refused.

### What does not work

- **A health check:** one the image declares does not run either, so a build that waits for `healthy` waits in vain. Wait
  for a port or a line of the log instead.
- **Starting an ended container again:** create a new one.
- **A folder of the host**, a volume, or a temporary file system.
- **Pulling an image that is not named:** a pull of a named one is answered at once and fetches nothing.
- **Building an image**, and any signal but `SIGKILL`; a stop waits at most 10 seconds.
- **A restart policy, and limits for one container:** taken without an error and without effect.

## Porelo in your own MCP client

`porelo-mcp stdio` offers Porelo's API as MCP tools to an MCP client you run on this machine, such as an agent, over
your own daemon socket. Which methods it offers comes from the daemon's interface description and `McpMethods`:

- **Each method says whether it is meant for agents**, in the last comment line above it: `# x-mcp: true`, or
  `# x-mcp: false` and the reason. `porelo-mcp` offers only methods marked `true`.
- **Never offered**, whatever a marker says, as `McpMethods` lists them all under `never`; among them:
  - a method that stops every task (`Panic`);
  - one that removes what cannot be had back (`Clear`, `VaultClear`, `Prune`, `RemoveProject`, `Remove`,
    `DeleteBackup`, `RestoreBackup`, `CredentialRemove`, `CredentialReplace`, `RevokeKeyslot`);
  - one that hands out a secret (`ReadHostVaultShare`, and `ReadHeld`, whose refused message holds what was refused);
  - one that changes where a credential is sent (`WriteDestination`, `CredentialDeclare`);
  - one that reads or keeps a host's keys, or carries a vault entry to a host;
  - one that signs an agent in on the host's own network (`AgentSignInStart`, `AgentSignInWait`);
  - one that reads or writes a review or pull request as the owner account or with the person's forge identity,
    or releases approved work (`PushToCentral`);
  - one that merges with the person's signature (`SignedMergePrepare`, `SignedMergeMake`);
  - one that reads every task's command lines, results or reports, or a conversation's members.
