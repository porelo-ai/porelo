# A host a playbook brings up

This is the technical contract for playbooks that put a project on a server.
Playbooks read machine-readable answers, never text intended for a person. A contract name change
requires a change to the version the reader checks.

## Setup plays and task ownership

| Play | Runs as | Inputs and result |
|---|---|---|
| Prepare the machine | The host package's first play | The package writes its own inventory; it needs no Porelo state. Add the package repository using the key's pinned fingerprint, then run the setup script from the `porelo` package. The script creates the account. See [Running Porelo](running.md#preparing-a-machine). |
| Configure the account | The account on the host, after `porelo setup` | Reads the answers described below. |

- The first play installs every agent returned by the setup script's `--list --json` with
  `"kind": "agent"`, passing each as `--with`.
- Agent packages declare `Provides: porelo-agent`; no playbook keeps an agent list.
- People start tasks on the host or from the interface. A play starts none.
- `down` stops every task before clearing the vault.

## The machine file

| Machine-file fields | Reader |
|---|---|
| Provider, offer and zone | The first play; Porelo does not read them. |
| `project`, `keys` and `access` | The second play. |

The person owns the machine file and keeps it on their mounted drive:

```yaml
project:
    name: porelo
    url: "git@forge.example:acme/project.git"
    signed_by: "SHA256:WQGwmhyDCFLwcZ6bK2mzCOXfex1G7vUPdPOVkjtrsfY"
keys:
    - { name: forge-deploy, path: keys/forge-deploy }
access:
    bundle: bundles/access.bundle
```

- **`project`**: the project to bring up, where its repository is, and the key or fingerprint its project file must
  be signed with. There is no unverified form: a play never follows what it did not check.
- **`keys`**: the keys to put into the vault, each by the vault entry's name and its path on the drive, relative to
  the machine file. A path outside the machine file's directory is refused.

  Porelo never reads a key here.
- **`access`**, for a project whose project file names an access repository: the bundle of that repository, beside
  the project's on the drive, under the same rule as a key's path.

  Its URL is never fetched, so a project naming an
  access repository needs it, and one naming none refuses it.
- **Neither tasks nor agents.** A machine file naming `tasks` or `agents` is refused: the machine installs every
  agent, and which tasks run is decided by the person when they start them.

## A person's login on a host

- A card's login starts with a lowercase letter, followed by up to 31 lowercase letters, digits or dashes.
- `root`, `porelo` and any `porelo-...` are refused.
- Forge logins are normalized to lowercase. A login longer than 32 characters cannot have a card.

The host uses this login as the Linux account name.

## A credential carried to a host

A host's vault starts empty. A person who keeps a provider's key in their own machine's vault copies it to their
vault on a host from the window, without typing it again, in three calls on the two daemons:

1. The host's daemon makes a key for this one copy, `CredentialReceiver`. Its private half stays in that daemon's
   memory until an entry opens with it or five minutes have passed; a few live at once. A shut vault makes none.
2. This machine's daemon seals the entry to that key, `SealCredential`, and answers ciphertext bound to the entry's
   name and kind.
3. The host's daemon opens it with the key, which then ends, and stores the entry under the same name,
   `ReceiveCredential`. An entry of that name already there is kept unless the person asks to replace it.

The window carries the sealed entry from one daemon to the other at once and keeps nothing. A sealed entry opens
nowhere else, under no other name or kind, and not twice. How it is sealed is in [Security](security.md#a-credential-carried-to-a-host).

A subscription sign-in is not carried: a copy of it cannot be renewed on the host and would end there within hours.
`SealCredential` answers `SIGN_IN_INSTEAD` for one the vault keeps and seals nothing; the person signs in on the host.

### An agent's API key

An API key an agent holds on this machine is carried the same way. The window lists what can be carried,
`ImportableCredentials`: each installed agent and provider whose API key the agent's own file holds, with its kind,
never a value. It then asks `SealCredential` for an agent and
provider instead of a vault entry's name.

This machine's daemon reads the key as `ImportCredential` does and
seals it under the name and kind that import would store it under, so the host keeps it where its tasks look; this
machine's vault is neither opened nor written. An agent's own subscription sign-in answers `SIGN_IN_INSTEAD` too.

A failure
to read it is said without the agent's own words.

## A host's identity in the person's vault

A rented host is given back its identity at each later rental, so it is the same host to the central forge and to
every machine that pinned its host keys: the organization's read key, each repository's read key and its SSH host
keys. The person's vault keeps them encrypted, one entry per host under the reserved name `host-identity/<host>`,
written through the daemon alone:

- `HostIdentityKeep` keeps the identity after the host's first setup and again before each `down`, as the host has
  carried more repositories. An identity already kept is replaced only by one with the same organization key, the
  same host keys and every kept repository unchanged; anything else is `HostIdentityExists` until the person asks
  to replace it.
- `HostIdentityRead` answers the whole identity, private halves included, for the moment it is piped into the host's
  setup.

  A host's own daemon neither keeps nor answers it, as its vault is not the person's. `HostIdentityPublic` answers it without any private half, and
  `HostIdentities` names the hosts.

### Identity validation

Keeping an identity checks the whole value:

- No unknown field or control character.
- Each repository has its migration title, a key id above 0 and an address at the organization's forge.
- One to three host keys, all of distinct types.
- Each private key is one unencrypted OpenSSH key matching the supplied public half.

An Ed25519 key's
public half is derived from its seed and every section of the file must name the same; the others' are derived by
`ssh-keygen` from a copy in a directory of the daemon's own under its runtime directory, removed at once and, after a
crash, when the daemon starts. A read checks the kept value's fields again and derives nothing.

A refusal names the
field, never a key, and a field the shape does not know by where it is, never by its name. Only the person's own socket reaches these methods, never a task's. `porelo vault put` and `porelo vault remove`, and the daemon's methods for an entry or a carried credential, refuse
the name, `Credentials` never lists it, and `porelo vault clear` names each of its keys as left at the central forge.

## How many people a host is for

`/etc/porelo-host/forge.conf` names it in exactly one line `people=<n>`, a whole number above 0, which `up` writes.
Before the follow makes an account, it compares that number with the people who have one.

- **Who counts:** everybody with a person record and an account, whether active, locked or pending. A locked person
  counts until they are purged, since their account comes back by itself when the lock ends. Root and the forge's, the
  runner's and the homeserver's accounts do not count.
- **On a full host** the follow makes nothing for a further person, no account, group, key or directory, goes on with
  everybody else and ends 0. Everybody with an account keeps it, also where there are more than the number, and a lock
  that ends, a new key or a new membership is never refused for it.
- **Who comes first:** the host admins, then the others, each by login. Nobody loses an account for a host admin.
- **Without one valid line** nobody new gets an account, and the reason names the line.
- **Without `forge.conf`**, which goes with a removed forge until the next `up`, the follow ends 69 naming the file and
  changes nobody: no account is made, whoever has one still logs in, and whoever waits still reads the line below.
- **Afterwards:** the next follow with a free place makes the account, after the number was raised in the host's
  inventory and `up` has run, or after a purge.

`porelo-host org status` gives a person who waits the state `no-place`, and `why` says how many people the host is for,
how many it holds and what to raise. The follow prints the same reason once a pass into its journal.

### What the person reads when they log in

Somebody without an account would read only `Permission denied`. While anybody waits, the follow therefore keeps
`/etc/ssh/sshd_config.d/20-porelo-host-waiting.conf`, a `Match User` block with exactly the waiting logins. It has sshd
show them `/etc/porelo-host/waiting-banner`: "This Porelo host is full and has no account for you yet. Ask a host admin
to raise the number of people it is for." The line names nobody and no number.

**Anybody who reaches the SSH port can learn by this line which login waits for a place**, since sshd shows it before
anybody has proved who they are.

- The file is written only when the list changes, and goes with the last person who waits.
- `sshd -t` reads the whole configuration before `ssh.service` is reloaded, after a removal too. When sshd refuses it,
  the file sshd runs with is put back and nothing is reloaded; a file nobody knows sshd has loaded is removed instead.
- `/etc/porelo-host/organization/waiting.loaded` records what sshd has loaded, only after a reload that worked. Until
  it matches, every follow checks and reloads again. An `ssh.service` that does not run needs no reload, since it reads
  the file when it starts.
- A refused configuration or a failed reload keeps nobody from an account: the follow finishes, says why and ends 69.

## The groups a person is in

A person the follow admits is in `porelo-people` and, where the host has it, in `kvm`. They are never in `libvirt`:
whoever is in it has the system's libvirt, which works as root, read and change files of any other account.

- Each follow takes `libvirt` from everybody with a person record, a locked person too, also where an administrator of the
  host added them by hand. An account without such a record keeps it.
- A session keeps the groups it started with. The follow restarts the service manager of a person whose manager still
  holds `libvirt`, and while a task of theirs runs it waits for the first follow after it. An open SSH session keeps the
  group until it ends.
- The VM pool runs as root and needs nobody in the group.

## Root's person maintenance

| Command | Purpose |
|---|---|
| `/usr/sbin/porelo-host person purge <login>` | Purge the explicitly named, eligible person. |
| `person purge <login> --server-taken-off` | Purge a person without the seven days, as this server is [taken off whole](#people-of-a-server-that-is-taken-off). |
| `person restore-runtime` | Repair admitted people's runtimes for `up`. |

Both require the real root uid and hold the follow's exclusive `forge.conf` lock. They use root's checked
people records, fixed program paths and the account database. Neither adds a sudo rule.
Commands acting for their caller still use only `SUDO_USER`, checking `SUDO_UID` against the account database.

### Loss of admission and purge eligibility

- Losing admission removes SSH, group, session and forge access and stops the person's tasks.
  Transport accounts remain available for readmission.
- The lock first holds the person's unattended starts (the hold's reason `lock`, written and read back as the person),
  before anything is stopped, and sets it again after `porelo task stop --all`, before the manager's last stop, which
  it waits out as `starts hold` does; a person not settled in time keeps the lock pending. A hold that cannot be
  written is tried again after the sessions end; when it still cannot be, the manager is not started for `task stop
  --all`, the rest is removed, the account is expired and the lock stays pending. A starts lock that cannot be had
  counts as a hold that cannot be written: the lock goes on without it in the same way. Every follow and sweep sets
  `lock` again for each finished lock that lacks it.
- Readmission takes `lock` in the same write that keeps `down` while the host is down, before the record says admitted;
  when that fails the person stays locked and the next follow tries again.
- Absence from every applied project listing and the host admins starts the seven-day purge clock.
  A listed locked member has no deadline.
- The follow purges on its first successful pass at or after the deadline. Explicit `person purge`
  requires the same locked, absent and due state.
- A pending lock must finish first. An incomplete organization membership inventory refuses purge.
- Root, system and unrecorded accounts cannot be purged.

### People of a server that is taken off

`person purge <login> --server-taken-off` leaves out the seven days, and only them. It is one step of taking
porelo-host off, before the forge and the homeserver go; the follow never uses it. In place of the wait it asks for
what is true only of a server nobody works on any more, and with anything missing it changes nothing:

- nobody is a member of any project, neither in the applied organization nor in a person's record, a locked or pending
  one included;
- every commit on this host's forge, under any ref and not on `main` alone, is at its project's central forge;
- the person's own account answers `porelo setup --uninstall --json` and names nothing that blocks. A locked account is
  asked as it is: it is not opened and its manager is not started. Where it gives no answer so, the purge is refused.

It asks the account once more after the person is locked and their tasks are stopped, before the vault is cleared. Where
something blocks then, or no answer comes, the purge is refused, nothing of the account is removed, and the person stays
locked.

Being a host administrator alone holds nobody back: such a person need not be locked, and is purged like the others.
A purge that broke off is run again with the same command, also once the account is gone.

### Purge sequence and failure

1. Expel transport identities and delete forge identities and tokens.
2. Write and read back the person's hold before their manager starts, then stop tasks and clear the vault as the
   person; a hold that cannot be written refuses the purge. A vault clear that keeps anything refuses it.
3. Stop the user manager and end what else runs as the person.
4. Remove the home, on its own file system alone. A home that is not a folder of the person's own, that has something
   mounted in it or that cannot be removed refuses the purge, which names the folder. So does a home that is
   [not the person's alone](#a-home-that-is-not-the-persons-alone).
5. Delete the OS account, only once the home is gone. A purge run again after it broke off here first gives the person
   an empty home, which their own `porelo` needs to answer.
6. Release subordinate IDs and reserve the login in root's private purged list.

A failed step returns nonzero and keeps retry state. Cleanup that temporarily lifts account expiry attempts
to expire it again and stop the manager even on failure. Remaining cleanup can finish after the account is absent.

A lock, a purge and `starts hold` wait for the stop of a person's user manager as long as that manager's own stop
timeout (`TimeoutStopUSec`) and 60 seconds more, both times the host's `machines` factor and never beyond the pass's own
deadline; a manager with no readable timeout, or an endless one, gets the 60 seconds.

### A home that is not the person's alone

A purge deletes the whole home, so it refuses with exit 65 and names the reason where others may have files in it:

- the home is reached through a link, at its own place or above it;
- another account has the person's uid;
- the home is also another account's, lies in another account's home or has one in it. A home of `/`, and an account
  without one, do not count.

It looks before it changes anything, and once more right before it removes the home. The other accounts are those
`getent passwd` lists without a name. A directory service that does not list its accounts so, as SSSD does unless
`enumerate` is set, keeps them out of this look: on such a host, check by hand that no account of the directory
shares the home or the uid.

### Runtime repair

`up` runs `person restore-runtime` as root:

- Select only unlocked records with memberships and no pending lock.
- Repair the person-owned 0700 return-socket directory, a missing daemon link and the root-owned 0644
  tmpfiles rule. Keep any existing entry at the daemon link, including a dangling link.
- Refuse unsafe directories or boot rules.
- Restart each selected person's `user@<uid>.service`, while the host is down only after their hold's `down` is
  written and read back. Leave locked, pending and membership-free records alone.

The JSON answer `{"changed":N}` counts people whose runtime files changed, excluding manager restarts.
Repeated repair can answer zero while restarting admitted managers again.

## Holding starts while the host is down

| Command | Purpose |
|---|---|
| `/usr/sbin/porelo-host starts hold` | Before a `down` that keeps the persons: hold every person's starts and stop their tasks. |
| `/usr/sbin/porelo-host starts release` | After the `up`: let them go on, leaving a locked person's own hold. |

Both run as root with no options and no `SUDO_*` variable, and add no sudo rule. They read only root's people records,
never `forge.conf` or the organization, and take the host's one starts lock, `/etc/porelo-host/starts.lock`, which
every change of a person's hold within `porelo-host` takes.

- `starts hold` waits for the follow flock, `/run/porelo-host/follow.lock`, with a budget of one whole follow pass
  plus a margin, following the host's `machines` factor. It then takes the starts lock, records down host-wide in
  `/etc/porelo-host/starts-down`, and sets and reads back `down` for every recorded person whose lock is not finished:
  admitted ones, ones with a pending lock and ones without membership yet. A newly admitted person is held too.
- It releases the starts lock before stopping each successfully held person's tasks, keeping the follow flock until
  the stops end. For each person it enables linger, starts their user manager, runs `porelo task stop --all` as them,
  sets and reads back the hold again if down still stands, disables linger and stops the manager. It then waits until
  the manager is inactive and `/run/user/<uid>`, where it was absent before the manager's start, is gone again, within
  a time following the host's `machines` factor; `starts hold` returns only then. A person whose hold failed has no
  manager started. Each failed stop or re-hold, and each person not settled in time, is named on stderr and the
  command ends 1.
- A follow (`org follow` and `org refresh`) looks at that record before it takes the follow flock and again right
  after. While down stands it fetches and writes nothing and exits 75. Its completion receipt carries the reason
  beside the status, and `org follow-now` prints it: "the host is being taken down; the next up lets follows run
  again". `org renew-pin` and `identity export` and `import` take no signed state and are not refused. An up
  therefore runs `starts release` before its own follow and before the follow timer runs again.
- Every path takes the locks in one order: the configuration lock, the follow flock, the starts lock. `starts hold`
  takes no configuration lock, and no path takes the follow flock while it holds the starts lock.
- `starts release` first clears that record, then takes `down` from every recorded person, locked ones included. A
  locked person's reason `lock`, an emergency hold and a restart's hold stay. Release waits for hold writes, never
  for every person's task stop. A follow after release runs again; tasks already stopped stay stopped.
- Each person's hold is written as that person (`porelo host hold-starts` or `release-starts`, through `runuser`), in
  the account's own state, and read back. A person with no account, or a host without `porelo`, has nothing to hold.
- Down refuses every task start and stopped task brought back, attended ones and the person's own included. The
  refusal is `StartsHeld`, names the host's hold and says starts go on after the host's up. `lock` alone keeps
  attended starts available.
- The person cannot lift this hold: no command a person is offered lifts it. The account's own processes could still
  rewrite their own state, so it stops honest starts and is no guard against the account itself (see
  [decisions](decisions.md#a-host-holds-a-persons-starts-before-it-stops-anything-and-not-against-the-person)).
- When the follow flock cannot be had within its budget, hold names it, changes nobody's hold and ends 1.
  When the starts lock cannot be had within a few seconds, the command names it on standard error, changes nobody's
  hold and ends 1.
- Standard output names each person whose hold changed, `held: <login>` or `released: <login>`, and nothing when it
  changed nobody's, so a second run is silent. Standard error names each person it failed for, one line each, and the
  command ends 1; the others are held or released all the same.

## A start that no longer fits a person's memory

A host may give each person's slice a fixed memory bound (`memory.max` of `user-<uid>.slice`). Under one, Porelo weighs
the person's memory before it starts a task, brings a stopped one back or resumes one. A machine without the bound, as
a person's own computer, weighs nothing.

- What is in use is the slice's memory without the file cache and the kernel memory it gives back by itself. Shared
  memory counts as in use.
- A task needs 512 MiB free, what one with its agent at rest takes, or its own `limits.memory` where that is less. Its
  `limits.memory` itself is not held against the bound: tasks may together be allowed more than the person has.
- Below that the start is refused with 75 (`memory_short`, `MEMORY_SHORT` from `CanStart`), naming the bound, what is in
  use and what is free, before anything is made. Stop a task, then start it again. A bound that is there but cannot be
  read refuses the same way and names the file.
- What can never succeed is said first: options that do not go together, a project that is not there, a refused name or
  value. Everything else, a shut vault among it, is asked only of a start that fits. A dry run is not weighed, nor is a
  new run in a task that is up.
- A task a restart of the host ended waits while memory is short and comes back by itself once enough is free.

The start is weighed once and alone, so tasks that grow later, or start at the same moment, can still reach the bound
together. Then the kernel ends a process of a task
before the daemon (see [Unit choices](running-details.md#unit-choices)).

## A host's identity carried to the next rental

A host's identity is its organization read key, the read key of each repository it carries and its SSH host keys.
It is taken off a host before `down` and put back on the next rental, so the keys registered at the central forge
and the host key a person's machine pinned stay the same.

- **`porelo-host identity export`**, as root, prints it on standard output as one JSON object, and nothing else:
  `host`, `organization` (`public`, `private`), `repositories` (`project`, `repository`, `address`, `key_id`,
  `title`, `public`, `private`) and `ssh_host_keys` (`type`, `public`, `private`). A repository is in it once its
  read key is registered (its key id is above 0); its title is `porelo host <host> project <project>`.

  A key the
  migration reused, registered under another title, is left out and named on standard error as `<project>/<repository>
  not carried: its key is registered under another title`: `porelo host give-up` could never remove it by this
  host's title. The SSH host keys are the ed25519, ecdsa and rsa keys of `/etc/ssh` that exist.

  A migration with a token asks the central forge for the key id a repository carries, registers the carried key
  again only when central holds no such key (and no listed key with that id), and refuses with exit 69 on any other
  answer.

  Export writes
  nothing, not even the follow's lock file.
- **`porelo-host identity import`**, as root, reads that object on standard input, at most 256 KiB. It writes the
  SSH host keys first, `/etc/ssh/ssh_host_<type>_key` at 0600 and its `.pub` at 0644, then
  `/etc/porelo-host/organization/read/` as export reads it: the organization key, each repository's key pair and
  its entry in the project's `repositories.json`, files 0600 in directories 0700. An entry it adds
  carries `taken_off: true`: its repository was not brought to this host yet, and one of that name made here
  otherwise is not taken for central's. Landing the repository takes the mark off.

  With at least one repository in the identity it also writes the marker `organization.added` there, after every
  manifest, so the host follows its organization without a token. An identity without repositories leaves no marker,
  and the host waits for a token. A repeated import writes a missing marker and keeps one that is there.

  `org refresh` with a token on such a host fetches the organization with the host's key first:
  - Where the fetch cannot reach the organization, as when the central forge does not hold the key, it adds the key
    with the token and follows.
  - Where the fetch works, the key is left alone. The token serves what waits for one, and is taken before a follow
    has recorded anything; where nothing waits it is refused.
  - Any other failure of the fetch is shown, and no key is added.

  A follow without a token that cannot reach the organization names `org refresh` in its refusal.

  Each file is written whole
  through a staged file beside it and an atomic move.
  - **A fresh host**, with nothing at all under `/etc/porelo-host/organization/read/`, has never carried an
    identity: its host keys are the first-boot pair the image made.

  Import replaces them and removes a type the identity does not carry,
    so the host's keys are then exactly the identity's.
  - **A host that already carries an identity**, or holds anything under its read keys, gets only what is missing.

  Every check, the modes of the directories it writes into included, is made before the first write. A write that
  fails after the first one puts back what the import replaced or removed and removes what it added.

Before it
  replaces a file, it keeps the old one as a second link beside it, `.porelo-host.kept.<name>`; when putting one back
  fails too, that link stays, since it may hold the only copy of an old host key. Each public
  half is derived by `ssh-keygen` from a private file in `/run/porelo-host/identity-scratch`, root's alone and
  cleared at reboot, which the import removes when it ends, an earlier run's included.

  It refuses, with nothing changed:
  - a field it does not know, or one missing;
  - another host's identity, or a title that is not this host's;
  - a key that is not one unencrypted OpenSSH key whose public half, derived by `ssh-keygen`, is its `public`;
  - on a host that already carries an identity, a key, manifest entry or marker that differs, or a host key of a
    type the identity does not carry.
  - while a `.porelo-host.kept.<name>` an earlier import could not put back lies beside a file it would replace,
    naming it, so a person moves it back or removes it first.

  It answers one line: `imported` when it wrote or removed a file, `unchanged` when the identity was already there.
  It does not restart sshd; the play does.

Both refuse any `SUDO_*` variable and hold the `forge.conf` lock and the follow lock, as the follow does; export,
on a host with no follow lock file yet, takes the `forge.conf` lock alone, since a follow takes that one first. No key
text reaches standard error, the journal or a refusal.

## Who reads the host's status

`porelo-host org status` (with `--json` for the JSON form) answers two callers differently:

| Caller | Reads | Holds |
|---|---|---|
| root, logged in or from root's units, never through sudo | the organization as root applied it, read at once | everything, the admin pin's fingerprint (`pinned`) and the last refusal included |
| a person marked `host_admin` for this host, logged in as themselves | `/run/porelo-host/status.json`, as the last follow wrote it | the host, the organization's state, the commit it follows, the persons with their state, host admin mark and project roles, and why one waits for a place, the projects with their state, reason, time and repositories, and when that follow ran |
| anyone else | nothing | |

Each follow writes the second view whole, by rename, mode 0640, owned by root and the group `porelo-host-admins`. It is built from root's status by naming the fields it may hold, so a field root's status gains later stays out of
it; it never holds a token, key, pin or fingerprint.

The follow keeps that group to exactly the admitted persons the
organization marks `host_admin` for this host: it makes the group as root when it is missing, and a person no longer
marked, locked or pending leaves it at the next follow. A purged person's account leaves with its groups.

A group
change reaches a login when it starts: a person newly marked logs in again before they read the view, and one no
longer marked keeps reading it until their open sessions end.

### Status access and errors

- A non-root caller may read only `org status` or `org status --json`, without sudo, and never writes.
- Another verb, option or call through sudo is refused with 77; no write is allowed.

The answer is root's line, and a line for each person who waits for a place, or root's JSON, with the view's age: `followed <time>, <n> minutes ago`, or
`age_seconds` in JSON. A follow that cannot keep the group leaves the last view in place and exits 69, so the view's
time is what tells a stale one. A host no follow has written the view on yet answers `not followed yet` (`{"followed":null}` in JSON),
exit 0.

A view that is not root's 0640 plain file is refused with 69, as is one that is not UTF-8; one that is not JSON with 65, and a person outside
the group, who cannot read the file, with 77.

## Where a host reaches a project's repositories

| Setting or operation | Host behavior |
|---|---|
| Row with `central` | Use `http://127.0.0.1:<git_port>/<project>/<last part of central>.git`, the follow's copy, regardless of `upstream`. Read `<git_port>` from `/etc/porelo-host/forge.conf`. |
| Row without `central` | Refuse a task on it. |
| Start or gate command with another `--upstream` | Refuse it. |
| Person's Git command | Borrow a token from the host for this command and forge address alone; no vault entry is needed. |
| Online task's gate push | Use the task token issued for `porelo-<login>` and kept in the task's vault entries. Attribute the push to the task account; refuse if the token is missing. |
| Explicit approval | Use the person's token. |

`porelo` and `porelod` read projects alike. No project refiling is needed, and no task bypasses the host's push judge.

## The host's published project progress

### Publication format and validation

| Field or limit | Contract |
|---|---|
| Location | `/etc/porelo-host/organization/central/<project>.json`, beside central measurements for every applied project, including those awaiting first migration. |
| Envelope | Timestamp, `state` and optional `why`. |
| `host_repositories` | Logical project-file repository names, each with progress state and optional reason. Central measurement rows still name forge copies, preventing mismatched names from attaching progress to another repository. |
| Reasons | Printable, at most 200 code points, including grouped reasons for large projects. |
| File access | Root ownership, plain file, no symlinks, size checks and named-user read ACLs. |
| Daemon read | At most 1 MiB; any unknown field or state, duplicate or malformed value refuses the whole answer. Files without progress remain readable. |

Unmigrated projects are published without asking central. The central directory stays closed until updated
answers succeed. A standalone distance refresh preserves that project's progress and all other publications;
only a full follow prunes departed projects.

### Following central

Each follow pass, every five minutes and whenever a person asks one, brings a carried repository's copy up to
central's `main` by itself where the copy's `main` is an ancestor of it.

For a repository other than the project's
own, root reads central's `main` with the host's read key for that repository into a private scratch repository on disk
(`/var/lib/porelo-host/scratch`) seeded with the copy's `main`, so only what the copy lacks travels, and fast-forwards the copy's `main` unless a file
under any forge's workflow directory (`.<forge>/workflows`) changed on the way; such a change waits for a
person's pull request from `central/main`.

The project's own repository follows central's tip the same way, through
the project file Porelo verified: a workflow or an image `snippet_file` holds it at the signed file. The copy is never
moved backwards or sideways, and the row is measured again after the move.

Every project's rows are
measured before any copy is moved, and each move has its own minute; one that does not fit in the pass or runs out
leaves its row `moved-on` until the next pass, and Git checks every object root fetches for it. A fetch larger than
[`fetch_gigabytes`](configuration-details.md#the-hosts-settings) is ended, its row stays `moved-on`, and the follow
names the repository and the size on its standard error.

| Central state | Meaning |
|---|---|
| `up-to-date` | The copy and central match. |
| `ahead` | The copy holds commits central lacks; central has nothing new. |
| `moved-on` | Central holds commits the copy lacks and the follow did not take them. |
| `diverged` | Both hold commits the other lacks. Use `porelo host pull`, merge `central/main` in a task, then make a person's gathered push. |
| `cannot-say` | The measurement is unavailable; a reason is supplied. `not-on-host`: the repository was not brought to this host yet, or its landing is unfinished; the follow neither measures nor moves what stands under its name. |

### Landing a repository

`porelo-host project migrate` takes a repository the local forge does not hold, always with its read key. With a token
of the central forge in `{"address": ..., "token": ...}` it first makes that key, or confirms the one the host
carries, and the token does nothing else. With `"token": null` the host must carry a confirmed key, and central's API
is asked nothing. No workflow run starts.

1. It checks the address against the organization's forge and the repository's entry, and the read key and the known
   host keys. Without one of them it refuses and central is not asked.
2. It fetches central's branches and tags, and no other ref, with the read key into a private scratch repository under
   `/var/lib/porelo-host/scratch`, which is root's alone and on disk. What a killed run leaves there goes with the next
   run that fetches and with the next follow. The fetch takes at most 10 minutes (`limits.services`) and up to the host's
   [`fetch_gigabytes`](configuration-details.md#the-hosts-settings). A key central refuses, a central that does not
   answer, a repository larger than that size and one with more than 500,000 branches and tags are told apart, and
   nothing is made on the local forge.
3. It writes the landing record, `.landing-<repository>` beside the project's read keys, root's alone: the name it
   fills the repository under, `landing-` and 16 random hexadecimal digits, and the names and objects of the refs it
   will push. The forge's id of the repository joins them as soon as the forge has made it.
4. It makes the repository under that name, private, in the account of the forge's own administrator, `porelo-admin`,
   which no member of a project reaches, and turns its Actions off.
5. It pushes every ref at once (`git push --atomic`) to the forge's git port on loopback, holding the forge's lock,
   with a token made for this push that is deleted after it. Git runs bound to porelo-host's life, as every git that gets
   a forge's token does: in a process namespace of its own (`unshare`, `setpriv`), which the kernel ends when porelo-host
   is killed. The token then stays at the forge, and no process holds its value. The forge may take 10 minutes
   (`limits.services`) to check what came, which the host's gate before the forge grants every push, a person's too. A
   refused push is reported with git's own words.
6. It closes `main` to every push, compares the forge's refs with the fetched ones, and arms the repository: from then
   on every push is judged, and only what the record's objects reach is listed as `migrated`. The list stands under the
   project and the repository's final name.
7. It sets the merge settings and waits until the forge has dealt with the push (`forgejo manager flush-queues`),
   which would otherwise start a workflow run for every branch and tag. Then it turns Actions on.
8. It gives the repository its final name and transfers it to the project's organization. The forge moves it with its
   refs, rule, settings and judge, so a member finds no repository before this step and an armed one after it.
9. It names the project's teams in main's rule, the entry loses its mark `taken_off`, and the record goes.

An entry made for a first landing carries `taken_off: true` until that landing ends, so a run that ends before leaves
a confirmed key and no claim that the repository is here.

A landing that fails before the project has the repository deletes what it made, outside the follow's time limit too.
Where the forge does not delete it, or the project has it already, the landing refuses with 69 naming it, and the next
run goes on. Where the forge gave no answer to the making, the record stays with its name, since the forge may still
make the repository.

To delete it, the landing first moves it into the project under the landing's own name, `landing-` and the record's
digits: the forge deletes a repository in an account only with a right over that whole account, which porelo-host's
token does not have. Under that name it never passes for a landed one. It is archived before it moves, so it takes no
push, and while it stands there the follow neither arms it nor sets its rules nor names it to a member.

The record alone says that a repository belongs to an unfinished landing, and its id which one. The next run asks the
forge for that id, never for a name:

| The repository with the record's id | The next run |
|---|---|
| stands in the administrator's account, or in the project's organization under the landing's own name | deletes it, after a new fetch, and lands it from the start |
| stands in the project's organization under any other name, whatever its refs are by now | does only step 9 |
| does not exist | lands it from the start |
| the record holds no id yet | deletes what stands under the record's name when it holds no ref, refuses with 69 when it does, and lands it from the start |

Taking the repository off or removing the project deletes what the record names too, before the record goes. Where another repository stands under the final name and the entry is marked `taken_off`, both refuse with
69 and delete nothing, and the record stays.

What stands under the repository's final name without being the record's is never deleted or changed for a landing:

| Under the final name stands | The next run |
|---|---|
| in the organization, another repository than an unfinished landing's | changes nothing and refuses with 69 |
| in the organization, a repository without a record, its entry marked `taken_off` | changes nothing and refuses with 69 |
| in the organization, any other repository without a record | sets merge settings, and main's rule where it has none |
| in the administrator's account, a repository of another project's unfinished landing | gives it its landing's name back and goes on |
| in the administrator's account, a repository no record names | keeps it, deletes its own and refuses with 69 |

### Deleting a repository without losing a push

`porelo-host project take-off` and `project remove`, and a follow that runs them, delete a repository only while no
member's push can reach it unseen:

1. They compare it with central while it is open. One with work of its own is refused here and is never closed.
2. They write the record `.closed-<repository>` beside the project's read keys, root's alone, with the local forge's
   id of the repository, and archive the repository there. From then on the forge refuses every push to its sender, over https and ssh.
3. They wait for the pushes that began before, which the forge still takes: until two looks in a row, a second apart
   (`limits.polling`), find no `git receive-pack` at work in it. A process that is there and cannot be looked into
   counts as one. After 60 seconds (`limits.services`) with one still
   running, or when the forge's processes cannot be looked at, they refuse with 69, naming the repository.
4. They wait until the forge has dealt with those pushes (`forgejo manager flush-queues`), compare again, and delete.
   The record goes with the repository.

A removal closes every repository of the project before it compares the first again. Where the host carries no read
keys for the project, `project check-central` compares, once, after the closing.

Every other end opens what was closed, outside the follow's time limit too. Where that fails, the message names what
stays closed. A run that was killed leaves the record, and the next take-off or removal in the project finishes or
opens the repository. Every follow opens it before it asks central anything, so also while central does not answer, and
goes on when that fails, naming what stays closed. A `porelo-host project migrate` opens it too, unless the landing of
the repository it names has not ended.

Only the repository with the recorded id is opened. Where another or none has its name, the record is dropped and
nothing is opened. A record that is empty or does not read opens nothing and is named in each of these messages until
root removes it. A repository an administrator archived has no record and stays archived.

### Daemon progress and live copying

`Projects` and `WatchProjects` report this progress as `hostState` and `hostWhy` on projects and
repositories. Waiting and refused progress can only withhold what the placement file authorizes. A project whose placement file does not read stays listed, with `hostFileError` naming the file and
why, and every other project is listed as usual.

In particular, `waiting-for-token` withholds carrying until the host holds every repository. The host takes a
repository with the read key it carries, in any follow and without a token, and needs the person's forge token for one
it carries no key for. When central refuses a carried key, the reason says so; the next follow tries again, and
`org refresh` with a token takes the repository too. The host keeps no token.

A follow without a token withdraws and grants the members' rights before it lands anything. Its landings then share
the time of the pass but for its last 2 minutes (`limits.machines`), each at most the time left divided by the landings
still to try. One that does not fit is named in the reason, and the next follow tries it again from the start;
`porelo-host project migrate` by a person lets its fetch take up to 10 minutes (`limits.services`).

A repository on the host's forge without a confirmed address of its own at central is left out of the members' push
configuration, and the follow names it.

A person who may no longer work on a project loses its push configuration before the follow asks the forge anything. The
project's entry in `host-projects.json` names who may hold one (`push_configured`): a person enters before the file is
written and leaves after it is removed, so a removal that failed is tried again later in the same follow and by the next
one. A project taken off the host keeps its entry until nobody is named any more. Where an entry names nobody yet, the
follow removes the file once from every person the host has recorded who is not wanted in the project.

A repository whose taking began and could neither be finished nor undone is not armed and is in no member's push
configuration until a later follow settles it. Once the card names repositories and this one is not among them, the
next follow takes it off the host, its record with it, also where the project file no longer lists it. A copy with
commits central lacks stays and is named as held. Where the card names a repository the project file does not list, no
landing that left the file is taken off, since the name may mean it.

Unavailable or malformed publications withhold carrying with `cannot-say` and an explanation naming the refused
field or value. Repository progress distinguishes a taken copy from one still waiting or not
carried, independently of its last central distance.

`taking` means the follow is copying repositories, with a token or with the read keys the host carries. It publishes
progress after each copy: `hostTakingDone`, `hostTakingTotal`, and the fixed UTC start time `hostTakingSince` in
`Projects` and `WatchProjects`. The counts are absent while the signed repositories are being
counted, and `hostTakingTotal` counts only the repositories this follow tries; all three fields are absent in other
states. `waiting-for-token` means a repository is still missing, including when a copy failed and its repository's reason explains why. Root's `porelo-host org status` answers during the run.

Current unlocked project members can read
progress and the last measured central distances during the run; membership ACLs are refreshed
before any progress becomes readable. Root alone can open the follow lock, which is root-owned `0600`. A member's daemon checks the
published follow PID, its start ticks and the machine boot identity through `/proc`. A missing,
hidden, terminated or different process, a different boot, or an unreadable identity reports
`cannot-say`.

These identity fields remain inside the member publication. An older Porelo also reports `cannot-say`
while `taking` is on disk. A non-root admin reading a saved `taking` row receives `cannot-say` because it cannot tell a live run from a stopped one, without opening the follow lock.

## Open pull requests over the daemon

The daemon's `PullRequests(project)` reads the open pull requests this account's person token can
see in the project's repositories carried by the host. Each row names the repository key, positive review number,
title, exact head commit, author, committer, `Assisted-by`, `Co-Authored-By` and `Porelo-Gate` trailers, and state. Makers come from
the local mirror or the head fetched from the host's forge into Porelo's own store, never the forge's account
fields. They are claims in the commit, not a signature or approval judgment.
Titles and makers are bounded plain text for display; clients must render them as text.

### Paging and saved readings

An answer holds at most 4 MiB. More rows than fit one do not refuse a project. When the rows do not fit, `pullRequests` and `ended` hold the first of them and `paged` says how many each list holds
in all, names the `reading` and gives `next`; `PullRequestsPage(project, reading, from)` with that `next` answers the
following rows and its own `next`, until a page has none.

Positions run through `pullRequests` and then `ended`, so
appending each page's two lists to the first reply's gives each list whole, every row once, in order. A reading is the
one forge read the first reply answered, a `PullRequests` reply or a watch's snapshot: the daemon keeps it ten
minutes, and at most its 16 newest.

A reading no longer kept, or one of another project, answers
`PullRequestsReadingGone`, and the client asks `PullRequests` again; a position the daemon did not give answers
`InvalidParameter` naming `from`. A reply that fits names no reading and keeps none.

### Placement before reading

A project carried for this person can be read before its first start places a `project.yml` on the
machine. Before the first read, both methods take an unplaced project as a question before a start does:
the host's helper lends a fetch token, the signed project file is verified and placed, and the file names each
repository's copy by its central address. A watch takes once before its first round.

A refused take answers
`HostPullRequestsRefused` with the take's reason. A project neither placed nor carried for this person is refused,
naming the known projects, including carried ones.

### Watching open and ended rows

`WatchPullRequests(project)`, asked for as a stream (`Accept: text/event-stream`), sends an initial snapshot, then changes, polling five seconds
after each completed round. `pullRequests` is the complete current open list; `ended` contains confirmed `merged`
or `closed` rows once per observed transition. These events end individual rows; the watch stays open. A review
opened and ended entirely between polls can go unseen. Asked without a stream, the watch answers one snapshot.

A snapshot
that does not fit one answer is paged as `PullRequests` is: it carries its first rows and `paged`, it is a
reading of its own, kept the same way, and `PullRequestsPage` gives its rest while the watch goes on; a snapshot that
fits carries no `paged`. A newer snapshot's reading may take an older one's place, so a client still paging an older
snapshot drops it for the newer.

The stream ends only on a named error of the watch's own; `PullRequestsReadingGone`
is only ever an answer to `PullRequestsPage`.

### Tokens and commit makers

Both methods read the person's token at the host's forge, a credential held by the person at the forge's instance
that `porelo host forge-token` declares: the need is `review: read` at the forge's instance, held by the person,
and it is answered as a git or review credential is, by what it states. The port comes from the same bounded,
root-owned plain forge-settings file that command reads. A missing or unusable token answers
`MissingHostForgeToken(need, credential, storeCommand)`, with the need, the id of the credential found whose value
is missing (absent when none answers) and `porelo host forge-token`. A locked or unreadable vault is
`HostPullRequestsRefused` with reason `vault-unreadable`. When the gate's mirror lacks a review head, the reader
fetches exactly the ref the forge's adapter names for that pull request from that repository's loopback copy into
`$XDG_STATE_HOME/porelo/reviews/<project>/<repository>.git`. An adapter that names none refuses the repository with
reason `forge` and the adapter's name.

The fetch goes only to the host's own forge at `http://127.0.0.1:<port>`, checked against the forge-settings file
again and held until git has ended. When the port has changed, the file or the forge's lock is missing, or the forge
is being removed, no git process starts and the answer is `HostPullRequestsRefused` with reason `forge`.

The fetched ref must name exactly the row's head before
its makers are read. The person token reaches git only in its environment, with no proxy or redirects. The gate's
mirror is never written. Neither method is available to a task through MCP: they use the person's forge identity
to read work awaiting human judgment.

### Network and process bounds

The host forge is asked through its adapter, over the loopback at the configured port and with the person's
token lent for each call, never through a request of Porelo's own. Each answer of the daemon is limited to
4 MiB, the rest in pages as above.

Every page of open pull requests is read, each asked with the cursor the one before gave, until a page gives none; the
list is cut at 100 pages, which refuses the read as an unusable answer. A page whose rows are not in the state asked,
repeat a number, whose cursor repeats, or whose address is not the host forge's own pull request of that repository and
number, is refused as an unusable answer. A review that left the open list is looked up in the merged and then the
closed list of its repository, each cut at 100 pages: one found there ends as `merged` or `closed`, and one found in
neither stays kept, with a refusal of that repository as `forge-answer`.

Maker queries allow ten seconds and 64
KiB of output. Review fetches are shallow, keep what they receive in one pack whatever its size, and allow twenty
seconds per git command; the makers query, each fetch command and the 75 seconds a read waits for another read's
fetch of the same repository follow the account's `machines` factor.

Shown fields keep at most 1000 code points,
and at most 50 help trailers are returned.
### Partial failures and carried repositories

A repository the forge or its adapter cannot answer is refused alone, in the answer's `refused`, with a reason and
words, never a status or a path: `forge-access` when the forge says the repository is not there for the person (its
copy is not made yet or the person is not admitted: an administrator of the host makes it or admits them), `forge`
for any other failure of the forge or its adapter (ask again later), `forge-answer` for a review found in neither
ended list, and `not-carried` for an earlier row of a repository the host no longer carries.

The other repositories still answer, and a refused repository's
earlier rows are kept, not ended, until it answers again. A refused token refuses the whole read with `forge-token`: the forge
refuses the person token, renewed with `porelo host forge-token`. Only the repositories the window shows as carried here are asked: those the host's published progress names taken
(the project's own goes with the project), within those its project record names.

A record names the repositories
the host's card names, and none when the card carries the whole project. Progress that does not read refuses the
whole read with `not-carried`. A bound, a head whose makers cannot be read or fetched, or a forge that cannot be reached refuses the observation and ends a stream
with a named error. Absence alone never means closed. Clients must mark retained data stale and ask again.

## A person's gathered push and pull

`porelo host push <project> [<repository>...]` sends the host's approved local `main` to central; `porelo host pull
<project> [<repository>...]` brings central `main` to local `central/main` for reconciliation in a task.

- Run both commands in the person's account, in place of `porelo-host-push` and its `--pull` mode.
- Pull leaves local `main` unchanged. A gathered push never forces central `main`.
- A rejected push stops before later repositories and brings back central's missing commits for a task to merge
  and obtain approval.

### Window stream and write authentication

The window offers the same gathered push through the daemon's `PushToCentral(project, repositories)`. Repository
selection accepts project-file keys or forge names and is optional. Its stream names each forge repository and its stage, then lists what was pushed and what was
already up to date. If everything is unchanged, `NothingToPush` says so. Vault unlock, missing central credentials,
refused central authentication, untrusted host setup, unavailable local token issuance and central push refusal
are separate named answers the window can act on. No process output or credential is sent to the window.

Before the first push, every selected central repository's Git receive service is asked, with the central credential
and the checked CA, whether the token may write: a dry run of a push of an empty commit from a scratch repository
fetches the receive advertisement and sends nothing. Public repository reads do not replace this write check. A central HTTP `401`
stops the whole selection before any repository is pushed. The command names the central forge and `401` and
exits nonzero; the daemon returns `CentralTokenRefused` with `need`, `credential` (the id of the one refused), `forge`
and `status`. That refusal asks for no credential and offers no replacement-token command. A token refused during a later transfer retains any earlier
confirmed pushes in its answer; no rollback is claimed.

### Vault, transfer and cancellation

The daemon asks no passphrase, terminal or sudo password. Unlock the vault through the route it names, or declare
the person's token for pushing at the central with the `storeCommand` of `MissingCentralToken`, then retry. It uses the same checked programs and existing
sudo rule as the command. Issuance and transfer hold one account lock so overlapping releases or a separate
`porelo host forge-token` cannot revoke an active transfer's token. The daemon gives each Git process ten minutes
and stops it when a streaming client disconnects.

A one-shot client can finish sending while still reading. A cut-short write can have reached central; inspect it before retrying. Confirmed earlier pushes remain in the result of a later refusal. This release is a person's judgment and is
never offered to a task through MCP, even when listed locally.

Root publishes the forge's `name`, `git_port` and `adapter` in `/etc/porelo-host/forge.conf`. The `adapter` is the
name of the installed adapter that serves this forge, and a token of the forge is sent with the user name that adapter
declares; a file that names an `account` and no valid `adapter` is refused until the host's installation runs again (`up`). The `git_port` places the forge's
instance at `http://127.0.0.1:<git_port>/`, where the person's token is a credential held by the person; a task's
own token there stays the task's own secret, kept in the task's vault entries as made for its account, and is not a
credential. The checked `name` forms the id of the person's credential, and its `account` is recorded on it. The person's token for
pushing at the central is a credential held by the person at the central's instance, found by the repositories'
central addresses, one credential for a selection. Declare it with `porelo credentials declare`; a vault still holding the `<forge>.person` or
`<forge>.central` entries an older Porelo wrote has them moved to these credentials at its first opening. A missing
credential in a readable vault names the need and this command and runs
nothing. A non-interactively shut vault also refuses before any process runs.

At a terminal, configuration is
validated before a passphrase is asked, and that passphrase is kept for this command only. A shut share-only host
vault names `porelo host unlock <host>`; a device-only vault names its enrolled device. Neither gathered command
reads a token from stdin or expands argument files.

### Push configuration and Git execution

The person's `$XDG_CONFIG_HOME/porelo-host/push/<project>.conf`, located through the account database, supplies `local`,
`owner`, `central-ca`, and `repository <forge-name> <project-key> <https-url>` lines. Follow takes each key from the
verified project file. Several keys for one forge repository repeat the row and resolve to one transfer. Existing
`repository <forge-name> <https-url>` rows remain readable. Either name selects the same repository; unknown or
ambiguous names and selecting one repository twice through different names refuse before transfer, naming the
available key/name pairs.

Its directories belong to the person and are not writable by others; `push` is 0700 and
the file is 0600. Reads check opened descriptors, refuse links, pipes, NUL bytes and more than 64 KiB, and have a
ten-second budget. The CA's entire resolved path is root's alone. Root-owned bundle links, including ancestor links
and relative targets, use the same bounded component walk as the removal check.

Without repository arguments, every
configured repository
is selected in file order. Git uses a private scratch directory and only the current destination's credential,
with no redirects, hooks, credential helpers, proxies, automatic maintenance or inherited configuration. Scratch and
active Git processes
are cleaned on interruption. Git output is captured completely up to 16 MiB per stream; an unreadable or larger
reply refuses without displaying a partial diagnostic.

Once a process exits, its output pipes have one shared
two-second grace period; descendants retaining a pipe cannot hold the command indefinitely.

### Authentication probe

The authentication check is a Git dry-run push (`git push --dry-run`) of an empty commit from a scratch repository to
each destination, run as every other Git call of the transfer is: the same central CA, HTTPS only, no redirects,
proxies, hooks, credential helpers or inherited configuration, and the same credential, which reaches Git only through
the process's environment and never a command line. It fetches the receive advertisement, so a token that may read but
not write is refused before anything is pushed, and sends no pack. It has a fifteen-second deadline. A `401` is a
refused token; any other failure, a time limit or an oversized answer refuses with the forge's HTTP status when Git
named one, and nothing of Git's own wording, saying that no repository was pushed. A forge refusing writes with `403`
names the host, not the token.

### Privileged token issuance

The only privileged operation is the existing `porelo-host forge issue-token`, through this exact sudo rule:

```sudoers
%porelo-people ALL=(root) NOPASSWD: /usr/sbin/porelo-host forge issue-token
```

It takes the person from `SUDO_USER` and checks `SUDO_UID`, with no person argument. Sudo starts in `/` with only
`PATH=/usr/sbin:/usr/bin` and `LC_ALL=C`, so caller secrets, locale and working directory are not inherited. Its stdout goes directly into
the vault and the current operation, never a terminal. If saving a newly issued local token fails, the gathered
operation warns and continues using it in memory. There is no privileged push or pull verb. For removal, the host
keeps `porelo-host project check-central`, the read-only preservation check; `down` is separate.

## Ask the host to follow now

| Caller | Execution |
|---|---|
| Person on the host | Run `porelo host follow` in their own account. |
| Window | Run the same command through the host's login shell. |
| porelod | Never invoke the privileged verb. |

The command waits for one follow pass, joining a pass already running or requested by another person or the timer.
Waiters for the same pass receive the same completion, including failure.

The command runs checked system programs from `/`, without a shell or caller environment:
`sudo -n /usr/sbin/porelo-host org follow-now`. The person comes from sudo's `SUDO_USER` and `SUDO_UID`, checked
against the account database and current root-owned admission and revocation records. Task accounts and unknown,
locked, pending or revoked people cannot start a pass. The exact additional sudo rule is:

```sudoers
%porelo-people ALL=(root) NOPASSWD: /usr/sbin/porelo-host org follow-now
```

There is no login, service or token argument. The fixed `porelo-host-follow.service` continues to run
`/usr/sbin/porelo-host org follow` as root with no caller credential. The package and this sudo rule must both be
installed; an older host program answers unavailable and the client names the update it needs.

### Completion and status codes

A completed pass answers `{"invocation":"<32 lowercase hex digits>","completed":true,"exitCode":0}` and exits
with that pass's status. A failed pass carries its nonzero status in the answer and the process exit code. A
request that cannot obtain a result has no completed answer and a diagnostic on stderr. A pass refused during down
completes with exit 75 and a `reason` field beside `exitCode`; the same reason is printed on stderr.

Status 64 means usage
or a missing sudo identity, 65 means refusal, 69 means unavailable, and 73 means an unsafe or inaccessible host
file or lock; a completed pass may itself return those nonzero statuses. The client preserves the host's output
and status; it maps an older host's unknown-verb status 64 to unavailable status 69.

### Wait bounds and invocation receipts

The host waits at most 660 seconds, including a ten-second account lookup bound. The person's process allows
twelve minutes for that answer. Configuration locks are released before requesting or waiting for the pass.
Canceling a waiter leaves the shared service running. Private receipts under `/run/porelo-host/follow-now`
associate systemd start jobs with invocation identities and retain completions until reboot, so a newer pass
cannot replace the result selected by an earlier caller. Organization details and service logs remain root's.

## A task certificate judged for the host

A machine is a host whose persons start tasks when its installation's record, `/etc/porelo-host/host.yml`, says
`installation: host`, read only when it and every directory above it are root's and nobody else may write them. The
program `/usr/sbin/porelo-host` and the directory `/etc/porelo-host` make no host on their own: a local installation
(`installation: local`) carries both. A machine without `/etc/porelo-host`, or with it but without `host.yml`, is no
host: the host installation leaves the directory without its record after its `down`, after `minimal` on a local
installation and during `up` before the record is written. Where `host.yml` is there and the kind cannot be read
(not root's alone, not YAML, or no `installation` that is `local` or `host`), or the directory's owner and mode cannot
be read, Porelo neither takes the machine for a host nor for none: a start is refused with 65, `CanStart` answers
`HOST_UNREAD`, `porelo build status` and `porelo task certificate` stop with 78, and a message signed by a task key
kept only on the host is refused, each naming the file and why. A task's removal goes on, tells no host and says so:
if the machine is a host, the host keeps the task's record, and the next start of that name is refused until the kind
can be read and the task is removed again. The program is root's alone and reached by sudo. Porelo runs
it only by that path, through `sudo -n`, never with a shell, and never passes a task name beginning with `-` or `@`:

- **Start:** `porelo-host task start <task>`, standard input the task's certificate line and one line end, after
  Porelo has checked the certificate itself. Exit 0: standard output is the forge token alone, or empty on a host
  without a forge; one trailing line end is not part of it. Porelo keeps the token in the task's vault entries for
  its gate, never in the container or a file.

  Any other exit fails the start: 69 is answered as 69, every other
  code as 65.

  Porelo shows the helper's standard error, never its standard output.

  A refused start answers nothing on standard output and leaves no record of its own.
- **Going on in an earlier branch:** `porelo-host task start <task> --goes-on-in porelo/<old>`, the option at most
  once, records the task on the branch of the person's ended task `<old>`, as the record's field `goes_on_in`. The task
  then pushes that branch alone, not `porelo/<task>`, until it ends. Porelo gives the option for a task that
  [goes on in a pull request](how-it-works-details.md#going-on-in-a-pull-request).

  The start is refused with 65, naming the branch, unless every record of the name `<old>` in the project, live or
  ended, is the same person's and at least one has ended and none is live; and while another live task of the project,
  anyone's, goes on in that branch. `<old>` itself is started again only once that task has ended. The same
  certificate again keeps the record only with the same branch. A value that is no `porelo/<task>`, or the task's own
  branch, is refused with 64.

  A task started without a certificate never ends in the record, so its branch is never free to go on in, and one that
  goes on in a branch holds it for good.
- **End:** removing the task runs `porelo-host task end <project> <task>`, which answers
  `{"task":"<task>","ended":true}`; any other answer is reported as not ended.
- **Record and token:** the host records a task as `/var/lib/porelo-host/tasks/<login>/<project>/<task>.json`, the
  project taken from the certificate's principal (`default` for a task started uncertified), and names its forge
  token `porelo-task-<project>_<task>`; a project never holds `_`.

  So one person's tasks of one name in two projects
  keep their own record and token, and neither's start or end touches the other's.

  Ending a certified task moves its record to `tasks/<login>/<project>/ended/<fingerprint>.json`, marked
  `"ended":true`, so the task's name is free at once for a new certificate, while `porelo-host task show` still
  answers the ended record by its fingerprint. A start while the earlier task is not ended is still refused
  with 65. An ended record is no live task: it admits no pusher and no end, and only its certificate still counts for a push's signed commits until it expires. A task started uncertified holds
  no fingerprint, so its record stays where it is.

  A record of the earlier layout,
  `tasks/<login>/<task>.json`, is still listed and swept, and ended by its token `porelo-task-<task>` when its
  certificate names the project the end names; the end moves it to the project's `ended/` directory like any other.

- **Show:** `porelo task certificate <fingerprint>` asks `porelo-host task show <fingerprint>` for a
  certificate this machine did not keep, and does not believe an answer naming another key.

### Certificate verifier

The helper has Porelo judge the certificate before it records anything, run as root's throwaway user with no home,
vault or network; it reads only the files its flags name and writes nothing:

```
porelo task check-certificate --task <task> --login <login> --keys <file> [--krl <file>] [--most-days <days>] [--json] < certificate
```

- **`--keys`** is the person's keys in force, one OpenSSH public key line each, as the host applied them from its
  verified organization; an empty file refuses every certificate.

  **`--krl`** is the revocation list in force.
- **`--most-days`** is the longest a certificate may hold, in whole days from 1 to 3650, 7 without it; the host
  passes its own `certificate_days` from [`host.yml`](configuration-details.md#the-hosts-settings), never a person's.
- **Standard input** is one line of at most 16 KiB, ending in at most one line end; anything longer, a second line
  or no line is refused before anything parses it.
- **Accepted** only as `porelo task start` gives it: one `ssh-ed25519-cert-v01@openssh.com` user certificate,
  signed by exactly one of `--keys`' lines, an Ed25519 key, neither that key nor the task's key revoked by the
  list; exactly one principal, `task:<project>:<task>`, of that task and a project name or `default`; the key id
  `porelo task <task> by <login>`; valid now or within five minutes from now, and valid before at most `--most-days`
  days and five minutes from now, both by the host's clock, as the start judges it; no critical option, and
  the extensions `ssh-keygen` grants by default, each empty: `permit-agent-forwarding`, `permit-port-forwarding`,
  `permit-pty`, `permit-user-rc` and `permit-X11-forwarding`. <!-- not-a-citation: an OpenSSH extension -->
  The optional extension `release@porelo` is also accepted; every other extension is refused.
- **Release** is one SSH string with nothing after it, holding at most 2048 ASCII characters in the canonical form
  `v1:<purpose>:<work>:<reads>:<repositories>`. Purpose and work are UTF-8 encoded as base64url without padding.
  Purpose follows the stock's rule: nonempty, at most 200 Unicode code points, without controls or unpaired
  surrogates. Work is the person's opaque description of what starts, may be empty, and has at most 300 Unicode
  code points; categories Cc, Cf, Cs, Co, Cn, Zl and Zp (control, format, surrogate, private use, unassigned, line
  separator and paragraph separator) are refused; whether a character is unassigned is judged by the Unicode
  version of the Java that reads the release. Reads is `own` or `project`; repository names follow the
  project's repository-name rule, are sorted by character code, occur once each and are joined by commas. An
  empty list is accepted only with `project`. Malformed UTF-8, padding and every alternative spelling are refused.
  The check reads the release without comparing it to the certificate's project or changing its JSON answer;
  a refusal names the failing rule without printing any part of the field. Install this support on every host
  before certifying the first key with a release: an older host refuses the extension.
- **The answer** with `--json`, exit 0, alone on standard output; `fingerprint` is the task key's, `signed_by` the
  person's key that signed it, the times UTC:

```json
{"task": "fix", "project": "acme", "principal": "task:acme:fix", "key_id": "porelo task fix by alice",
 "fingerprint": "SHA256:...", "signed_by": "SHA256:...",
 "valid_after": "2026-10-31T14:00:00Z", "valid_before": "2026-11-07T14:01:00Z"}
```

- **Refusals**, with nothing on standard output and one line on standard error naming the rule, controls replaced:
  65 for a certificate not accepted, 64 for a task or login that is not one or a `--most-days` outside 1 to 3650,
  66 for a named file missing or unreadable, the revocation list included, and 70 for Porelo's own fault. The host
  records the certificate only after exit 0, and checks itself that `project` is one the person belongs to.

## A task started without a certificate on a host in test mode

### Switch file and discovery

A measuring host has no applied organization or certifier. Only root enables test mode: its role writes `/etc/porelo-host/test-mode.json` at `up`, `{"v": 1, "switches":
["start-uncertified"], "why": "<text>"}`, and removes it at `down`. The host acts on it only as a regular file, not a
link, root's, mode `0600`, in root's directories that neither group nor others can write; a file that is missing,
of another `v`, unreadable or failing a check holds no switch, never all, and a name the host does not know is
ignored. `sudo porelo-host test-switches --json` answers `{"switches": [...]}`.

### Start behavior

Where a start gets no certificate,
Porelo asks it; without `start-uncertified` it refuses as before. With it, Porelo warns on standard error that the
task starts **without** a certificate and that what it passes on is vouched for by nobody, asks "Start the task
without the check? y/N" at a terminal, and takes `--yes` as the answer; without a terminal and without `--yes` it
refuses.

It then runs `porelo-host task start <task>` with an empty standard input, which the host accepts only
while the switch holds, for a person in `porelo-people` and the project `default`, and records as uncertified. No flag of Porelo's turns the check off on a host that is not in test mode, and a start through the daemon is
refused as before.

## A push judged when it arrives

The pre-receive hook of the host's forge has Porelo judge every commit a push brings, rather than a checker of its
own, so the rules that decide which signatures count are Porelo's alone. It runs in the hook's environment, without a
home, a vault or the network, against the files the host applied, and writes only the scratch files ssh-keygen reads,
under `TMPDIR`, removed before it answers:

```
porelo commit verify --repository <git-dir> --signers signers --certifiers certifiers \
    --krl revoked.krl --certificates certificates --json < pre-receive input
```

- **`--signers`** are the project's keys in force, as the organization answers them (no `valid-before` line signs a
  new commit); **`--certifiers`** its `certifiers` lines, of which only those in force at the arrival count (no
  `valid-before`, any `valid-after` passed, the `git` namespace admitted), each line read as ssh-keygen reads it - a
  principal list in quotes may hold spaces, a blank is a space or a tab only, and a `valid-after` day past its month's
  end or second 60 or 61 rolls over;
  **`--krl`** the revocation list in force; **`--certificates`** the host's recorded task certificates a push needs,
  one `porelo-host task show` answer per line.
- **Each new commit, merges included, must carry an SSH signature that holds now**, over what git verifies - the commit
  without any header whose name starts with `gpgsig` - however the commit is dated: a person's by a key in force,
  verified as git verifies it by each principal `ssh-keygen -Y find-principals` names for the key's lines, a
  task's through its certificate from a certifier, valid now, for `task:<project>:<task>`, or a task's plain key whose
  recorded certificate would itself be accepted; nothing the KRL revokes.

  Anything else is refused, and a deleted ref judges
  nothing.
- **The pushed objects are read through the quarantine git gives the hook**; no other git configuration, hook or
  proxy of the account takes effect.
- **Exit 0 lets the push in; 65 refuses it**, with one line per refused commit on standard error, `<commit>
  <reason>`, which the hook may show the pusher.

  Every commit is judged, however many the push brings, so all
  refusals are named at once. The JSON answer on standard output is every verdict with its signer, for the host to
  record; its fields are in [Commands](commands.md#commit).
- **The commits are walked in windows of 4096**, each handed on as it is judged, so neither the verifier nor the
  host keeps a list of the push in memory.

  Every window walks against the refs as they stood when the walk began,
  so a ref that lands meanwhile hides no commit of the push; refs that cannot be read whole refuse it.

  Root stages
  the verdicts it reads under `/var/lib/porelo-host/push`, on disk, not in `/run`, and removes them once the push
  is answered; a judgment first removes those a killed porelo-host left, older than its own deadline, and names
  in its log a folder that cannot be removed.
- **The pusher sees the first 100 refused commits and how many more are refused.**
- **The check is first handed no recorded certificate**, since a commit that carries its certificate needs none; a push
  it accepts is answered and recorded at once.

  When it refuses the push cleanly, with every verdict and its summary line,
  root takes the `key` field of each commit refused as signed by no signer in force and no record, keeps those
  fingerprints that the project's valid records name, each once, and runs the check a second time with every valid
  record of these keys alone, in a unit of its own; that answer is final, and only it is recorded. With no such
  record, the first refusal is the answer; a timeout, a crash or broken output is a failure as before, never a reason
  for a second check. A key brings its records in and no right with them: every rule, certifier, end and revocation
  is checked in the second run as in the first.

  How many valid certificates the project holds therefore never stops its pushes; only a push whose own plain-key
  commits need more records than one credential holds (1 MiB) is refused: `this push holds commits of too many tasks
  signed without their certificate`.
- **The worker may run 270 seconds and the host waits 280** for it, both times the host's `machines` factor from
  `/etc/porelo-host/host.yml`; a second check gets only what the first one left of these limits.

### Forge verification badges

The host's forge itself shows these commits as unverified (`no_gpg_keys_found`): Forgejo counts an SSH signature only
for a key its account holder verified by signing a token in the forge's web settings, which neither the follow nor a
task's start does, and a commit whose committer email is not the account's never verifies there. That is how it is
meant: the push judge above is the check, and the forge's badge is not.

## Reading a repository's arrivals

Root's push judge appends accepted commit judgments to its private ledger at
`/var/lib/porelo-host/arrivals/<project>/<repository>.jsonl` and publishes a complete snapshot at
`/etc/porelo-host/organization/arrivals/<project>/<repository>.jsonl`. Each UTF-8 JSON line carries the
recorded `verdict` and UTC `arrived` time. An `accepted` row also carries `commit`, `ref`, and the
verifier's `signer` object; `migrated` rows identify commits predating the judge, and an `armed` row
marks installation of the hook. Reading preserves those historical judgments without verifying
signatures again. The snapshot records the pre-receive judgment, not proof that the forge subsequently
updated a ref.

### Publication and reader admission

The snapshot is root-owned, created with mode 0600 and granted named-user read ACLs through the host's
existing publication helper. Readers are the applied project's unlocked members whose host person
records are unlocked and not pending, whose cards are present, unrevoked and unexpired in both the
applied organization and person files, and whose local accounts exist. The ACL mask permits read only;
others have no access. Publication directories permit traversal without listing (0711).

Follow
revokes former readers before slow reconciliation and rebuilds snapshots from private ledgers, so an
upgrade or a membership change needs no new push. Taking off a repository or removing a project
revokes its publication before deleting private history. A failed publication leaves the answer unavailable. If revoking old snapshots fails, their directory stays closed and further publication is refused
until root repairs the failure and runs `porelo-host org follow` successfully. Complete ledgers are
streamed when published.

Follow scans the private ledger through its locked descriptor with a 128 KiB
bound per line, so ledger growth never prevents another judged push or follow. Arming records pre-hook
commits and the hook marker privately; the same follow publishes them after admission is complete.

### Daemon reading

The daemon's `Arrivals(project, repository)` reads that file directly, without sudo or a host
script. It accepts only a regular root-owned file under root-owned directories, with no symlinks and
no group or other write permission anywhere in the path, using the same checks as central state. `state: read` carries `entries` in ledger order. Missing, unreadable, unsafe, oversized or malformed
data yields `state: cannot-say`, a named `why`, and no entries; it never means that nothing arrived.

The reader accepts at most 16 MiB, independently of the host's complete publication. An empty file
is unavailable: an armed repository without commits has an `armed` row. Repository names use the
forge's lowercase on-disk spelling; callers may use the repository's display casing. A task's MCP
endpoint can read arrivals only for its own project.

## The answers a second run reads

A playbook writes only what differs; `up` also restores admitted people's runtimes and restarts their user managers.
It asks:

| Command | Answer |
|---|---|
| `porelo agents --json` | `{"vault": "open"\|"shut"\|"none", "agents": [...]}`, each with `name`, `found_by` (the description or executable that named it), `credential` (the vault entry it is signed in under: its default provider's when the vault holds it, else that of another provider it can use, the first by name of several, or its own name when it is not brokered; while it is signed in under none, its default provider's), `flow` (how its sign-in works, as its definition's `login.flow` says: `paste-code`, `device-code` or `loopback`, and "" when it does not say) and `signed_in`. `signed_in` is given only while the vault is open, and is false for a sign-in lacking what its provider sends beside the token and for a credential of a kind its provider cannot be reached with through the broker; an agent whose default provider cannot be used (none named, none declared, or a dialect it does not serve) has no `credential` while it is not signed in, and one that can use no declared provider has no `signed_in` either, since its start is refused whatever the vault holds; `name`, `found_by` and `flow` are always given, and with them what the agent's definition declares, as `agents --verbose` prints it: `defaultProvider` (null when it names none), `commits` (`name`, `email`), `trailer` (the commit hook's arguments, null for none), `allowedDomains`, `refusedDomains`, `resume` (boolean) and `subagents` (`COUNT` or `OFF`). `found_by` is the executable; no other field names it. No value is printed. |
| `porelo-setup.sh --json` | `{"v", "changed", "parts"}` alone on standard output, every other line on standard error. `changed` is false when nothing was installed or written. A package older than the repository offers stays, and is said on standard error. |
| `porelo task stop --all` | Stops every running task of the account and its helpers, and removes nothing. Exit 0 when nothing of the account runs any more, nothing having run included; 70 when something survived, each named on standard error as `porelo: still running: …`. `down` runs it before `vault clear` and stops on 70. Standard output is for a person. |
| `porelo vault clear --yes --force` | Clears the account's vault, locked or open, and what the keyring caches of it, without asking and without a terminal. Exit 0 when the vault is gone; 1 when anything was not removed, a running task holding a token from it among them, each named. `--json` gives the same as values. |
| `porelo vault put NAME --json` | `{"name", "stored"}` alone on standard output, every other line on standard error; `stored` is false when the entry already held exactly this value, kind and settings, and then nothing is written. The same for `--from-file` and standard input. No part of the value is printed. The play reports a put as changed only where `stored` is true. |
| `porelo vault status` | Exit 0 open, 3 shut, 4 no vault, 70 for a file that is not a vault. `--json` gives `{"exists", "open", "path"}`. "Open" is proved by reading the vault with what the account keeps. |

### A person locked out

 [Root's person maintenance](#roots-person-maintenance) removes admission and keeps
the record for retry on failure. Vault cleanup runs as the person, without a terminal or input, only after
all their tasks have stopped.

### A host nobody sits at

 The second play stops when `porelo vault status` answers 3 or 4, and the vault is
opened from outside: on their own machine a person runs `porelo host unlock HOST --host-key SHA256:... --login ACCOUNT`,
which derives the share with their key and sends it over ssh, and makes the vault when there is none, as
[Credentials](credentials.md) says. A host vault has no passphrase and never asks for one.

Once opened, it stays open while Porelo is updated or `porelod` restarts. `porelo vault lock`, `porelo vault clear`
and a reboot of the host shut it; after a reboot the person runs `porelo host unlock` again.
