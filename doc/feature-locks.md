# Feature locks

A feature is a part of a machine's installation that can be taken out alone: the Matrix homeserver, a forge, KVM, the
VM pool, the message filter, gVisor. A program that needs a feature holds it, and a removal of that feature is refused while
anybody holds it, naming every holder and why. The model is systemd's inhibitor locks, which hold off a shutdown. This
technical contract is for the installation, which takes features out, and for every program that holds one.

## The parts

- **A feature exists exactly while its lock file exists.** Its name matches `[a-z][a-z0-9-]{0,31}`. The installation
  knows `matrix` (the homeserver with its gate), `forge`, `kvm`, `vm-pool`, `filter` (the message filter) and `gvisor` (the container runtime). A
  holder never makes a feature; it only holds one.
- **A holder holds a shared `flock(2)` on the lock file** for as long as it needs the feature, and writes a record
  beside it that says who holds it and why.
- **A removal takes the lock exclusively without waiting**, and keeps it until the removal is done. While it cannot
  take it, nothing is taken out.
- **The lock is the truth; the record only explains it.** The kernel lets a lock go when its holder ends or crashes,
  so nothing has to be cleaned up for a feature to be free. A record without a lock holds nothing; a lock without a
  record still holds, and is shown with what the kernel says of it.

## Where the files lie

The paths are the same on a laptop and on a host.

| What | Path | Owner and mode | Who makes it |
|---|---|---|---|
| The features' directory | `/run/porelo-features/` | `root:root` `0755` | porelo's package, in every installation: `/usr/lib/tmpfiles.d/porelo-features.conf` |
| A feature's lock file | `/run/porelo-features/<feature>.lock` | `root:root` `0644`, empty | the feature's own `tmpfiles.d` file |
| A feature's records | `/run/porelo-features/<feature>.d/` | `root:root` `1777` | the same `tmpfiles.d` file |
| One holder's record | `/run/porelo-features/<feature>.d/<user>-<pid>-<start>.json` | the holder's, `0644` | the holder |

porelo's package ships the directory's line:

    d /run/porelo-features 0755 root root -

Each feature's `tmpfiles.d` file holds its two lines. The installation writes
`/etc/tmpfiles.d/porelo-feature-<feature>.conf` for what it sets up (`matrix`, `forge`, `kvm`, `vm-pool`, `gvisor`); the
filter's package ships `/usr/lib/tmpfiles.d/porelo-feature-filter.conf`:

    f /run/porelo-features/<feature>.lock 0644 root root -
    d /run/porelo-features/<feature>.d 1777 root root -

- **Under `/run`**, so neither a lock nor a record outlives a boot; the `tmpfiles.d` files make the lock files again
  at boot for every feature still installed. `/run` is a local file system; a network file system is never used.
- **Not under `/run/porelo/`**, a path porelo mounts inside a task, so no mount can expose the host's files.
- **Every account may hold**: the lock file is readable by all, and a shared lock needs only a read-only open. Every
  account may write a record in the sticky directory, which keeps one account from deleting another's.
- **Only root takes a feature out**, through the installation.

## How a holder holds

1. Open `/run/porelo-features/<feature>.lock` read-only with `O_CLOEXEC`. If it does not exist, the feature is not
   installed: say so, and do not start what needs it.
2. Take `flock(fd, LOCK_SH | LOCK_NB)`. On `EWOULDBLOCK` the feature is being taken out: refuse what needs it, saying
   so, and never wait.
3. Compare the descriptor's device and inode (`fstat`) with the path's (`stat`). If the path is gone or names another
   file, a removal ended between the open and the lock: close the descriptor and treat the feature as not installed.
4. Write the record (below). Only then start the work that needs the feature.

To let go, remove the record, then close the descriptor.

- **The lock is `flock(2)` and nothing else.** On Linux, `flock` locks and `fcntl` locks do not see each other: a
  holder through `fcntl`, Java's `FileChannel.lock` included, holds nothing against a removal.
- **`O_CLOEXEC` is required.** A child that inherited the descriptor would keep the lock after its holder ended,
  under the holder's pid, with no record.
- **One descriptor and one record per process.** A long-running program (porelo's daemon, a
  transport's holder) holds a feature once, while it has any reason to (a task holding a lent forge token, a
  conversation polled, an unarchived chat). Its `why` names every reason it holds for, in general words ("2 running
  plan chats, 3 ended chats not archived"), and is rewritten by rename under the same name when the reasons change,
  the lock staying held. A reason ending lets go only when it was the last. A program that merely runs holds nothing.
- **A hold for one request writes no record.** A program that takes the shared lock only for the length of one
  command or one request, to refuse it while the feature is being taken out, may skip step 4: it is shown as holding
  with no reason for that moment.
- **A short program holds for its own lifetime only.** When its need outlives it, it hands the need to a long-running
  holder before it ends, never to a child holding an inherited descriptor.
- **A task's container never holds**: its account's daemon holds for it.

## What porelo holds

porelo's daemon holds features for three kinds of need, with one record per feature under the holder `porelod`
whose `why` counts each kind it holds the feature for. It holds `filter` for each running task whose messages it
screens ("screens the messages of 2 tasks"), `forge` for each running task that holds a token of the host's forge
("lends forge tokens to 1 task"), and the feature a conversation's transport names under `feature` in its
`settings` answer, such as `matrix`, for each conversation it polls ("polls 3 conversations"). It finds them when
it starts and at each timed message pass, whichever process started the task, and lets a feature go at the first
pass after its last reason ended, or when it stops; while the vault is shut it keeps `forge` for the tasks it held
it for that still run. A task's start, from the command line or through the daemon, and the start of a stopped
task again hold `filter`, and on a host `forge`, for the start's check alone, with no record: a start while either
is being taken out is refused with 75 (`filter_being_taken_out`, `forge_being_taken_out`) before anything is made,
files given to the task included, and a feature that is not installed changes nothing the start does. A command
that lends a token of the host's forge holds `forge` the same way while it has the token, and is refused while
the forge is being taken out; a `porelo gate` command that ends on that refusal exits with 75. `porelo-host project
check-central` holds it for each of its clones from the host's forge alone and refuses with 69, and `porelo-host
project migrate` without a token for its push into that forge. A start into a
conversation whose `settings` name a feature holds that feature from the conversation's `setup` through the task's
`enroll`, and is refused with 75 while it is being taken out and with 69 while it is not installed.

## The record

One JSON object, UTF-8, at most 4 KiB, written to a temporary name in the same directory, beginning with `.`, and
renamed into place. Its file name is `<user>-<pid>-<start>.json`; a reader skips every name beginning with `.`.

```json
{
  "version": 1,
  "feature": "matrix",
  "holder": "porelod",
  "user": "alice",
  "pid": 4242,
  "start": 123456789,
  "since": "2026-12-13T08:00:00Z",
  "why": "polls two conversations"
}
```

| Field | Holds |
|---|---|
| `version` | `1`. A new field is added without raising it; a changed meaning raises it, and a reader refuses a version it does not know. |
| `feature` | the feature's name, equal to the directory's |
| `holder` | the program's name, `[a-z][a-z0-9-]{0,63}` |
| `user` | the account's login |
| `pid` | the holding process |
| `start` | that process's start time in clock ticks, field 22 of `/proc/<pid>/stat`; with `pid` it names the process even after the pid is reused |
| `since` | UTC, `yyyy-MM-ddTHH:mm:ssZ`, when the lock was taken |
| `why` | at most 200 characters of plain text for a person, with no line break or other control character |

**Every account on the machine reads every record**, so `why` says what needs the feature in general words ("screens
the messages of one task", "polls two conversations") and never holds a secret, a token, a path into a home, message
content, or a project's or conversation's name. A holder's own window and console name the project to its own person.

**A record is live only while** a process with its `pid` and `start` exists and that process holds a `flock` on the
feature's lock file, matched by device and inode in `/proc/locks`. Any other record is stale: a reader never trusts a
record alone, and a removal deletes stale records.

**One reading of `/proc/locks` can leave out a lock that is held**, on a busy machine, so a reader reads it up to three
times before it calls a feature free; a reading that names a holder counts at once.

The JSON Schema of a record:

```json
{
  "$schema": "https://json-schema.org/draft/2020-12/schema",
  "type": "object",
  "required": ["version", "feature", "holder", "user", "pid", "start", "since", "why"],
  "properties": {
    "version": {"const": 1},
    "feature": {"type": "string", "pattern": "^[a-z][a-z0-9-]{0,31}$"},
    "holder": {"type": "string", "pattern": "^[a-z][a-z0-9-]{0,63}$"},
    "user": {"type": "string", "minLength": 1},
    "pid": {"type": "integer", "minimum": 1},
    "start": {"type": "integer", "minimum": 0},
    "since": {"type": "string", "pattern": "^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z$"},
    "why": {"type": "string", "maxLength": 200, "pattern": "^[^\\u0000-\\u001f\\u007f]*$"}
  }
}
```

## How a removal tells held from cannot check

The removal runs as root and, before it takes anything out, opens the lock file read-only and takes
`flock(fd, LOCK_EX | LOCK_NB)`, which it keeps to the end. A removal that runs in one process takes it itself; in a
shell that is `exec 9</run/porelo-features/<feature>.lock` and `flock -x -n 9`, never `flock` on the path, which would
make the file where it is missing. A removal whose steps run in several processes (a package's `prerm` and `postrm`,
a playbook's tasks) takes it with `porelo feature take`, which holds it until the removal's own process ends.

| What happens | Meaning | Exit | The removal |
|---|---|---|---|
| The lock is taken | Nobody holds the feature | – | goes on, still holding it; takes out the feature, then its `tmpfiles.d` file, then the lock file and the records |
| `EWOULDBLOCK` | Held | 75 | lists every holder; removes nothing |
| The lock file is missing while the installation says the feature is installed | Cannot check | 69 | says so; removes nothing |
| Any other error: `EACCES`, `EIO`, `ENOLCK`, `/proc/locks` unreadable when holders are to be named | Cannot check | 69 | says so; removes nothing |

There is no `--force`. A holder that will not let go is stopped by its own account or by root, and the removal is run
again. The installation makes one change at a time per machine, under its own lock, so a feature is never installed
while it is being taken out.

## How holders are shown

Every holder is shown, from both sources:

- each live record: its holder, user, since and why;
- each process that holds the lock with no live record, read from `/proc/locks`: its pid, its user and its program
  name from `/proc/<pid>/comm`, as "holds `<feature>`, gave no reason". A lock whose pid names no running process was
  inherited by a child that outlived its holder; it is shown by its pid alone.

A record is looked up by the name its lock's holder would give it, never by listing the directory, which every account
writes to; it counts only as a regular file of the holder's own account, at most 4 KiB, opened without following a
link or waiting on a FIFO. Anything else counts as no record, and the lock alone is shown.

### `porelo feature holders [<feature>] [--json]`

Prints every installed feature, or the one named, with its holders. It reads as any account.

| Exit | Meaning |
|---|---|
| 0 | the holders were read, none included |
| 64 | a feature name that does not match the pattern, or another wrong option |
| 69 | cannot check: `/run/porelo-features` or `/proc/locks` unreadable, or a lock file that cannot be opened |

With `--json` it writes one object; a feature named and not installed is listed with `"installed": false`:

```json
{
  "version": 1,
  "features": [
    {
      "feature": "matrix",
      "installed": true,
      "holders": [
        {"holder": "porelod", "user": "alice", "pid": 4242, "start": 123456789,
         "since": "2026-12-13T08:00:00Z", "why": "polls two conversations"},
        {"holder": null, "user": "bob", "pid": 5151, "start": 123460000,
         "since": null, "why": null, "comm": "python3"}
      ]
    }
  ]
}
```

A holder with no live record has `holder`, `since` and `why` set to `null` and carries `comm`; one whose process
has ended has `user`, `start` and `comm` set to `null` as well. The `version` follows the record's rule.

A removal reads the holders with this command rather than a reader of its own: after `flock -x -n` failed, it prints
them and exits 75 itself. Whether a feature is held is decided by the lock the removal takes, never by this list,
which may change between two reads.

### `porelo feature hold <feature> --why '<text>' -- <command> [<argument>...]`

Holds the feature for as long as the command runs, as `systemd-inhibit` does: the way for a program with no code of
its own. It takes the lock and writes the record as a holder does (its `holder` is `porelo`), runs the command with
the descriptor closed in it, and lets go when the command ends.

| Exit | Meaning |
|---|---|
| the command's | the command ran |
| 64 | a wrong feature name, a `why` the record refuses, or no command |
| 69 | the feature is not installed, or its lock file cannot be opened |
| 75 | the feature is being taken out; the command did not run |

### `porelo feature take <feature> --until-pid <pid> [--at-most <seconds>]`

Takes the feature for a removal: as root, it opens the lock file, takes `flock(fd, LOCK_EX | LOCK_NB)` and hands the
descriptor to a detached process of its own (`porelo feature keep`, in a session of its own) that keeps the lock. Only
then does the command exit 0. The removal deletes the lock file and the records while the lock is held. The kept lock
ends at the first of:

- the process `<pid>` ends, matched by its pid and start time, so a reused pid ends it too;
- the feature's lock file is gone or another file took its place: the removal finished;
- `--at-most` seconds have passed, 1 to 86400, 900 when not given: a package manager that stays running (PackageKit,
  `dnf5daemon`) is `<pid>` for every removal it runs, and a removal that failed after the take blocks holders no longer
  than that;
- root runs `porelo feature give-back <feature>`.

For a package, `<pid>` is the package manager's (the parent of `prerm` or `%preun`); for the installation's root
entry, its own run.

| Exit | Meaning |
|---|---|
| 0 | the lock is taken and kept until one of the ends above |
| 64 | a wrong feature name, no `--until-pid`, a `<pid>` that names no running process, or an `--at-most` outside 1 to 86400 |
| 69 | cannot check: an effective uid other than root, the lock file missing or not a regular file, `/usr/bin/setsid` missing, or another error; nothing is kept |
| 75 | held: every holder is printed as `porelo feature holders` prints them; nothing is kept |

### `porelo feature give-back <feature>`

Ends a lock `porelo feature take` keeps for the feature, at once: for a removal that failed after the take, as a deb's
`postinst abort-remove`. As root, it puts the file `<feature>.give-back` beside the lock file, where only root can
write, and waits up to five seconds for the kept lock to end; the keeper removes the file as it lets go, and
`give-back` removes it in any case.

| Exit | Meaning |
|---|---|
| 0 | no lock is kept any longer, whether one was or not |
| 64 | a wrong feature name |
| 69 | an effective uid other than root, the lock cannot be checked, or the feature is still held exclusively after five seconds, by a removal that is no kept lock |

### A removal where porelo is gone

A package manager such as rpm goes on with a transaction after a scriptlet failed, so a removal may run after porelo
itself was removed. With no `/usr/bin/porelo` to run, it checks with util-linux alone: a lock file that is missing or
not a regular file is 69; otherwise `flock -x -n /run/porelo-features/<feature>.lock true` exiting 0 means free and the
removal goes on, 1 means held and it exits 75, saying that the holders cannot be named, and anything else is 69. The
lock is not kept past that check: with porelo gone, nothing of porelo's starts a new hold.

### The daemon

The window reads the same object as `porelo feature holders --json` through porelo's daemon, never by reading the
files itself.

## The gVisor runtime

`sudo /usr/share/porelo/setup/porelo-gvisor.sh install` installs the runtime and writes its lock
configuration, including the shared features directory line when Porelo is not installed yet.
The script creates the lock immediately with `systemd-tmpfiles --create`.
`remove` takes `gvisor` exclusively and also checks for processes running from the installation.
Either kind of use refuses removal with exit 75; a failed check exits 69. A refusal after taking
its lock gives it back. Stopped tasks keep their files and can start after installation again.
The feature has no record under `features/`; its files determine its state and `before` is false.

A partial installation whose runtime folder remains but whose lock is missing cannot be removed: absence of the lock proves nothing
about use. Removal exits 69 and tells the administrator to run `install` first, then `remove`.

The runtime folder is renamed within its filesystem to commit removal. Lock metadata is deleted
only after that rename; it is never moved across filesystems. An interrupted removal can be finished
by running `remove` again. Once committed, even a failed cleanup reports `changed: true` and names
what remains to be deleted.
