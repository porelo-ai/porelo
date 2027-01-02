# Porelo Commands in detail

Complete command syntax, lifecycle rules, output fields and refusals.
For everyday jobs, see [Porelo Commands](commands.md).

| Group | What it does |
|---|---|
| [`task`](#task) | Runs and inspects agent tasks. |
| [`build`](#build) | Asks a project's forge what a branch or a commit built. |
| [`shield`](#shield) | Inspects and changes what a task may reach. |
| [`vault`](#vault) | Manages stored credentials. |
| [`host`](#host) | Opens a host vault with the person's local SSH key. |
| [`credentials`](#credentials) | Records which credential each destination is connected to with. |
| [`card`](#card) | Checks a person's card; makes and checks a host's. |
| [`org`](#org) | Answers the organization: its people, projects and hosts. |
| [`gate`](#gate) | Reviews and forwards what an agent pushed. |
| [`forge`](#forge) | Lists and sets the forge instances this machine reads pull requests from. |
| [`commit`](#commit) | Judges the commits a push brings to a host's forge. |
| [`talk`](#talk) | Shows and moves the messages a task exchanges with other tasks. |
| [`agents`](#agents) | Lists the agents installed on this machine. |
| [`providers`](#providers) | Lists the model providers, and what the vault holds for each. |
| [`project`](#project) | Lists, opens and removes the projects of this machine and of the organization. |
| [`setup`](#setup) | Makes this account ready: OCI hooks, daemon, vault. |
| [`doctor`](#doctor) | Checks whether this machine can run a task. |
| [`prune`](#prune) | Shows what nothing owns any more; removes it with `--yes`. |
| [`tighten`](#tighten) | Makes what Porelo left behind readable by this account alone, and says what it changed. |
| [`panic`](#panic) | Stops every task and helper, removing nothing. |
| [`keep`](#keep) | Copies the usage and work records into a directory, or puts them back from one. |
| [`daemon`](#daemon) | Reaches the daemon on this machine. |
| [`service`](#service) | Reaches a service this host serves, by its role. |
| [`completion`](#completion) | Prints the TAB completion script for a shell. |
| [`approve`](#approve) | Returns reviewed work to its source checkout. |
| [`review`](#review) | Reads a review's open points and decision. |
| [`identity`](#identity) | Manages the person's own card and keys. |
| [`ecosystems`](#ecosystems) | Lists installed ecosystem adapters. |
| [`events`](#events) | Reads and verifies this account's event log. |
| [`telemetry`](#telemetry) | Chooses which task records a collector of the person's own gets. |
| [`clear`](#clear) | Clears projects and task data from the account. |

## Command selection and terminal behavior

TASK is a name as `porelo task list` shows it; leave it out and the command lists the names it would
take. PROJECT is a name from `porelo project list`, never a path.

### Set up this account

`porelo setup`, then `porelo doctor`; `porelo agents` lists the installed
agents. Preparing the machine itself is in [running Porelo](running.md#preparing-a-machine).

### Get a credential in

`porelo vault login claude` runs the agent's own login in a throwaway
container and needs nothing installed. What that login's terminal shows, a pasted code among it, is written to no log.
`porelo vault import claude` copies an API key an install here holds, and refuses a subscription sign-in, naming
the command that signs in for Porelo instead. `vault login` on an agent that holds an API key here offers the import
at a terminal - import (the default), log in all the same, or cancel - and refuses with both commands named without
one. A subscription sign-in the install holds does not stop the login, which says that it may end that one.

The other way round, `vault import` with nothing to import offers the agent's own
login, and `vault unlock` with no vault offers `vault init`, each run as that command on this terminal. At a
task's start, a copied API key older than the agent's is offered to be refreshed; a credential stored under the agent's
name answers no provider's need and is not looked for there. `porelo vault put NAME`
stores a value you already have; `porelo providers` says which names to use.

### Open and close the vault

A command that needs a shut vault asks for the passphrase at the
terminal and carries on: for that command alone, or, for `task start`, `run` and `resume`, the way
`porelo vault unlock` keeps it open, since the task needs it afterward. Without a terminal it refuses
and names `porelo vault unlock`. `porelo vault unlock --for 30m` caches the passphrase for a while (there
is no default limit), `porelo vault lock` drops it, `porelo vault passphrase` changes it. To start
over, `porelo vault clear --yes` removes it, and `porelo vault init` makes a new one.

A share-only vault never prompts for a passphrase: commands name `porelo host unlock <host>`.
`porelo vault init --share-stdin` creates one with only an `ssh-agent` slot, and
`porelo vault unlock --share-stdin [--json]` opens it. Both take exactly 32 binary bytes then end of input,
refuse a terminal and exclude passphrase sources. The daemon holds a host share in locked native memory and keeps it in the
account's kernel keyring, so the vault stays open over a restart or an update of `porelod`, until lock, clear or
reboot; omit `--for`. Where the keyring does not take it, `vault init`, `vault unlock` and `vault rekey` say on
standard error that a restart of `porelod` will shut the vault; exit code and standard output stay the same.

From the person's machine, use
`porelo host unlock example.org --host-key SHA256:... --login alice` with the verified host fingerprint.
A rejected share answers exit 77 and, with `--json`, `{"vault":"other-key"}`; successful JSON unlock answers
`{"vault":"open"}`. Malformed files and content that fails authentication after opening a slot answer 70.
`host unlock` initializes a new vault when the remote unlock answers exit 66 (`{"vault":"absent"}`).

On exit 77
it asks for a yes on the terminal; `--yes` authorizes clearing and recreating the vault with this key in scripts.
Without consent it exits 77 and keeps every entry. A reset requires every sign-in again.
The remote executable defaults to `porelo`; use `--remote-porelo <path>` for an account installation, naming the `porelo` in that account's local `bin` folder.
`vault unlock` itself never resets a vault.

See [credentials](credentials.md).

### Start work

In a checkout, `porelo task start` works in the project that names its repository,
else in `default`, and names the task after the repository. A first start in a checkout with no project asks
the installed [adapters](ecosystem-adapters.md) what it needs, says in one line the packages and tools found and how
many hosts it would open, with each image line and each host only the checkout names under it, and at your yes writes `porelo.yml` where you stand, for you to commit, and allows its settings.

In `default` the checkout is the source,
both ways: its committed history goes into the task, local commits included, and the approved work
comes back into it; its remote is yours to pull from and push to, and Porelo never reaches it. A project
that names the repository takes it from its remote and sends approved work there instead.

Elsewhere, name both:
`porelo task start -p PROJECT -r REPOSITORY`. The same verb creates a task, brings back a stopped one
with its workspace. At a terminal it enters a running task as `attach` does; without a terminal it refuses. `--notes` says everything at a first start: each finding with its file,
each host, and each adapter's remarks whole. Tool failures and other failures are shown separately before the question,
with or without `--notes`, each text once.

Leaving the session keeps the container; `--rm` does
not. A project your organization names needs nothing first: `porelo project list` shows it.

### Find and re-enter a task

`porelo task list`, `porelo task status TASK`, `porelo task attach TASK`,
`porelo task logs TASK gate.log -f` to follow one log.

### When the source moves on

`porelo task refresh TASK` brings what the checkout (or the remote) gained
into the task's gate and tells its agent, which brings it into its workspace with `git fetch porelo`.
Starting a stopped task does the same on its own.

### End a task

`porelo task stop TASK` keeps everything. `porelo task remove TASK` destroys the
workspace, which lives in the container; `--rescue` first pushes unpushed work to the gate.
`porelo panic` stops everything and removes nothing.

### Bring a task's work back into your checkout

In the checkout the task was started from,
`porelo approve` shows what waits at the gate and, after yes, puts it on the branch `porelo/TASK` there -
never on the branch you have checked out, and never to a remote. With several tasks it asks which, or
takes `porelo approve TASK`. A script answers with `--yes --commit ID`, naming the commit a person saw.

### Review what an agent pushed

Inside a task, `git push` goes to the gate. Outside:
`porelo gate pending`, then `porelo gate review`, `porelo gate checkout`, `porelo gate approve` or
`porelo gate reject`, each with `-p PROJECT NAME`.

### Change what a task may reach

`porelo shield egress --add-set maven` or
`--add-domain example.com` shows the hosts it opens and the `egress` section to write into
`project.yml`: select it with `-p PROJECT` and use `--dry-run` to print the proposed section. Porelo changes no project file that exists. `porelo shield sets` lists the sets. While
it runs, `porelo task clearance TASK prompt` asks about each blocked connection.

| Symptom | Try |
|---|---|
| a command refuses and names no task | `porelo task list`, or leave the name out |
| the agent cannot authenticate | `porelo vault list`, then `porelo doctor` |
| is there work in there I would lose? | `porelo task status TASK`, while it still runs |
| a task starts and then does nothing | `porelo task logs TASK`: something it needs is probably blocked |
| a push never arrives | `porelo gate pending`: it waits for review |
| "hooks are not registered" | `porelo setup`; starting a task does it too |
| everything at once | `porelo panic`, which removes nothing |

## build

| Command | What it does |
|---|---|
| `porelo build status -p PROJECT [-r REPOSITORY] --branch=BRANCH` | Reads the branch's head, its build verdict, runs by trigger and id, and jobs with failed tests and forge pages. |
| `porelo build status -p PROJECT [-r REPOSITORY] --commit=SHA` | Reads the build of a full 40- or 64-character hexadecimal object name. |

Choose exactly one of `--branch` and `--commit`. `-p`/`--project` and `-r`/`--repository` take keys from the
project file. Without `-p`, this checkout's origin must match a project of this machine; the query never adds the checkout
to `default`. Without `-r`, the matched repository is used, or the project's own when it is the only repository;
otherwise the command names the keys to choose from.

`--logs=failure` is the default; `--logs=all` reads every job's log, and `--logs=none` requests no logs.
`--json` writes one object with `project`, `repository`, `branch` (null for a commit query), `commit`, `verdict`,
`detail` and `jobs`; each job has `name`, `result` and `log` as text, and optional `run`, `failedTests` and `url`.
When the reader names runs, `runs` lists their `name`, `result`, and optional `event` and `id`.

Human output lists runs with their trigger and id, with jobs under the run whose id they name. Jobs with no run,
an unknown run, or an ambiguous id are listed apart. A failed job with named failed tests prints each on its own
line instead of its log, even with `--logs=all`; otherwise the requested log is printed.

At most 50 tests of at
most 200 code points each are shown, with line breaks and control characters replaced by spaces. A job's page
is printed only when its HTTPS URL names the selected repository upstream's host (ignoring case), including
in JSON; a different API host does not change the page's allowed host. JSON keeps the `log` field empty for a failed job with named tests, and carries the requested log otherwise.

Human output escapes every control character
except newline and tab as `\xNN`, and every format character - a bidirectional override, an invisible joiner -
as `\uNNNN`, both in lowercase hexadecimal, so a log cannot rewrite or reorder what the terminal shows.
A carriage return right before a newline is read as the line end.

The project must declare `builds:` and `security_class: online`; see [the project file](project-file.md).
The reader and its API come from that declaration and the credential comes from the vault on the host.
At a terminal a shut vault asks for its passphrase; a script must unlock it first. The token is never printed.

| Exit | Meaning |
|---|---|
| 0 | A `success`, `queued`, `running` or `unknown` build answer. |
| 1 | A `failure` or `cancelled` build answer. |
| 2 | The project is unknown or no project matches the checkout. |
| 64 | Invalid options, an abbreviated commit, or a repository that needs to be chosen. |
| 69 | The reader is not installed, the branch is absent, or the forge refuses the query; the message names the next action. |
| 70 | The reader gave no answer or another unexpected failure occurred; the trace is in `failures.log`. |
| 77 | The vault is shut or the credential entry is missing. |
| 78 | The project has no `builds:` configuration, including `default`, or this machine's installation kind cannot be read ([hosts](hosts.md#a-task-certificate-judged-for-the-host)); the message names the file and why. |

## task

| Command | What it does |
|---|---|
| `porelo task start [TASK]` | Creates a task, or brings back a stopped one with its workspace. |
| `porelo task list [--json]` | Lists the tasks, with what each is doing and how long it has been in its state, and after them [the starts under way and those that failed](#starts-under-way). `--json` answers a program once, as the daemon's `List` does and with no daemon: `tasks`, `unrecognized`, `starts`, `startsHeld` (every hold of the account's unattended starts, `kind`, `id`, `since`, `by` and for kind `host` `reasons`; an empty list is none), `restartedAt` where it reads, `usageReached` (each agent and provider whose usage limit stands, `agent`, `provider`, `since` and `until` where the provider named a reset; empty on a fresh account, absent only when the records cannot be read) and `deputy` (`state` `NONE` while the account has none); it does not go with `--watch` (exit 64). |
| `porelo task status TASK [--json]` | Everything known about one task, including unpushed work; `--json` answers a program, `absent` for none. |
| `porelo task records --project PROJECT --since TIME [--json]` | A project's task records whose task ended at `TIME` or later, or works still, removed tasks' among them, oldest first: what each worked on, from when to when, its tool calls and its reports. |
| `porelo task shown TASK [--save DIR] [--json]` | The pictures a task showed its person with `Show`, a removed task's too, oldest first: each one's number, time, kind, size in pixels and bytes, and the name the agent gave, as display text only. `--save DIR` writes Porelo's own copies into an existing directory as `<task>-<number>.<kind>`, never under the agent's name and never over a file already there; `--json` answers as the daemon's `Shown`. |
| `porelo task reports TASK [--after N] [--json]` | What a task reported back with `Report`, a removed task's too, oldest first, the ones numbered after `N` (all by default), at most 1 MiB: with `--json` the answer of the daemon's `Reports`, `reports`, `last` and `more`. |
| `porelo task logs TASK [LOG]` | Shows what the task's helpers on this machine wrote, and in `task.log` what an unattended agent printed. |
| `porelo task logs TASK --zip [FILE] [--with-agent-output]` | Keeps the task's logs, its status, files and talk log in one archive readable by you only, with `SHA256SUMS`. |
| `porelo task attach TASK` | Opens a running task's session. Ctrl+b then d leaves it without ending it. While the task is still being started, it says so, waits and goes in once the start has ended; Ctrl+C ends only the wait. Where the start failed, it says so and ends with the start's exit code where that is known, otherwise 69. |
| `porelo task stop TASK` | Stops a task and its helpers. Container and workspace stay. |
| `porelo task remove TASK` | Removes a stopped task: container, state and workspace. |
| `porelo task label TASK [CAPTION]` | Gives a task a caption. Not a rename. |
| `porelo task give TASK FILE [--as NAME]` | Hands a file on this machine to a running task, read-only in its `/porelo/files`. |
| `porelo task take-back TASK NAME` | Takes a handed-in file out of a running task's `/porelo/files` again. |
| `porelo task files TASK` | Every file handed to a task, also after it is gone: who, when, size, sha256, and the address a file porelo-mcp fetched came from. |
| `porelo task take-out TASK PATH [DESTINATION] [--accept-reminder]` | Takes one file out of a running or stopped task into a [new file on this machine](running-details.md#taking-a-file-out-of-a-task), such as `porelo task take-out fix-1 /workspace/shop/report.pdf ~/Downloads/`, and prints its size and sha256. It says first that the file comes from an agent and may do harm when it is opened or run, and asks; `--accept-reminder` accepts that where nobody can be asked. Exits 65 when that is not accepted or the file is no plain one or too large, 66 when nothing is at `PATH`, 69 when there is no such task, 73 when `DESTINATION` is already there or in no folder, and 70 when it fails. |
| `porelo task subtrees [-C PATH] [--json]` | The repositories a checkout holds as [subtrees](#task-subtrees): each one's address, branch and commit, and whether its source moved. `--json` answers a program as the daemon's `Subtrees` does. |
| `porelo task subtrees pull DIRECTORY... [-C PATH]` | Brings the named subtrees up to their confirmed sources, each as one squashed merge. |
| `porelo task subtree-source keep DIRECTORY --address ADDRESS [--branch BRANCH] [-C PATH]` | Confirms where a subtree comes from, once the address holds the commit the subtree was taken at. |
| `porelo task subtree-source forget DIRECTORY [-C PATH]` | Forgets it again; nothing in the checkout changes. |
| `porelo task watch-builds TASK ...` | Run by an online task's launch, not by hand: follows what the task pushes and hands each build's verdict into `/porelo/files`. |
| `porelo task prepare -p PROJECT [-r REPOSITORY]` | Builds the project's task image without starting a task; with `-r`, the image a task on that repository gets, chosen as a start chooses it, but for an agent found signed in, which it does not take. |
| `porelo task clearance TASK MODE` | Sets what happens to a blocked connection: `prompt`, `allow`, `deny` or `off`. |
| `porelo task certify TASK [--until TIME] [--host LOGIN@HOST --project PROJECT]` | Certifies a task's key anew for another week, by your agent, whether the task is running or stopped. With `--until`, until that time, UTC like `2030-01-01T00:00:00Z`, at most `task.certificate_days` away, and the new certificate keeps what the release of the old one said: its purpose, its work and its repositories; an end already past or too late is refused with exit 64, and so is `--until` with `--host`. With `--host`, the task of that project on that host, by its own name, reaching a host your organization lists as `task start --host` does. A start that would run the task's agent with nobody attached, by a prompt or from its inbox, is refused once the certificate has ended, whether its container is up or stopped: exit 65, reason `certification_refused`, naming the end and this command, which takes a stopped task too. Going into your own task is not refused. |
| `porelo task certify --stock PROJECT --for PURPOSE --count N --until TIME (--repository REPOSITORY... \| --whole-project) [--host LOGIN@HOST]` | Fills a key stock: makes task keys on this machine, or with `--host` on that host, up to `N`, and certifies each by your agent until `TIME` (UTC, like `2030-01-01T00:00:00Z`, at most `task.certificate_days` away), which starts nothing. The stock is one per project and purpose; the purpose is any text of 1 to 200 characters without control characters, and Porelo reads no structure from it. Each certificate carries the [release](#a-key-drawn-from-a-stock) you typed: `--repository`, repeatable, names a repository the keys may start tasks in, by its key in the project file, and is needed unless `--whole-project` or `--end` is given; a name the project does not have, or one named twice, is refused with exit 64. `--whole-project` lets the released tasks also read every repository of the project, never work on one outside the list. Before the first signature it prints `The keys signed now may start at most <count> tasks for "<purpose>" until <end> UTC, in <repositories>.`, ending in `and may read the whole project` with `--whole-project`; it speaks of these keys only, since keys left from an earlier release can start tasks in the same repositories. Only the keys whose release covers the one typed count toward `N`: a higher `N` later adds keys, the same adds none, a release for another repository adds `N` of its own beside those already there, and a new `TIME` holds for the new keys only. A key past its end is dropped and counts as missing. The command says how many certified keys are left and until when. With `--host` your own computer builds the release from the options typed there and signs it; the host gets them only to count. The private halves stay in that machine's vault, so a shut vault refuses; `--end` drops every key of the stock that no start has drawn, without the vault, and is refused with exit 64 beside `--count`, `--until`, `--repository` or `--whole-project`. No task reaches a stock. |
| `porelo task certificate FINGERPRINT [--json]` | Says which task a key signed for, who certified it and while, after the task is gone too; on a host, from the host's own record. A key of a stock also shows what it was released for, read from its certificate: the purpose, the words for the work, the repositories and whether it may read the whole project, as rows of text or as `release` under `--json`, its text with control and separator characters shown as `?`. Exit 78 when this machine's installation kind cannot be read ([hosts](hosts.md#a-task-certificate-judged-for-the-host)), naming the file and why. |
| `porelo task check-certificate --task TASK --login LOGIN --keys FILE [--krl FILE] [--most-days DAYS] [--json]` | Run by a host's helper, not by hand: checks the task certificate on standard input before the host records it, and writes nothing ([the host's contract](hosts.md#a-task-certificate-judged-for-the-host)); `--most-days` is the longest it may hold, 1 to 3650 days, 7 without it, the host's own `certificate_days`. |

### task subtrees

A subtree is another repository that lies in a directory of the checkout, added with `git subtree add --squash`.

- **An address is used only once you confirm it.** A remote of the checkout or the project can suggest one, and the
  list says so and does not ask it; `subtree-source keep` confirms it. The address must hold the commit the subtree was taken at: one that
  does not, or that cannot be asked, is not kept, and the command says which. Without `--branch` the address's default
  branch is kept.
- **What you confirm stays on this machine**, for one checkout and one directory, readable by your account alone, and
  never in the repository. It goes when the checkout's repository is removed from Porelo.
- **A pull brings the source's files and nothing its commits say.** The squash commit names the directory and the two
  commits, with the lines `git subtree` writes, so `git subtree` works on the result. The commits are yours.
- **A pull that fails leaves the checkout as it was**, and the other directories are still pulled. It fails on a
  conflict with a change of yours, on a hook of the checkout that refuses, on a source that now holds a submodule or is
  larger than 2 GB, and where it would write over a file of yours that git ignores.
  A checkout with changes that are not committed is not pulled at all, and neither is one whose hooks lie in the
  subtree: the pull would run what the source brings.
- **No git filter writes the files a pull brings**, since the source's own attributes would choose it. A file kept with
  Git LFS arrives as its pointer; `git lfs pull` fetches it.

Exit codes: 0 done; 64 an argument is missing; 65 refused, and nothing changed; 70 a directory was not pulled.

### task start

`porelo task start TASK --host LOGIN@HOST --project PROJECT ...`

Starts the task on that host over SSH, detached, its key certified here by your own agent, which is never forwarded. Paths named are the host's; `--set-file`, `--set-env` and `--restarted` are refused. A host your organization lists, by its name or its card's `address`, is reached at the card's address and `ssh_port`, trusting the card's `ssh_host_key` alone: no `trust-host` first, and no known-hosts file of yours counts for it.

The card counts only from a fresh, whole read of the organization, signed by an admin the host lists now; with none, or no key on it, the host is reached as any other. Exit 77 when the host shows another key, naming its admins; 69 when the organization lists the host but cannot be read just now; 65 when it lists two hosts as one, or a card ssh cannot take.

A host it does not list is trusted through `trust-host` or your own ssh.

### Starting a task

#### Short container name

`--short NAME`: records an optional container spelling for the task: `[a-z][a-z0-9-]*`, at most 16 characters,
no underscore and no `porelo-` prefix. It stays fixed with the project's short spelling when the task is created.

#### Project selection

`-p PROJECT`: without it, always `default`, whatever project names the checkout's `origin` and whatever `project.yml` the
checkout holds. A project counts only when it is named.

#### Checkout discovery

With no project named, at a terminal, a checkout with no `porelo.yml` is asked about: what the adapters found, each host
it would open, and anything they could not read, such as a JDK a parent POM sets that is not there yet, which a yes
leaves out. The answer defaults to yes, and to no when a host is named only by the checkout and is in no
[egress set](#shield).

A No keeps nothing and asks again next time. `--yes`, `--no-input`, `--dry-run` or no terminal
say what was found, write nothing and go on in `default`. `-p` and `--host` ask no adapter. No adapter, or nothing
recognized, goes on in `default` and says so.

#### Default-repository tools proposal

In `default`, a repository whose proposal is `UNASKED` (see `DefaultRepositories()` below) is asked about once
at a terminal, before anything is made: whether to propose its tools from its build files, naming where a yes
writes `.porelo.yml` (no by default). A yes writes the tools draft, as `TakeProposal` with `TOOLS` does, and the
start's image reads it, asking for each of its lines; a no writes nothing.

Either is recorded as `ASKED`, and no
start asks again. A repository with nothing to read yet, its checkout gone or, added by its address, its mirror
without a default branch, is neither asked nor named, since no answer could be acted on or recorded; a start once
the mirror has one asks. A repository that cannot be proposed for another reason is named in one line, nothing
recorded, and the start goes on. `--yes` never answers it: with `--yes`, `--no-input`, `--dry-run` or no terminal one line names
`porelo project init` and the start goes on as before.

A start whose checkout the adapters were just asked about
(the question above, or none installed, or nothing recognized), a task brought back, and every other project ask
nothing of it; so does the daemon's `Start`, which says nothing of it either.

#### Repository image settings

A repository's `porelo.yml` is read as [its decision](decisions.md#a-repositorys-image-comes-from-poreloyml-taken-whole-and-its-build-keeps-the-hosts-network)
says.

#### Repository selection

`-r REPOSITORY`: which of the project's repositories to work on (see [names](#completion)).

#### Run rights and place

`--right NAME` (repeatable), `--read-landed TASK` (repeatable) and
`--place URL|own|push:NAME`: the run's parts and place, checked as the daemon's `Start` checks its `rights`,
`readLanded` and `place` ([Running](running.md#the-parts-and-place-of-a-tasks-run)), before anything is
made. Any `--right` replaces the default rights, `push` and `reply`. A task writes at every pull request as the forge
instance's account; no option names another, and `--write-as`, like `--role` and `--reads`, is refused as an unknown
option (64).
`URL` is a pull request's https address, `own` the pull request from the task's own branch, `push:NAME` a gate push,
the task's own by default and another task's waiting one, which names its rights, by its name. `push:NAME@COMMIT`
takes another task's waiting push only while its head is that full commit (40 or 64 lower-case hex digits), and is
refused as `PlaceUnreadable: MovedSinceReview` (exit 69, nothing made) once it has moved: what is started is what
was reviewed.

#### What a task may call of a service

`--grant-tool SERVICE=NAME`, `--grant-pattern SERVICE=REGEX` and `--grant-access SERVICE=read|write`, each repeatable:
what the task may call of a service the project file lists under `signed`, or of an MCP server under `mcp_servers`,
within what its `tools` section releases
([Project file](project-file-details.md#what-a-task-may-call-of-a-service)). A start naming none of them takes all the
file releases; one naming any takes only what it names, and nothing of a service it leaves out. A grant for a service
the file does not list is refused as `StartRuleBroken: serverNotListed (SERVICE)`, one the file does not release as
`StartRuleBroken: toolNotReleased (SERVICE ENTRY)`, such as `ledger tools setEntry`, exit 64 and nothing made. A task
that reads another task's unreviewed work is granted nothing, and naming a grant there is refused as
`foreignWorkLeadsOut`. `--grant-access` is for a service alone and never released for a server under `mcp_servers`.
Resources, prompts and sampling are named through the daemon's `Start` alone.

#### A caller's key

`--caller-key KEY`, like `Start`'s `callerKey`: a key of the starting program's own, kept with the task and given back
by `List`, `Watch` and `porelo task records --json`. It names one task of the project for ever, for as long as the
project's records are kept (`records.kept_days`): a start with a key that a task of the project has or had, running,
ended or removed, makes nothing, says which task holds the key and exits 65 (`Start` answers `CallerKeyUsed`). The
key is claimed before anything is made; a start that made nothing frees it, and so does one whose process died before
it made its task. A start that brings an existing task back by its name keeps that task's key and claims nothing. The
key proves nothing about its caller, and a task's own endpoint cannot give one.

#### A readable name

`Start`'s `display` gives the task a name for a person, such as `Analysis · #728 · demo`: one line of 1 to 100
characters without control characters or line separators. Any other is refused as `InvalidParameter` naming `display`
before anything is made, and none is cut. `List` and `Watch` answer it as `display`, for the start from its first moment and
for the task after it, also after a restart of the daemon or the machine. No call takes it, nothing is derived from it,
and two tasks may have the same. A start that brings an existing task back leaves that task's name as it is, and so does
a caption set with `porelo task label`. `porelo task list` and `porelo task watch` print the name the next command takes;
`porelo task status` adds the readable one as `shown as`, and `--json` carries it as `display`. A task's own endpoint
cannot give one.

#### A key drawn from a stock

`--certified-ahead <purpose>`, like `Start`'s `certifiedAhead`: the start takes the oldest key of exactly this purpose
from the project's stock of keys certified ahead whose release covers the start. That key names the task and leaves the
stock, and the task starts certified, with no ssh agent asked, attended or not, with a workspace or without one; a task
without a workspace signs for a service the project's signed list names. It needs `--caller-key` and takes no task
name, and always creates a new task, never the one this checkout started. The caller key's claim comes first, so a
start refused for it draws nothing.

`Start`'s `certificateMeantToEnd`, given with `certifiedAhead` alone, says that the task's work is meant to end with the
time its key was released for. The task then answers `certificateMeantToEnd` as true while it holds that certificate;
`porelo task certify` gives it an ordinary one, and the answer is false from then on, as it is for every other task;
with `--until` the task is still meant to end, at the end named. It changes no certificate and no right, and a task's
own endpoint cannot give it.

A key's release is signed into its certificate by `porelo task certify --stock`, and is read from there, never from a
file beside it. A start that reads every repository (`--all-repositories`) needs a key released with
`--whole-project`; every other start, with a workspace, `--read-only` or `--no-gate`, needs the repository it is settled
on among the key's `--repository` names, compared exactly by the repository's key in the project file, so a key renamed
later is no longer covered. A `--no-gate` start that names no repository is settled on the project's own. The whole
project never lets a start work on a repository outside the list. A release names no task: the keys of one purpose
are one stock, which every start of a plan draws from, and a later release for a repository that was missing fills
the same stock beside the keys already there.

With keys of the purpose left and none released for the start, it is refused, exits 69 and says
`<repository> is not released for "<purpose>": the keys left are for other repositories. Certify keys for it first.`,
or `Reading the whole project is not released for "<purpose>".` for a start that reads every repository (`Start`
answers `NotReleased`, `reason` `not_released`). With no key of the purpose left, or only keys other starts took
meanwhile, it is refused, exits 69 and waits for you to certify more (`Start` answers `NoCertifiedKey`). Either refusal
makes nothing, reserves no name, spends no key and frees the caller's key. A key certified before releases were signed
in carries none and starts a task in any repository until it ends; a stock takes no new key without a release. A start
refused before its container is made gives its key back; once the container is begun the key is spent. A task's own
endpoint cannot give it. Without the option nothing changes.

#### A conversation of the project

`--conversation NAME`, like `Start`'s `conversation`: the conversation of its project the task is put into. A name is a
lower-case letter followed by at most 47 lower-case letters, digits or hyphens; any other is refused, exit 64, before
anything is made. It is kept with the task through a stop, a restart and a bring-back. A start that brings a task back
without the option keeps the task's own, and one that names another is refused, exit 64. A task's own endpoint cannot
give it.

#### Trying waiting work without an agent

`porelo task start PROJECT --place push:NAME@COMMIT --no-agent` starts a task at another task's waiting push to build
and test that work in the project's own container setup before approving it. Its workspace is the push's head,
frozen and read only; it has the project's image and limits, and, as the task that built the work had them, the
project's egress, repository broker and host services, but no credential. It has no agent, no agent files, no
provider credential, provider proxy or phantom token, no MCP endpoint and no right, so the gate takes no push from it
and nothing it holds reaches the account's vault or daemon. Where the project has a repository broker, it holds the
token in that broker's address, which reads those repositories and nothing else. A shell is attached; run the build or
the tests there
and read their output and exit as they come: Porelo draws no verdict from them. The start is held to the commit
named: when the push moved before its run pinned it, the task is removed again and the start ends with exit 69,
`MovedSinceReview`. `porelo task attach TASK` brings the
shell back, and `porelo task stop TASK` or `porelo task remove TASK` ends it.

`--no-agent` is refused, exit 64 and nothing made, beside `--agent`, `--provider`, `--credential-type`, `--prompt`,
`--model`, `--effort`, `--subagents`, `--max-turns`, `--result`, `--token-hours`, `--end-with-agent`,
`--end-when-settled`, `--credential`,
`--right` and an `--attach` other than `shell`; `--given` stays, for the person who tries it. No agent can
ever be started in such a task: an attach, a prompt or an inbox run that would start one is refused as
`porelo: NoAgent: task NAME was started without an agent; attach a shell`, exit 64. The daemon's `CanStart` takes
`noAgent` too: it then asks for no agent, sign-in or model and checks everything else as the start does.

With `--detach --json`, standard output holds one JSON object once the task stands, `{"task": CONTAINER, "commit": the
frozen head, "mode": "SHELL", "noAgent": true}` (CONTAINER as `porelo task list` shows it, which `porelo task
attach`, `stop` and `remove` take as given), and what the start says goes to standard error; `--json` is refused
without `--detach`, and with `--restarted` or `--dry-run`, which make no task, as wrong use (64).

#### JSON start answer

Every detached start under `--json` answers exactly one object on standard output, and nothing else goes there. A
started task: `task` (the container), `commit` ("" unless frozen at another task's work), `mode`, `noAgent` and
`sidecar` (the path of the task's `sidecar.json`, which the printed `sidecar` line names); a task brought back
answers the same. A refused start: `refused` (the refusal's name), `exit` (the code the command exits with, the
same as without `--json`; an organization's refusal keeps its own code), `detail` (its lines, without the
`porelo: ` prefix; with none of its own, the last block of `porelo:` lines said since the last blank line, at
most 50) and, for `AGENT_REFUSED` of a start that named `--provider`, `provider`; for `COMMAND_FAILED`, an agent's
run that ended otherwise than well while its task stands, `task` names that task. Besides the names a
refusal prints, `MEMORY_SHORT` (75) names a start that no longer fits the person's memory on the host
([hosts](hosts.md#a-start-that-no-longer-fits-a-persons-memory)), and
`TASK_NOT_CHOSEN` (75, a checkout with tasks and none chosen), `HOST_UNREACHABLE` (69),
`HOST_NOT_CERTIFIED` (65), `HOST_KEY_MISMATCH` (77) and `HOST_ANSWER_UNREADABLE` (69) name a start on a host
refused here. On a host (`--host LOGIN@HOST --detach --json`) the host's one object is passed on unchanged with
the host's exit code when the two agree: a started object with exit 0, a refusal object with a non-zero exit equal
to its `exit`. A host that answers anything else, more lines, none, or an object its exit code contradicts, is
`HOST_ANSWER_UNREADABLE`, its `detail` naming the host's exit code, and the host's lines go to standard error.

A refusal is printed by its name: exit code 64 for what was typed (a right or
place of another shape, a pull request for a task without a gate), and for a
broken start rule, as "porelo: StartRuleBroken: <rule> (<detail>)", with "nothing was created";

69 for what is unavailable here (`UnknownForge`,
`NotTheTasksPush` for a task without a gate, `NoPullRequest` when none is open from the task's branch, `PlaceUnreadable` for a forge file
that cannot be read, a forge adapter that is not installed or does not answer, a pull request of no repository of
the project, and a forge token the vault lacks or a vault that is shut), and for a task brought back with other
parts than it recorded (`RightsChanged`).

#### Task selection and name allocation

Without a name, a checkout that already has a task asks at a terminal: "<task> is running. Attach to it instead?"
or "<task> is stopped. Start it again?", Enter or y going into it and n starting a new task; several are named,
running first, and chosen by number. With nobody to ask (no terminal, `--no-input`, `--yes`, `--dry-run`) nothing
starts: each task is named with `porelo task attach <task>` or `porelo task start <task>`, exit 75.

A new task
is named after its repository, or the next free name (`my-first-2`); a repository
named `people`, `person` or `review` gives `work`, and a leading `porelo-` is left out (`porelo-pi` gives `pi`). A name too
long for the container name's 64 characters is cut back to its last whole word that fits. When the repository's own
name is held, a line before the task line says which name and by what: `name my-first is held by the task my-first;
this task is my-first-2` (the holder is "the task NAME", "a container of that name" or "a start reserving it").

The
daemon's `Start` reply carries the same line as `nameNote`, absent when the first name was free or the start named
its task.

#### Session and unattended modes

By default you get the agent's session. `--attach shell` gives a shell, `-P`/`--prompt` runs the
agent unattended. `--detach` returns once the task runs, its image built and its container and helpers up, and
opens no session.

#### Container retention

`--rm` removes the container when you leave. By default it is kept. A start that fails leaves nothing running
either way: a container it made stays stopped for a look, starting it again brings back the helpers it had, and
`porelo task remove` ends it without `--force`. A container of the task's name that the start did not make is left
alone.

#### When a task ends by itself

With `--end-when-settled`, `porelod` stops the task, and removes it when `--rm` stands beside it, once its agent
has ended and nothing of it is left. It looks every few seconds, so it needs no open terminal. In a session the
agent has ended when it returns, though the shell after it is still open. The task is kept while

- a comment or reply of it is undecided, released and not yet sent, being sent, to be sent again later, or
  released and did not arrive, until you decide on it again with `porelo gate decide`;
- a message of it is on its way or held;
- a push of it waits at the gate, or approved work is not at every repository its files come from yet;
- a process of its agent may still run, or somebody opened a session in a task started with `--prompt`;
- any of this, or the record of its start, cannot be read, which `porelod` says in its log.

A task with `--rm` that holds work that never reached the gate is stopped and kept, as `porelo task remove` refuses
it without `--force`. So is one whose agent failed, or whose end nothing tells of, and a run its time limit ended.
A run whose terminal was closed goes on, and how it ends is not told any more: its task is removed. A task somebody
stopped is not removed by itself.

The choice stays with the task: started again, it ends the same way, and a start that asks for another one is
refused (exit 64). It goes neither with `--stop-on-exit` nor `--end-with-agent`, which end the task with its
session, and is refused for a task without an agent (`--attach shell`, `--no-agent`), each with exit 64. When
`porelod` does not answer, the start is refused (exit 69), since nothing would end the task.

#### Declared values

`--set NAME=VALUE`, `--set NAME`, `--set-file FILE` and `--set-env` hand in the
[values the project declares](running.md#values-a-task-is-started-with), checked before anything is made. A value
the project cannot take exits 64, as an unknown `-r` does, whichever of the two is found first.

#### Forge branch

`--branch NAME` names the task's branch at the forge outright, instead of the one the project's
[`branch` block](project-file.md#branch) makes; it must match its pattern too. The start shows the branch, and
`task status` keeps showing it as `forge`.

#### Reading all repositories

`--all-repositories` gives the task every repository of the project, its own among them, to read: each at its main
as this machine takes it (from the host's forge, from central, or your own mirror; an offline project's from its
mirror alone), under `/workspace/<repository>/`, read only and without `.git`. Nothing your project's tasks pushed
for review is in it.

The task has no gate and pushes nothing. Its end, whatever it holds, asks nothing about work:
without `--rm` it is stopped and kept, with its result, until `task remove`; with `--rm` it is removed. A
repository that cannot be read is named and left out, also where its host does not answer within
[30 seconds](limits.md) and this machine keeps an older copy. When none can be read, the start is refused
(exit 69), unless every one with an address was left out because its host did not answer: then the task starts
without them, as it does without a network.

It takes no
`-r`, `--branch`, `--from`, `--no-gate` or `--upstream` (exit 64). Unnamed, the task is called `all`. A prompt run
ends it the same way, and leaving its session stops and keeps it when you went back into it with `task start all`
or `task attach all`. It comes back only as it was made: `--all-repositories` for a task on one
repository, and `-r` or `--no-gate` for one that reads them all, are refused (exit 64).

An agent's setup file meant
for the workspace is not written, and the start says so.

#### Reading one repository

`--read-only` gives the task the repository `-r` names to read instead of to work on: its main as this machine takes
it, under `/workspace/<repository>/`, read only and without `.git`, with that repository's own agent, image and
egress. No gate, nothing pushed, and its end asks nothing about work, as with `--all-repositories`. It takes no
`--all-repositories`, `--branch`, `--from`, `--no-gate` or `--upstream` (exit 64), and comes back only as it was
made. See [a task that only reads](running.md#a-task-that-only-reads-and-files-it-is-given).

#### Making one task online

`--online` makes this one task of `default` online: every push goes on to the central forge at once, with no approval,
and its review comments are sent as it writes them. That forge is the `central` the checkout's own `.porelo.yml` or
`porelo.yml` names, else the checkout's `origin`; the start prints the address before it makes anything, and
`CanStart` answers it as `target`. Without the option the task is `guarded`, whatever ran in that checkout before.
`porelo task status` and `porelo task list` show the class each task was started with.

The branch its work goes to:

- **From a checkout on a feature branch:** that branch. The checkout must have pushed what it holds there.
- **From a checkout on the repository's default branch, or on none:** `porelo/<task>` at the forge. The same holds
  where the default branch cannot be told, as in a checkout made by `git init` and `git remote add`: run `git fetch`
  there once, or name the branch with `--branch`.
- **With `--branch`:** the branch named, the default branch included.

A branch the forge holds already is gone on from, and the work only fast-forwards it. No pull request is opened. A
guarded task from the same checkout comes back into it as `porelo/<task>`, whichever branch it is on.

It is refused before anything is made (exit 64, reason `online_refused`; `CanStart` answers `ONLINE_REFUSED`):

- in a project other than `default`, whose file says its class;
- where the checkout has neither a `central` nor an `origin`;
- where a file of the repository names a `security_class`, which refuses a guarded start too;
- beside `--no-gate`, `--read-only`, `--all-repositories`, `--upstream` or `--source`;
- for a task that is there already, which keeps its class;
- on a host with a forge of its own, for a repository there.

Two things of your own are asked for next, in this order, also before anything is made. Each refusal names the one
command to run, after which the same start goes on:

| What is missing | Exit and reason | `CanStart` answers |
|---|---|---|
| An Ed25519 key in your SSH agent. A key of another kind does not count, since only an Ed25519 key certifies the task's own. On a host your own computer certifies instead. | 65, `certification_refused` | `SIGNING_KEY_MISSING`, the command in `addKeyCommand` |
| A stored credential that pushes to the forge, for an address over `https`. Over `ssh` the key in your agent pushes, and a repository in a folder of this machine needs neither. | 69, `credential_refused` | `FORGE_CREDENTIAL_MISSING`, need `PUSH`, in `missingForgeCredential` |

A start at a pull request, guarded or online, is refused in the same way when no stored credential reads reviews at its
forge (need `REVIEW`), or when the task may open, answer or resolve threads there and none allows that. A guarded start
at no pull request asks for none. Only this machine's records are read, so a credential the forge no longer takes is
said later, by the forge.

Beside a pull request to go on in, `Start` answers `wrong_use` and `CanStart` `PULL_REQUEST_REFUSED`. A task cannot
start another one online.

#### Files supplied at start

`--given <name>=<file>`, repeatable, gives the task the UTF-8 text of `<file>` to read at `/run/porelo/given/<name>`,
read only: at most 16 files, each at most 1 MiB, named as a result file is, and refused otherwise before anything
is made (exit 64). A task brought back keeps its files and refuses `--given`; `--host` takes none.

Each file passes the message filter before anything is made, as outside text. `--no-screen-given` skips it, and
`--screen-given` is the default. A file the filter withholds stops the start with exit code 65, reason
`given_withheld`, and a file it cannot judge, because it cannot run or be reached, with exit code 69, reason
`given_unscreened`; the line names the file alone, never what it holds. Over the daemon, Start's `screenGiven`
says the same, and a stopped start carries `givenRefused`.

#### Sources of the checkout

A guarded start in a local checkout asks no source: its approved work comes back into the checkout, and the person
pushes each directory on. For any other start, a repository whose branch holds directories added with
`git subtree add --squash` has them asked before anything is made. Each gets a `source` line. If one cannot take part, the start exits 65, reason `sources_refused`, with one line
for each that says why; an address nobody confirmed is confirmed with `porelo task subtree-source keep`. Over the
daemon, `CanStart` answers every check as `sources`, and Start's refusal is `SourcesRefused`. `porelo task status --json`
and `List` show each source's address, branch and last release as `sources`.

Where a confirmed source has newer commits than the checkout a new task starts from, the start names it and asks at a
terminal, once, whether to [pull](#task-subtrees) it first. Only a typed yes pulls, never `--yes`; after any other
answer the task starts from the checkout as it is. A pull that fails ends the start with exit 65, reason
`sources_refused`; the directories pulled before it stay pulled. Without a terminal or with `--no-input` the start names
the command and goes on. Where the repository's source is an upstream elsewhere, the task starts from what is there, so
the start does not ask and says to pull and push first. A start with `--from`, one of an offline project and one that
brings a task back say nothing of it.

#### A new checkout of several repositories

`--source <address>[@<branch>][=<directory>]`, repeatable, with `--checkout [<folder>/]<name>` makes one checkout of
the repositories named and starts the task in it. With `-p PROJECT` a source may be a repository's name in that
project. Without a branch it is the repository's default branch, and without a directory its own name. Without a folder
the checkout goes to the account's [`checkouts.dir`](configuration.md#what-each-setting-controls); a folder named has to
be there. The project is `default` unless `-p` names another, and the task is named after the checkout. An address with
a port and no `.git`, whose part behind the at sign reads as a host, is refused, since it may hold a password: end it
with `.git`, or name the branch in the window.

Every source is asked before anything is made; naming it is your confirmation of its address. A start that fails and
keeps no task removes the checkout again, unless a task may work on it, a push waits at its gate, somebody worked in
it or that cannot be read: then it stays with its name, and the start says why. A checkout that cannot be made exits
64, reason `checkout_refused`. The two options take no `-r`, `--upstream`, `--all-repositories`, `--read-only`,
`--no-gate` or `--from` (exit 64), and a task that is there already refuses them.

The checkout is no repository anybody else follows. An approval sends each changed directory to its source and the
checkout itself nowhere, and names the changed files that lie in no source's directory, which no repository gets.

#### Result file selection

`--result NAME` names the one file the task hands back: its agent writes it into `/run/porelo/result/`, and the
host takes it at the task's end and whenever `Result` is called with `now`, and keeps the newest, at most 1 MiB of
UTF-8 text, until the next start of the task; the file taken at `Done` is final.
A name with a directory part, `.`, `..`, a control character or more than 255 bytes is refused (exit 64), and so
is another name for a task brought back. See [a file the task hands back](running.md#a-file-the-task-hands-back).

#### Mounting a directory of the host

`--host-directory DIR` mounts a directory of the host the task runs on into a new task at `/porelo/exchange`, so that
you and the task exchange files in it directly. `DIR` is an absolute path; with `--host` it is a path on that host.
This is potentially insecure, so at a terminal `start` first shows a reminder and asks, with no as the default. It
names the host and the directory and says:

- The task can read, change and delete everything in it.
- A program the task leaves there, a git hook for instance, runs as you when you use it.
- Porelo changes the directory's access list so that you and the task can both work there; its owner stays the same.

`--accept-reminder` accepts it without the question. Without a terminal, or with `--no-input` or `--dry-run`, a start
that lacks it is refused (exit 64) and makes nothing; `--yes` never accepts it. The option goes with a new task only:
for a task that is there already it is refused (exit 64), and starting that task again without it asks nothing.

`porelo task status` has the line `directory`: the directory with its place and when the reminder was accepted, that
there is none, or that it cannot say. Under `--json` that is `hostDirectory`: an object with `path`, `place` and
`accepted`, one with an empty `path` for a task that has none, and no such field where it cannot be told.

#### Starting a running task

**A running task is gone into**, as `attach` does: at a terminal, `start` on it starts its agent again where the
session is gone, continuing its conversation. An option that takes effect only when a task is created or brought
up (`--prompt`, `--model`, `--agent`, `--attach`, `--rm` and the like) is refused, naming each, since it would be
dropped: stop the task first. Without a terminal, with `--no-input` or with `--detach`, `start` says the task is
running and exits 65, so a script never ends up in a session.

While a run of the task still works, going in starts no second agent: the person gets a shell of their own, and the
next attach after the run's end starts the agent again. The same holds while
[the last run's file could not be saved](running-details.md#a-result-that-could-not-be-saved).

#### Restarting an ended agent run

**A task that is up but whose agent's run has ended is not running**: given `--prompt`, `start` runs its agent
again in it, continuing its session, as for a stopped task, at a terminal too. Given none, a start at a terminal
goes into it, as into a running task; a start that does not go in (no terminal, `--no-input` or `--detach`) runs
an unattended task with Porelo's line to read what waits in its inbox, as a detached start of a stopped one does,
and refuses any other task with 65, telling it the run has ended.

Before it runs the agent, the start checks the model credential that serves the task: one that is missing or has
[ended and cannot be renewed](credentials-details.md#waiting-for-sign-in-at-start) refuses it with 69, a locked vault
as for a stopped task, and the task stays as it was.

Its run counts as ended as soon as no waiter of the run lives, no agent process runs in the container, and its log
names its end or Porelo recorded one, at its time limit for instance; what cannot be read counts as running. `task
list` says `ended` later, once the log has been still for 10 seconds. While a start is under way, a second start of the
task is refused until the first one's run has begun.

#### Missing credentials and agent selection

**What is missing is offered, not only named.** At a terminal a start asks what it would otherwise tell you
to type: at a host this machine never met, it shows the keys the host offers and asks whether to trust its
key (no by default, compare it with what the host's owner publishes).

Before anything is made, the start
reads the repository's upstream with the credential the gate will use. If the host refuses it, has no such
repository or cannot be reached, the start says which, with the command that fixes it, and makes nothing. Where
nothing is stored for a refused ssh host, it asks for the path of a key to store, and reads the upstream again.

With a mirror already there, it says why and starts from what the mirror holds. A credential the agent lacks is
offered the same way: the command the refusal would name - `vault authorize`, `vault login` or `vault put`,
which asks a key without echo - runs on this terminal, and the start goes on once the credential is there.

A
start with nothing stored for its agent says that the credential is missing, and never names a stored kind that
is not there; a kind asked for with `--credential-type` that the agent's provider cannot use is refused before
the start, in words that do not say "stored".
Without `--agent`, the start takes the agent the project file names for the repository
(`repositories.<repository>.agent`) and says so in its plan; one that is not installed refuses the start.

With
neither, it asks each installed agent what it finds of itself and takes the one found signed in, with the provider
it is signed in to, and names the choice and where it was found. Signed in to several, it takes the first the agent
names.

However the agent was chosen, the start uses its default provider when the vault holds that credential, otherwise
another provider the agent can use whose credential the vault holds: of several, the first the agent finds itself signed
in to, else the first by name. A credential of a kind the broker cannot carry to its provider does not count.
`--provider` always wins: a start that names one is refused when its credential is missing, never given another.

An agent whose provider's credential the vault holds is signed in through the Porelo-Vault to that provider, whatever
it found of itself, and the start says so; with the vault shut it cannot say. An agent that cannot say is never read as not signed in.
Otherwise, with several installed, it lists them, those found signed in first, and asks which, by number; without a terminal it asks for `--agent` as before.

An agent found with an API key
the vault lacks is offered `vault import`, or named it without a terminal; one found with a subscription sign-in is
offered the sign-in for Porelo. A task's commits are authored by the name its agent goes by, `Agent <nickname>` or
`Agent <repository>`, at `agent@localhost`. Without `-r`, it lists the repositories the project works in and asks which,
before the task is named after it. `--no-input` asks nothing and refuses as without a terminal; `--yes`
takes a harmless remedy without asking and never a trust decision.

#### Restart after reboot

After a reboot, `task list` shows which tasks went down and `porelo task start --restarted` brings
them all back. Nothing comes back by itself. A task started with a prompt and left to run is not among
them: it stays stopped, listed as interrupted by the restart, with its session kept, and its next
`porelo task start` with a prompt continues the conversation. The first start after a reboot needs
the vault open, even for a task with no credential of its own, because the task's gate token is kept
there; at a terminal it asks for the passphrase.

#### Conversation continuation

A task whose agent names its sessions continues the conversation it was having, after a stop or a
reboot alike, and the start says whether it continued or began fresh. An agent that names no
session, or a continuation that failed, begins fresh and says so; nothing runs twice unasked. The
model a task was started with, named by `--model` or settled from the
[files](project-file.md#the-default-model), is kept for `task attach` and later starts, and starting a stopped
task with another `--model` is refused, naming what it was started with.

So is its
[`--subagents`](project-file.md#limits) number: a continuation hands its agent the number the task was
started with, takes `--subagents` with that number and refuses another with exit code 64. Its `--effort` too:
a continuation hands its agent the effort the task was started with, takes `--effort` with that value and
refuses another with exit code 64.

### Model and effort selection

Omit `--model` to take the [default from the files](project-file.md#the-default-model).

`--effort VALUE` starts the agent with a reasoning effort, one of the values its definition lists, in the agent's
own words: `porelo agents --verbose` says them under `efforts`, and the daemon's `Agents` answers them as
`efforts`. Porelo adds the arguments the definition declares (for one agent `--effort high`, for another
`-c model_reasoning_effort=high`), attended and unattended alike.

An agent takes `--model` only where its definition declares a flag for it: `porelo agents --verbose` shows it under
`headless.modelFlag`, and the daemon's `Agents` answers it as `modelFlag`, absent for an agent that takes no model, whose
start with a model is refused.

Without it nothing is passed and the agent runs
on its own; no word such as "default" stands for that. A value the agent does not list, or any for an agent that
lists none, is refused with exit code 64 before anything is made, a dry run included, naming the values it takes;
the daemon's `CanStart` answers it as `EFFORT_REFUSED`.

The task's row and its record say the effort it was
started with.
A daemon client likewise omits `Start.model` when the person has not chosen a model; sending the
default explicitly records it as a choice from the start. A project's default is recorded as
`modelFrom: project`, a repository's as `repository`, and the agent's own default as `agent`.

### Recorded repository settings

A stopped task keeps its recorded repository settings. When those settings have changed, a start
says that it keeps the settings it held before and that a new task takes the changed ones, only if
an earlier start recorded a settings hash. The record survives a stop and a reboot. A first start,
or an older task with no recorded hash, makes no claim about earlier settings.
If the current repository settings cannot be compared, the start says so and resumes with its
recorded settings.

### Start progress and credential waits

A start names each step as it takes it. The CLI adds `step`, `waiting` and `failed` lines to its
usual output; a failure includes the dependency's last error line when available. With `more` and
`steps: true`, the daemon streams the same steps; streamed calls without `steps` receive lines only.
A nonstreamed final reply returns every step as `steps`.
The account's journal keeps [how long each step took](running-details.md#where-a-start-spends-its-time).

For a new task, `phase` appears from its container on; the conversation's wait comes before it and
is in `Start`'s stream only.
A waiting phase includes ` - waiting on <waitingOn>` after the step's text, and the phase clears
when the start ends.
Typed error replies (`ContainerNameTaken`, `EarlierWorkWaits`, `UpstreamUnreadable`, `SignInNeeded`, `VaultLocked`) carry no `steps`.
A start that ends without a task, or without bringing back the task it named, says why in its final reply's
`reason`: one word, such as `wrong_use` (64) or `vault_needed` (77), each with one exit code, which the comment of
the daemon's `Start` lists; `organization_refused` comes with the organization's own code. It names the cause, `action`
names what an interface may offer, and the typed errors stay. A client shows a word it does not know as it is.
A start reserves its actual container name before making task files, helpers or secrets. `ContainerNameTaken`
answers exit 64 on the CLI: choose another task name.

It names the owning project and task when their
records prove them; otherwise it reports occupied or unrecognized state, and `blocking` names the path in the
account's state that holds the name: a task state path left there, or a transport record whose layout Porelo does not
recognize, such as an older layout's `transport/<scheme>/addresses/<project>.json`. The refusal names it
too: a task state path says `container <name> is held by <path>, which no task of this account owns; remove it or
choose another task name`; transport state Porelo does not recognize, which keeps every task name taken until it is
removed, says `..., which Porelo does not recognize; 'porelo doctor' says how to clear it`; a path that cannot be
read says `..., which Porelo cannot read; 'porelo doctor' says what to check`. A transport record over 1 MiB is not
read and counts as unrecognized. A control or format character in the path is shown as `?`.
A failed start keeps its original
attempt for a retry. Prune keeps that attempt's state, mail and secrets until an explicit task removal.
For a start that needs its agent's model credential, `SignInNeeded` names the agent and any running sign-in;
`VaultLocked` asks for unlocking instead. `waitForSignIn: true` waits on that agent's running sign-in for at most
30 minutes and re-checks the exact credential needed by the selected provider.

A different credential stored by
the sign-in does not let the start proceed. Other missing credentials never cause this wait. The refusals happen
before hooks, credential extraction, an upstream probe, a purchase or a container, including on resume and where the
agent runs again in a task that is up.
A task's MCP start cannot request the wait.

| Step | What it does |
|---|---|
| `SOURCE` | Reading the project and its source |
| `CHECKS` | Checking the machine, the egress and the upstream |
| `CREDENTIALS` | Opening the vault and the task's credentials |
| `WORKSPACE` | Bringing the gate's mirror up to its upstream, when a gate is enabled |
| `CONVERSATION` | Joining the conversation the start names |
| `IMAGE` | Preparing and building the task's image |
| `CONTAINER` | Creating and starting the container |
| `HELPERS` | Starting the task's gate, credential proxy and helpers |
| `AGENT` | Running the agent, when a prompt is given |

HELPERS ends DONE even when a helper printed a warning; the warning remains in the lines.
A helper that ends before it has come up fails HELPERS at once, and one that still runs is waited for up to 120
seconds, times `limits.machines`. The message says which of the two it was, the start exits 70 and leaves nothing of
the task running. A resume waits for its helpers the same way; when they do not all come up it stops the task again,
says how many came up and exits 70; when it cannot stop it, it names what may still run. A task started before its
helpers carried its process's start resumes only after a fresh start.

The 120 seconds hold for a start and a resume alone. A change of a running task's clearance and `porelo task port` wait
up to 20 seconds, times `limits.machines`; for a task under gVisor the port waits that long for the one command that
shows the task can carry connections, and looks four times a second whether the task still runs. The task's forwarder
has 10 seconds to listen once it was started, and each call into the container for it has 20 seconds of its own, both
times `limits.machines`.

| State | What it says |
|---|---|
| `STARTED` | The step began; the CLI prints `step` and its text |
| `WAITING` | An outside dependency is being called; the CLI prints `waiting` and its name |
| `DONE` | The step completed; the CLI adds no line |
| `FAILED` | The step failed; the CLI prints `failed`, its text and its cause |

### Removing a task

**`task remove`** refuses when the task is running (`stop` it first, or `--force`), holds commits
that never reached the gate (`--rescue` pushes them to the gate, `--force` discards them), or its
contents are unknown. A task never removes itself when it ends. At a terminal it offers instead: to stop a
running task first; to push the work it holds to the gate, discard it, or keep the task; to start a stopped task
so its work can be pushed; and to discard unseen what nobody recorded - no by default, and never with `--yes`,
which otherwise stops or starts the task as removing it needs. `--no-input` asks nothing.

A start refused before it joined its conversation - for a secret in its tree or for a credential - leaves
no unfinished start. One that stopped later, before its container was made, leaves an unfinished start, which `project clear` and `project remove` refuse for, naming `porelo task remove <container>`; `task remove` takes it by that name or by the task's own name, and
a task name whose unfinished starts are in several projects is refused, exit 64, listing them. With `--force`, `project
clear` and `project remove` finish a start whose container was made and is gone, as `task list` finds it, the way `task
remove` does, and list its retired claim as `CLAIM`; the refusal without `--force` says so. A reserved or live start
still refuses them, with `--force` too.

A task whose container was removed outside Porelo, by `podman rm` or by a forced removal of its image, keeps its name
taken: `task list` names it under the list, a start of its name is refused naming `porelo task remove <container>`, and
`task remove` takes it by either name and clears its record; work the record says it held refuses without `--force`.

A container another program made since under that name is not taken for the task and is left alone.

### Terminal remedies

**Elsewhere, what a refusal would send you to type is asked at a terminal**, by the same rules: `prune` and `clear`
list what would go and then ask whether to remove it, no by default, where they said to run them again with `--yes`;
`gate approve` onto a `porelo/<task>` that holds earlier work this gate did not put there offers the next free one (`-2`, `-3` …);
`project remove` offers to stop the project's running tasks, and to destroy unreviewed work only on an explicit yes
after naming it.

Each takes `--no-input`; without a terminal each refuses as before. A start refused because earlier
work of its name waits at the gate offers the next free name (`NAME-2` …), and one with no agent to run, or no gate for
the agent to hand work back through, offers a shell in the task instead; on a yes the start goes on that way.

Where an option names one of several - the provider for an agent that names no default, the agent for
`vault authorize` when several sign in, the project for `shield egress`, `talk pass` and `talk hold` - a terminal is
shown them by number and asked for one, instead of being sent back to add the option.

A task started before the machine restarted cannot come back; `task attach` on it offers to copy
its workspace to `./recovered` (`recovered-2` … where that is taken), and then to remove the task, no by default.
Where clearing stops, `clear` offers to stop the tasks that run with a token from the vault, and then to clear what
only `--force` clears, naming it, no by default; `vault remove` of a token only its service can revoke offers to forget
it here all the same, no by default; `credentials forget` offers to remove the secret it leaves in the vault.

A missing secret is asked and stored where a refusal named `porelo vault put`: `credentials check` asks an ssh key's
path, or has `vault put` ask a token without echo, then checks again; `vault login` of an agent with no login of its
own, and `vault authorize` of a provider reached with a key, store the key with `vault put` at once.

`gate protect` in a repository whose pre-push hook is somebody else's offers to append the check to it, no by default;
`--remove` then takes out only those lines. `gate restore` where a mirror is already offers to move it aside under a
dated name, never over another, and restores.

Without asking: `vault lock` and `vault passphrase` ask a keyring that did not answer again, three times, before they
say so; and at a terminal, a passphrase kept in the keyring that no longer opens the vault is dropped and asked again.

### Logs

**`task logs`** shows the files of the gate, credential broker, package repository broker, resolver, proxy, container
server and clearance watcher, and in `task.log` what an unattended agent printed. `porelo task logs TASK task.log
--follow` shows that at a terminal while the agent runs, in the agent's own words, or as it came where the agent does
not answer; a line of more than 4 MiB is left out and named. Into a pipe or a file the log goes as it came. What a
program in the task prints stays as it prints it (for example, a build tool printing a package repository address with
its task token); Porelo itself writes that token in no line, and the token is worth nothing outside this account and
nothing after the task ends. `resolver.log` and `proxy.log` are the names the task asked for and connected to, each
with `allowed` or `refused`. `events.jsonl` is what the firewall blocked: look there when a task starts and then does
nothing. The logs **do not survive a restart**: `--zip` keeps them, with what `task status`, `task files` and `talk
log` say about the task, in `porelo-logs-<task>-<UTC time>.zip` here or in the file you name.

A start that fails because one of these helpers did not come up prints the end of its log, at most 20 lines, the last
one first, since the task and its logs may be gone then; so does one whose workspace could not be prepared or moved to its
commit. Vault values, known token shapes, passwords in addresses and `Authorization:` headers show as `***`. While the
vault is shut, a log that may hold a credential is not shown: open the vault and start again. The resolver, the proxy, what
holds the ports and the clearance watcher are given no credential, so their lines are shown then too, masked by shape alone.

The archive is readable by you only, never overwrites a file, and `sha256sum -c SHA256SUMS` checks it. What the agent
itself printed goes in only with `--with-agent-output`. Unpushed work is only known while the task runs, or from the note `task stop` leaves.

### Status and activity

**`task status`** says what was recorded when the task was created: its agent and provider, its mode
(`shell`, `agent` or `unattended`, kept when a stopped task is brought back), the branch its work goes
to, and for an unattended task the prompt it was given, kept after it has finished. `state` is `done`
for declared completion while stopped or idle, and otherwise the container runtime's own words;
`activity` says what the work is doing:

| Activity | Meaning |
|---|---|
| `done` | the task declared completion through its own MCP socket and is stopped or idle; it waits on nobody |
| `working` | producing output; for an attached agent that declares its rest, its screen shows it not at rest |
| `idle` | up, producing nothing, and not waiting for anybody as far as anything can tell |
| `at rest` | attached, and its agent's screen shows it at its prompt waiting for its next turn, by the agent's own `at_rest`, on two looks 1.5 s apart |
| `waiting` | waiting for a person, said by whatever asked (a clearance prompt, say); `waiting` names what about |
| `ended` | up, and its agent's run has ended: nothing more will happen in it on its own |
| `dead` | the container is not up |
| `unknown` | nothing on this side can see what it does, such as an attached agent that declares no `at_rest`, or whose screen shows a question to a person |

`at rest` and `working` of an attached agent are read by the same rule the wake types by: only for an agent that
declares both `at_rest` and the questions its screen shows, never while a question to a person is open, and rest
only when two looks at its screen at least 1.5 s apart both show it. `task status` and `task list` look a second
time themselves; the daemon's `Watch` takes its next read of the screen as the second look. `task list` shows the
same activity in its `ACTIVITY` column.

**While `porelod` runs, it writes each change to the account's journal**, whether or not anybody looks at the task,
beside the lines of [where a start spends its time](running-details.md#where-a-start-spends-its-time), which says how
to read them:

```
2026-01-02T03:04:05.060Z porelod[4711] event=agent-activity task=porelo-shop_fix-login at rest
2026-01-02T03:04:09.112Z porelod[4711] event=agent-question task=porelo-shop_fix-login waiting
2026-01-02T03:05:31.480Z porelod[4711] event=agent-question task=porelo-shop_fix-login over
```

- **`agent-activity`** says the activity from the table, in its words, once when it changes. A task that is removed
  writes `dead`, unless its last line said `dead` or `done`.
- **`agent-question`** says `waiting` when the screen of an attached agent begins to show a question the agent
  declares, and `over` when the screen no longer shows one, or the task or its agent's run ended. `over` does not say
  that somebody answered. An unattended run, a shell and an agent that declares no questions write none; what else a
  task waits for, such as a clearance prompt or a push at the gate, is in its activity `waiting`.
- **A line comes later than the change it tells.** `porelod` looks every 3 seconds, and rest needs two looks, so
  `at rest` comes up to about 6 seconds late, and `idle` only after 60 quiet seconds. How an unattended run ended is
  asked at most once a minute for each task, so its `ended` can come about a minute late. An attended session is asked
  for the journal at most once a minute too, so its `ended`, and the line after it once its agent was started again by
  hand, come up to about a minute late, and later where the session does not answer in time. An end that `porelod`
  learned meanwhile for a listing or an open watch is written at its next look. A question that comes and goes between
  two looks is not written. A screen that cannot be read for one look changes nothing. Where a task does not write its
  screen to the host, as after its writer ended, `porelod` captures it at most once a minute, and its lines come that
  much later. When the container runtime does not answer, a task's start or end is written once it does.
- **After a restart, `porelod` writes the activity of each task that is up once more**, and `waiting` where its agent
  asks. What changed while it did not run is not written, and its own end writes no `over`.
- **No line holds** the question, the screen, the prompt or a last message.

`last call` says when the latest request the broker carried to the provider began, and `not known` where none
did. Only a credential the broker holds passes it: an agent that keeps its own login in the task, or a key the
task holds itself, reaches the provider without it and leaves nothing here. A request is written down when its
answer ends, so a long stream shows only once it has finished; counting tokens and listing models are not
requests here.

Where the project's MCP endpoint allows `Done`, a task calls
`Done(task: CONTAINER, outcome: DONE|BLOCKED, why: REASON)` for itself only. Omitting `outcome`
declares DONE as before; omitting `why` for DONE stores `""`. BLOCKED requires a non-blank reason.
The reason is at most 1024 UTF-8 bytes, one line with no control characters; an invalid reason is
refused, never trimmed or cut.

A call over the person's socket, or naming another task, is `NotItsOwn`.
The daemon keeps the outcome, reason and time in the host's private durable task record, outside the
mailbox mount. A stop or reboot keeps it; a later start clears it. Only a declared DONE gives stopped
or idle work activity `done`; BLOCKED leaves activity as observed.

If the task produces output again,
its activity is `working` until it is idle again, with the declaration kept. `ended` keeps its existing
meaning. Completion adds no waiting reason and does not stop the container: `running` still answers
whether the container is up. `task list`, `task status` (including `--json`) and the daemon's `List`
and `Watch` carry the same state.

### Starts under way

A start is listed from the moment its arguments are accepted, before its container exists, whichever process of the
account makes it: a terminal, the window or another program. A dry run is no start, and a start on another host is
listed there.

A start whose task has no name yet reads `A new task` until it has one. `task list` shows it as `Starting`, or `Starting 3 of 12` while its repositories are fetched, and one that failed as
`Not started`. A line under the list names the step, with the time a start probably still takes where earlier ones of
its project were measured, or the cause of a failure. `task list --json` and the daemon's
`List` and `Watch` carry them as `starts`. `Watch` sends a change of one start at most once a second; its beginning,
its failure and its end are sent at once.

- **A start goes from the list when its task is up.** A task that fails later is a failed task, not a failed start.
- **A failed start stays for 24 hours**, or until the next start of the same project and task, or of the same project
  and the caller's own key. One whose process ended without a word counts as failed.
- **`StopStart` with a start's `id` ends it**, and its process takes away what it made; a task that was being brought
  back is stopped and keeps its work. It answers `STOPPED`, `ALREADY_OVER`, or `NOT_STOPPED` with why. The start's own
  caller is told the reason `start_stopped` with exit code 70.
- **Only the person's account sees and ends them.** A task's endpoint is told no start and is never offered
  `StopStart`.
- **The records hold no secret**: values of the open vault, what has the shape of a token or key, and the user in an
  address are masked. They lie in `starts` in Porelo's state directory, readable by the account alone.

### Completion outcomes

Each row of the daemon's `List` and `Watch` answers the work's outcome as `ended`, with `outcome`,
`why` and `at`: the task's declaration first, else FAILED with `agentEnded.error` and `agentEnded.at`
when its run ended unfinished, else absent. A finished run alone declares no completion. An old
`done` mark reads as DONE with `why` `""` and the mark's modification time. The reason reaches only
the task's reader, never another agent's prompt; task endpoints without Logs or Tail receive no
`ended` in `List` or `Watch`. This data field is separate from the CLI's `ended` line about the agent's run.

### Result files

A task started with `--result` carries `result`, with `name`, `state` and `bytes`, on its row of `List` and `Watch`
and in `agentEnded`, once the host took the file. The daemon's `Result(task)` answers the same three and, when
`state` is `handed`, `content`, the file's text, from this machine's files alone: also after the container is
gone and the task removed, until the next start of its name, with `takenAt`, when that text was taken. Before
anything was taken it answers `missing`. `Result(task, now: true)` takes the newest file from the task's box
first, while it runs or after it ended, as long as its box is there; when that take finds no usable file while an
earlier one is answered, `found` says what it found (`missing`, `too-large` or `unreadable`). A task started
without `--result` answers `NoResultNamed`, a name no task holds `NoSuchTask`.

### JSON task status

`runtime` is `standard` or `gvisor`, and `lacks` lists the protections the task does not have, in the words of
[what the daemon offers](running.md#what-the-daemon-offers), as its last start recorded them. An empty list says it
lacks none; each is left out when nothing recorded it. `weaker` is always there: see
[a task with less protection](#a-task-with-less-protection). The printed status names all three, `lacks nothing` for
an empty list and `runtime unknown` where nothing recorded it; the `weaker` line says why, and stands only for a task
that is weaker.

`task status --json` adds, after `name`, `state`, `running`, `project`, `repository` and `parameters` in that
order, `task` for the short name, `container` for the full container name, and `model`, `modelLabel` and
`modelFrom` from the task's saved profile. `name` keeps its full container name for existing readers. A task on its
agent's default has null `model` and `modelLabel` and `agent` for `modelFrom`; a missing profile leaves all three
null.

A task started with `--result` adds `result`, what was taken of its file as the daemon's `List` says it: `name`,
`state` and `bytes`, without the content, which `Result` answers. An absent task's answer leaves these fields
out, as before.

After those, and after `afterRestart`, `afterRestartWhy`, `endedAt` and `resumedAt`, a task's answer carries every
field of the daemon's Task row that `task list --json` gives under `tasks`, under the same name and with the same
value; the row's `name` (the container, which `container` says) and `short` (which `task` says) are left out. Of
the fields status said before, `model`, `modelLabel`, `modelFrom`, `project` and `repository` stay null where the
row says "" for a task with none. Among
them are what the printed page shows:

| Field | Type | Present | Printed line |
|---|---|---|---|
| `activity` | enum name: `DONE`, `DEAD`, `WAITING`, `WORKING`, `IDLE`, `AT_REST`, `ENDED`, `UNKNOWN` | always | `activity`, in lower case |
| `screen` | enum name: `WAITING`, `NOT_WAITING`, `UNDECLARED`, `UNSEEN`, ... | always | `screen` |
| `screenWaitingFor` | string, "" when none | always | what it waits for |
| `screenUnproven` | boolean | always | |
| `lastMessage` | string, "" when none | always | `last said` |
| `session` | string, "" when none | always | `session` |
| `sessionContinued` | boolean | always | the start's `session   continuing <id>` |
| `agentEnded` | object: `at`, `finished`, `error`, `source`, `status`, `unpushed`, `answer`, and `result` when there is one | once a run ended | how the agent's run ended |
| `helpersEnded` | list of objects: `name`, `endedBy` | once memory ended a helper that does not run again | `helper`, or `mcp` for the MCP endpoint; see [A helper ended for memory](running-details.md#a-helper-ended-for-memory) |
| `securityClass` | string, "" when none | always | `class` |
| `branch`, `forgeBranch` | string, "" when none | always | `branch`, `forge` |

`sessionContinued` is true when the task's last start, an unattended run's or an attached one's, continued a
recorded session, and false for a fresh one or an agent that names no session. `ended`, `result`, `effort`,
`helpersEnded` and `buildsCredential` are present only where there is one. JSON escapes control characters;
`lastMessage` and `prompt` are the agent's and the person's own text, unshortened.

### Token usage

`task status` also reads provider-reported token usage, summed by answering model, agent, local day
and local hour. Each of input, cache read, cache write, output and reasoning has its reported total
and the number of requests with a missing count. A request is missing a kind only where its format
reports that kind and the reply left it out (a cut stream, a failed request): Messages report no
reasoning, and Responses, Chat Completions and Gemini no cache write, so a task whose every request
answered in full has none missing.

A line of a format Porelo does not know misses every kind it left out.
A total nobody reported is unknown, never zero. Output includes reasoning in every format, so a task's
tokens are input + cache read + cache write + output, never output plus reasoning.
Hours include their UTC offset. `--json` adds, where a record exists, the same structured `usage` value returned by the daemon's
`Usage(task)` method: `state` (`available`, `absent` or `unreadable`), `totals`, `models`, `agents`,
`days` and `hours`.

Each group has `name` and `totals`; totals have `requests` and five fields (`input`,
`cacheRead`, `cacheWrite`, `output`, `reasoning`), each with nullable `tokens` and `missing`.
A removed task's latest retained usage remains readable by its full task name; `task status` prints it
and still exits 69, since there is no such task. A killed broker's half line costs one request's counts,
not the record's. `List` and `Watch` keep their existing task shape and do not read usage records.

### Durable task records

**A task's record.** porelod keeps one record per task under the state directory, written when the task is made,
completed at the end of each unattended run, at a stop and at its removal, and kept past the removal as the usage
record is.

`porelo task records --project PROJECT --since TIME --json` and the daemon's `Records(project, since)`
answer a project's records, oldest first:

| Fields | Meaning |
|---|---|
| `task`, `project`, `repository` | The task and the repository it works on. |
| `work` | A list of `issue` and `phase`, in the order given; a record kept with one pair is answered as a list of one. |
| `agent`, `model`, `modelFrom`, `effort` | Agent and model settings; effort is null until a start has an effort setting. |
| `runtime`, `lacks`, `weaker` | How its last start or resume held it, as [its status](#json-task-status) says it; the first two are left out when not known. |
| `startedAt`, `endedAt` | Start and end times. |
| `end` | `done` or `failed` by a run's exit code, `stopped` where the whole task ended with its run or its agent went on after the connection was lost and never said that it finished, else `stopped` or `removed`, whichever came first since its last run. |
| `totals` | As `Usage` answers them. |
| `agentEnded`, `ended`, `landed` | As a task's row answers them, kept at a run's end and at the task's removal, so a reader that comes after the task left the list still reads how its run ended, what its task declared and where its work landed; absent where the record kept none, and in older records. |
| `toolCallsAsked` | `ASKED`, `CANNOT_SAY` for an agent that cannot say or a run some of whose calls may be missing, or `DID_NOT_ASK` where no unattended run was read. `CANNOT_SAY` is never read as no tool having run. |
| `toolCalls`, `runs` | Every call of all runs, and the unattended runs read. |
| `reports` | Only in `porelo task records`: what the task reported back, each with `seq`, `kind`, `text` and `at` as `Reports` answers them. The daemon's `Records` leaves these to `Reports`. |

#### Record time selection

`TIME` is
ISO-8601, a time with its offset or a date in the machine's zone; a record whose task ended before it is left out.

Without `--json` each record is one line, its work each pair as `ISSUE:"PHASE"`, the phase quoted as JSON quotes it,
joined by commas, and ends with a runtime other than the standard one and with why the task is weaker.

### Record pagination

`Records` answers however many records and calls there are, each answer at most 4 MiB. When they do
not fit one, the answer carries `next`, a `RecordsFrom` (`asOf`, `startedAt`, `task`) that the client passes back
unchanged as `Records(project, since, from)` for the following page, until an answer has no `next`; the pages
together give every record once, oldest start first.

A record too large alone for one answer comes first in its
page, alone, with its first calls in `toolCalls` and `toolCallsNext`, the position of the next one:
`RecordCalls(project, task, startedAt, updatedAt, from)`, with the record's own fields and that position, answers
its following calls and a `next`, until a page has none. The first page pins the reading at `asOf`: later pages
leave out records started after it, which the next reading without `from` answers, and a record already answered
is not answered again when it changes meanwhile.

A later page is answered from the records the first page read,
which the daemon keeps five minutes, the 4 newest readings and at most 64 MiB of them together, so a run of pages
reads the record files once; a page whose reading is no longer kept reads them again and answers the same.

A
position whose record is then no longer stored, or whose record was written since (its `updatedAt` differs),
answers `RecordChanged(task)`, and the client reads again from the first
page; a position the daemon did not give answers `InvalidParameter` naming `from`. `porelo task records` reads the
records directly and answers them whole.

### Tool call records and masking

Each tool call is one entry in Porelo's own format, which each agent maps its stream into (`ToolEvents` of the
[agent protocol](https://github.com/porelo-ai/porelo/blob/main/agents/README.md#when-yaml-is-not-enough)): `task`, `id` (the agent's own
id of the call), `parent` (the `id` of the sub-agent call it ran under), `run` (the run it came from, counted from 1:
`run` and `id` name one call of the record), `tool` (the agent's own name), `kind`
(`shell`, `edit`, `read`, `search`, `web`, `sub-agent`, `mcp` or `other`), `start` and `startFrom`, `end` and
`endFrom` (`stream`, `duration` or `arrival`: the agent's own time, the other end's time and the call's duration, or
when the line was read), `command`, `background`, `issue` and `tokens`.

A call in the background ends when its job
ends, and no call ends before it starts. `id` and `parent` are 1 to 128 characters of printable ASCII without a space:
a call whose id is not is left out, and a `parent` that names no sub-agent call of the run started before it and still open is
absent.

A sub-agent whose name is exactly an issue of the task's `work`, such as `ISSUE-1` or `owner/repo#123`,
carries that `issue`, and so does every call under it, through nested sub-agents; a sub-agent of any other name
carries the issue of the one it ran under, or none. `tokens` is a sub-agent's own, as its agent's stream
gives them at the sub-agent's first end (`input`, `cacheRead`, `cacheWrite`, `output`, `reasoning`, each null where the
stream gives none), and null for any other call and an agent that gives none, never zero.

Porelo adds no entry's
`tokens` to another's or to the task's `totals`, which stay the usage record's: whether a sub-agent's count holds a
nested one's is its agent's stream's to say. `command` is a shell call's whole command line, empty where the call gave none, masked before it is stored: an option's token, password or key, an `Authorization:`
value, an environment value whose name ends in `_TOKEN`, `_KEY`, `_SECRET` or `_PASSWORD`, a URL's user information,
a string shaped like a known credential (inside a longer word too) and every non-blank value of the vault read
`***`, the rest of the line kept; with the vault unreadable, and for a command line of more than 16,384 characters, the
whole line is `***`.

Only an unattended run is read. An agent reads each line of its output whole, also one that is shown in pieces. A line
that does not fit one request to the agent, 4 MiB as JSON, is not read: the calls of the run's other lines are kept,
and `toolCallsAsked` is `CANNOT_SAY`.

### Image settings

**What a task's image was built with.** Every image a start or a prepare builds records its settings in the
label `org.fuin.porelo.settings`, and the daemon's `ImageSettings(task)` answers them for the image that task's
container was made from, whatever the project's file says now and whichever image its name has come to name:
`baseImage`, `packages`, `tools`, `lines`, `agent`, `agentVersion`, `securityClass` and `recorded`, when the image
was built.

Each comes with its `source`: `project.yml`, `porelo` for Porelo's own settings (the project `default`'s,
and the tools of every image), `agent package`, or the file a repository's own image was read from. `packages` is
what the install commands in `lines` name, read and never run, so what a line fetches some other way is only in
`lines`. `lines` holds an `ENV` line by its names and `<withheld>` for each value, and a URL's user and password as
`https://<withheld>@host`; a secret written into a snippet any other way is shown as written, so a snippet holds none.

A record over 64 KiB loses lines from the end and says so in its last line. An image built before Porelo recorded
this answers `known` false with nothing filled in, and so does a build that records nothing, whatever its base image
carries; it is not read from the project's file instead. An image built before this from a base image that itself
carries the label answers with that claim.

The first build after that adds one cached layer, and a task made from the
earlier image says the image has changed since, as it does after any rebuild; nothing is rebuilt by it. Moving the
same settings to another file changes the image's id the same way.

### Task signing keys and certificates

**A task's own key.** Every task with a gate gets an Ed25519 key of its own, held outside its container,
and a certificate for it: valid seven days, for the one principal `task:<project>:<task>` (`default` for
a task without a project), signed by your key through your own agent. A project's task is certified by a
key of a person the [organization](project-file.md#how-the-file-reaches-a-machine) lists in it, a task without a project by the first
Ed25519 key in your agent.

**A project of no organization.** On your own machine its tasks are certified by the key of your
[identity card](#identity-create), wherever that key stands in your agent:

- The card must hold: signed by its key, not past its end, its key not revoked. A renewed card certifies again.
- Without such a card, or with an agent that does not hold its key, a single task starts uncertified, and the start
  says why. Without such a card filling a key stock and `VerifySignature` are refused, and the refusal names
  `porelo identity create` or `porelo identity renew`.
- Your card counts only once it was seen that no organization has the project. An organization that has it, that
  is out of reach or whose listing does not read leaves the project without your key.
- Once an organization takes the project, only the keys it names count. Where your card's key is not among them, a
  key your card certified ahead starts no task any more, and a signature of a task it certified is refused.
- On a host nobody's card certifies such a project.

The task's commits are signed at its gate, so the agent never holds the key,
and the gate judges every commit that arrives by `ssh-keygen -Y verify` at its arrival, not by the date
it carries: a commit arriving after its certificate ended is refused, saying so and how it is signed anew once the task
has a new certificate, since a commit keeps the one it was signed with. Each verdict is
recorded as an `arrived` event.

When your agent holds none of those keys, the task starts as before,
unsigned, and `certified` is `false` in `task status --json`; on a host whose persons start tasks
(`porelo-host`), it does not start at all. There, the host records the certificate, makes the
task's forge token, and pushes its branch, `porelo/<task>`, itself; the container holds no token.

Porelo runs the helper by its path through `sudo -n`, as
[the host's contract](hosts.md#a-task-certificate-judged-for-the-host) says.
A start there that nothing could certify is refused before its broker holds a credential or its image is built, and the
refusal names the line to run at your own computer, where your agent holds your card's key: `porelo task start TASK
--host LOGIN@HOST --project PROJECT --repository REPOSITORY`; an agent on the host holding that key does as well.

When
the organization's access file names no key that may certify the project, the refusal says that instead.

### Certification and verification marks

**The mark.** No option or setting turns every check off: `--insecure` and an `insecure` key in `project.yml` are
refused as unknown, and each check that may be relaxed has its own flag. What already runs without a check is named
instead. `task list` shows it in its `MARK` column and `task status` on its `mark` line: `unsigned` for a task without
a certificate, `unverified` for a task of a project whose file nothing verified (its `commit` is empty).

The project
`default` has no file to verify and is only ever `unsigned`. `task status --json` and the daemon's `Task` answer
`certified` and `verified`. Each push of an uncertified task is recorded as an `arrived` event `accepted, unsigned`,
never a bare `accepted`, and the gate's `Pending` and `Review` carry that verdict as `arrival`. A message's `mark` in
`Talk`, `Held` and `ReadHeld` is this machine's own verdict on its sender: `unsigned` when no believed task key signed
it, or its own task had none to sign it with; `unverified` when the key is believed and nothing here verified the
sending project.

#### A task with less protection

`weaker` is true for a task that runs without the network block (`egress_enforced`), with real credentials in its
container (`credentials_outside`) or without the git gate (`gate`), and for one whose runtime or missing protections
nothing recorded, such as a task of an earlier Porelo until it is made anew. A task that only lacks the security label
is not weaker, and neither is one under gVisor. `task list` shows it in the `MARK` column beside the marks above, as
`weaker: no gate` or `weaker: runtime unknown`, and names there every runtime but the standard one.

The task's record keeps the three, so they are answered after its removal too. What such a task hands over says it as
well: its waiting push in `gate pending` and `gate review`, as the task was held when the push arrived, its review
items in `gate held` and `gate comments`, and its messages in `talk held` and `talk log`, as the task was held when the
message was first recorded. It is always this machine's own record of the task, never the task's word.

Before the first task under a runtime that leaves one of them out, `task run` says once what is missing and goes on;
it says so again only when something else is missing. The daemon's `CanStart` gives the same notice as `runtimeNotice`,
and a `Start` that names its `id` in `runtimeNoticeShown` keeps that the person was shown it; a task's start never does.

A transport that shows a person a line gets the sending task's mark in front of it, as
`[unverified] ...`; the display name stays as it is, and a reader's Porelo judges the message again itself.

An interface starts a task on a host through the daemon the same way, with the agent at the person's computer and never
forwarded. `Start` with `certify: true`, asked as a stream, carries one answer `certify`, naming the key, the one principal, the key id,
the end and the keys that may certify. The interface signs there and answers by `Certify(start, certificate)` on a connection of
its own, or by `Certify(start, refused)` with its words, and the start checks the certificate as any other.

A start waits five
minutes, or until its stream closes, and then ends as refused, leaving nothing. Each row of `List` and `Watch` says when the
certificate ends as `certifiedUntil`, for `porelo task certify --host` from that computer before then.

### Log times and inbox counts

`lastWrote` in the JSON status and the daemon's `Task` is the modification time of `task.log`, an
ISO-8601 instant, or `""` without a readable log. Ask `Tail(last: 1)` for its last line when showing it.
`inboxWaiting` counts the `.json` messages Porelo delivered into the host-side `inbox/new` - regular files the account
owns, never a link or a file something in the task wrote there - including for an ended or stopped task;
it is `0` without a readable mailbox. `Watch` changes for this count and for `activity`, while a change
of `lastWrote` alone does not resend the list. `idle` means quiet, not "waiting for a message".

### Run endings and terminal screens

A quiet task is not a waiting one: waiting is never guessed from how long nothing happened. An ended
run is said on a line of its own, `ended`: `finished at <time>`, or `with an error at <time>`, whose
(the provider's, with its HTTP status, or the agent's) and its text. Work the agent wrote and never
pushed is named there with the command that saves it, `porelo task remove TASK --rescue`; an agent that
cannot read its own end says nothing.

Each row of the daemon's `List` and `Watch` carries the same as
`agentEnded`, and with it `answer`, what the agent answered: its last message, taken from the record its
package declares as its last message, or `""` when it declares none or wrote none. A long answer keeps its end,
at most 16 KiB of its UTF-8 starting at a whole character, so a last line such as `Outcome: done` stays, and
`answerCut` says when it was cut.

An attended session writes no log. Once its agent's program has ended and no process of the agent runs in the task,
its row says `ENDED`, with the time and the exit code its session wrote down in `agentEnded`, also while the shell goes on.
Of an agent started again by hand in that shell, it says only that it ended, with `finished` false and the outcome unknown.
A task that does not answer within 10 seconds counts as one whose agent still runs. `porelo task list`, with or without
`--json`, and `porelo task status` wait for the answers of all tasks together; a listing of `porelod` waits 2 seconds, and
a later answer shows in the next one. `porelod` asks a task at most every 5 seconds for its listings, its agent ended or
not, and at most once a minute for its journal alone, and says what it knows in between. It keeps an end it has read
until it finds a process of the agent there again or the container is started again. It leaves a silent task alone for 5
seconds, after each further silence for 10, 20 and 40, and from then on for a minute; the next listing after that asks
it again.

The `screen` line is separate, a reading of the agent's own
screen against rules its package declares, and says when an agent declares none. `since` is when the
current state began, as an age and an instant.

### Log tail replies

Each reply of `Tail` fits one message as it goes out, escaped and formatted: lines that do not fit are the next
reply's, and one line too long alone comes cut to its first part. Each reply names the log its `offset` is a
position in as `of`, an opaque name made from the file's key and creation time: a new run puts a new file in the
log's place, which has another name.

### Log pagination

A client scrolling up in a task log pages back from where `Tail` began: `LogBefore(task, log, of, before, lines)`
takes `Tail`'s `of` and the `offset` that `Tail` or the previous `LogBefore` gave as `before` and answers at most
`lines` lines, 1 to 1000,
that end just before it, the `offset` where the first of them starts, the next call's `before`, and `atStart` once that
is 0. `formatted` works as for `Tail`.

The log is read back in blocks, never whole. A page reads whole lines of at most
a sixth of the 4 MiB one message carries, since a control character goes on the wire as six bytes, and sends the
newest of them that fit one message as they go out, escaped and formatted; only one line too long for that alone
comes cut to its first part.

A line longer than a page's bytes comes in pieces of that size, read back from its end,
each piece's `offset` a position inside the line that the next call takes as `before`, so no call reads more than a
page however long the line. Any line start is taken as `before`; a position inside a line, but a piece's start in so
long a line, or below 0 is refused as `InvalidParameter` naming `before`, and one past the log's end, as for a log shortened or gone since, is `NoSuchLog`:
the client starts again from `Tail`.

So is an `of` that names another log than the one there now, as a new run's,
though it has grown past the position; a call without `of` is `InvalidParameter` naming `of`. A log that is a link is no log, and one that cannot be read is `Failed` with a
fixed text that names no path.

### Terminal recording and pagination

Work in a terminal has no log, so the task's root records its session's output: tmux's own pipe writes it, from the
first second of a session on, into the task's screen directory, which the agent cannot write, in files of 1 MiB. The
oldest file goes once there are more than 8, so a session keeps at most its last 8 MiB, and a file older than
`records.kept_days` is no longer read; a new session starts a new recording, and a pipe that ended in the same
session, as on a full file system, goes on in the recording it wrote, each byte where its position says.

The
recording is written by GNU `split`, which an Alpine task image gets as `coreutils`; in an image without it nothing
is recorded, and `recording.error` beside the recording says why in one line.
`Screen` gives the recording's `end`, where its last
whole line ends, looked for no further back than a page, and has none without a recording, and `of`, the recording's opaque name from the session's start,
`""` without one.

A client scrolling past what `Screen` shows calls `ScreenBefore(task, of, before, lines)` with
that `of`, that `end` and then each `offset`, as `LogBefore` works; `escapes` works as for
`Screen`, and plain text leaves escapes and control characters out and keeps what a carriage return wrote last.
Positions keep counting where the recording began, so a position older than what is kept answers `atStart` true with no
lines, and a position past the recording's end, or an `of` that names another recording, as after a recording begun
anew, is `NoSuchLog`: the client starts again from `Screen`.

## shield

What a task may resolve and reach. See [the firewall](security.md) and [DNS](security.md).

| Command | What it does |
|---|---|
| `porelo shield egress` | Shows what a project may reach, and for adding or removing sets and hosts the hosts it opens or closes and the `egress` section to write: Porelo changes no project file that exists, so without `--dry-run` that is refused, exit 2. With `--task` it changes the running task, named as `porelo task list` shows it or by its container's name; `--also-project` adds the section for the file. |
| `porelo shield sets` | Lists the egress sets a project can name in `project.yml`. |
| `porelo shield subscribe` | Follows the blocked connections a running watcher reports. |
| `porelo shield read` | Reads blocked connections from the firewall log. Started per task. |
| `porelo shield watch` | Prompts for each blocked connection. Started per task. A watcher following its task's events ends on its own once the container process it was given (`--pid`, with its start in clock ticks since boot, `--pid-started`) is gone, or a later process took that id; its reader enters that process's network namespace and waits there until the watcher confirmed the run again, and a reader that is not confirmed ends before it reads anything; the task's stop or poststop hook ends it before that. An allow changes the block of the container it was given (`--container`), whose process it asks the container runtime for anew, and changes nothing once that process is not the one that started. |

## host

| Command | What it does |
|---|---|
| `porelo host unlock <host> --host-key SHA256:... --login <account>` | Checks the host's Ed25519 key and sends a locally derived share over SSH to unlock or initialize its vault. `--previous-key FP` changes keys while keeping entries; `--remote-porelo PATH` selects the remote executable (default `porelo`); `--yes` authorizes a reset for another key; `--json` reports the outcome. |
| `porelo host whoami [--json]` | Run in a host account, over the SSH a tunnel opens first: asks the account's own daemon at `$XDG_RUNTIME_DIR/porelo/porelod.sock` for its version (`TaskControl/Info`, within 5 seconds; a socket file alone proves nothing) and answers `{"login", "uid", "return_socket"}`: the account's login and numeric uid and that socket, where the tunnel returns to. It reads and writes nothing else. Exit 0; 66 with `{"reason": "no-daemon", "words"}` on stdout (with `--json`) and the words on stderr when no daemon answers there. |
| `porelo host follow` | Asks the fixed root service to follow the host's organization now, or joins its current pass, through the checked `sudo -n /usr/sbin/porelo-host org follow-now`. Only an admitted, unlocked, non-pending, unrevoked person may start it. Waits for completion, prints only invocation, completed and exitCode, and preserves the pass's exit status; inability to obtain a result has no completed answer. An older host's unknown verb answers unavailable (69) with an update action. See [hosts](hosts.md#ask-the-host-to-follow-now) for the exact sudo rule and wait bounds. |
| `porelo host central-state <project> [--json]` | Reads `/etc/porelo-host/organization/central/<project>.json` directly (trusted only as a plain file owned by root and not writable by group or others, under root-owned directories with no symlink) and prints how each repository's copy on this host stands against central. A file that is missing, refused or unparsable answers `cannot-say` with `host-command-failed` or `host-answer-refused`, never `up-to-date`. |
| `porelo host stop-secrets [--stdin] <need>...` | Fulfills this person's secrets at a host's stop (`vault-new` or `vault`, and with `--stdin` `keys`). At a terminal without `--stdin`, asks each passphrase in place until done or cancelled (exit 75); without a terminal and without `--stdin`, refuses at once with 69. With `--stdin`, reads one base64 secret line per need (`vault-new <b64>`, `vault <b64>`, `key <name> <b64>`) from a pipe (at most 256 lines and 1 MiB), checks every line and decoded key before using any, and asks nothing. |

### host give-up

`porelo host give-up <host> [--json]`

Gives a host up for good, never as part of `down`, which keeps everything. It reads the host's identity from the vault, its public halves only, and removes each read key it carries at the central forge: the organization's (titled `porelo host read key <fingerprint>`) and each repository's (titled `porelo host <host> project <project>`). A key is removed only where the repository holds it under that title, read-only.

One the forge does not list counts as gone. One held under another title or with write access is left as it is. The token is the central forge's vault entry, or else one line on standard input (typed with echo off at a terminal), and is kept nowhere. A key whose address is not on the organization's central forge, or names no repository, is kept and named without a request, while the others are still removed; no redirect is followed.

The identity is deleted from the vault only when every key is gone and only as it was read: one that changed meanwhile is kept, with exit 65. `--json` answers `{"removed": [{"project", "repository", "title"}], "kept": [{"project", "repository", "title", "why", "link"}]}`, where `project` is null for the organization's key and `link` is the repository's deploy-key page as an installed adapter for the forge's host declares it, or null when none does or the key was never sent.

A refusal by the forge (401, 403, 404), an incomplete listing or an unreachable forge keeps the key and names it. Exit 0 when every key is gone; 65 when one is kept or the identity is not one to give up; 64 for a bad host name; 66 when no identity of the host is kept; 69 without a token; 77 while the vault is shut; 78 without an organization.

### host forge-token

`porelo host forge-token [--if-forge]`

Mints this person's forge token on the host through `sudo -n /usr/sbin/porelo-host forge issue-token` (both programs checked as root's alone, with `sudo` resolved from fixed system directories), reads the token from its stdout, and stores it in this account's vault as a credential held by the person at the forge's instance (its `adapter` at `http://127.0.0.1:<git_port>/`, both from `/etc/porelo-host/forge.conf`), replacing the record that already answers that need and else declaring `host-<forge>-person`. Verifies the vault opens before rotating the token, prompting only when shut and at a terminal.

A missing vault refuses with 69 naming `porelo vault init`; a shut vault exits 77, a shut passphrase vault without a terminal (or still shut after the prompt) naming `porelo vault unlock` and a shut share-only host vault naming `porelo host unlock <host>`. A failed `sudo -n` refuses with 69 naming the sudo rule, and a non-zero answer from `porelo-host` is passed on with its words, redacting any token. `--if-forge` does nothing when the host runs no forge.

### host push

`porelo host push <project> [<repository>...]`

Also offered by the window through the daemon's `PushToCentral`, with repository stages, separate pushed/up-to-date results and typed refusals; the daemon never prompts and MCP never offers it. Pushes each approved local `main` to central with a plain `main:main` push, in the person's account. Finds the person's token for pushing at the central by the selected repositories' central addresses, as a git credential is found, and reads it from the person's vault; never asks for a token on stdin.

A missing credential refuses with 69 and names the need and the `porelo credentials declare` command that stores it. Refuses missing entries in readable vaults and non-interactively shut vaults before any program runs. Interactive prompts wait until configuration checks pass and keep the passphrase for this command only. Device-only vaults name device unlock. Argument files are never expanded. Reads the person's private `$XDG_CONFIG_HOME/porelo-host/push/<project>.conf`; omitted repository names select all in configuration order.

Refreshes the person's credential at the host's forge through the checked host token issuer in cwd `/` with only `PATH=/usr/sbin:/usr/bin` and `LC_ALL=C`, with no person argument; if saving the freshly issued token fails, warns and uses it for this transfer. Stops at the first failure. A non-fast-forward rejection brings central's missing commits to local `central/main`, names repositories not attempted, and requires a task merge and approval before retrying.

Neither `main` is forced.

### host pull

`porelo host pull <project> [<repository>...]`

Reads the same vault entry and configuration as `host push`. Fetches central `main` and updates only local `central/main` when central is ahead or the histories diverge; that branch follows rewritten central history too. Equal or locally ahead `main` makes no write. Never changes local `main` or writes central. Both gathered commands refuse root (77), invalid selection (64), malformed configuration (65), untrusted or unreadable private configuration or CA (66), unavailable vault or checked programs (69), and scratch creation or cleanup failure (73);

Git failure exits 1. Credentials reach only the Git request needing them, with redirects, helpers, hooks, proxies, automatic maintenance and inherited Git configuration disabled; private clones are removed on completion and interruption. Unreadable Git output or more than 16 MiB on either stream refuses without rendering a fragment. Output reads have one shared two-second grace period after the child exits.

Root-owned CA links use the same resolution and trust checks as the removal check.

### Unlock transport and key selection

Run `host unlock` on the person's machine with `SSH_AUTH_SOCK` pointing to their agent. With several Ed25519 keys,
`--key SHA256:...` chooses the person's identity. Host name or IPv4 address, host key fingerprint and login are
explicit; no host card is read. A missing agent exits 69; a mismatched host key refuses before asking the agent to
sign.

The SSH session has no terminal or agent forwarding, pins the host key and disables connection reuse.
The share is standard input, never an argument; the signature stays local. A verified `absent` answer initializes
the remote vault. A verified `other-key` answer exits 77 unless a terminal yes or `--yes` authorizes clearing and
recreating it; all sign-ins must then be made once more.

A passphrase vault or any vault containing other slots
answers 65 with `{"vault":"not-a-host-vault"}` and is preserved even with `--yes`. The JSON answer and exit must
agree: `open`/0, `absent`/66, `other-key`/77 or `not-a-host-vault`/65, as one JSON line with no other stdout.
An unexpected answer exits 70, prints the remote stderr without control characters, and sends no further command.

Reset verifies `vault clear --yes --force --json` before sending the share again to initialize the vault.
Without local `--json`, the command prints words.

### Rekeying a host vault

When both keys are available, add `--key NEW_FP --previous-key OLD_FP`. Porelo derives both shares locally and sends
exactly 64 bytes, old then new, to `vault rekey --share-stdin --json`. The new key replaces the previous opening
share while every entry is kept. A previous share that does not open the vault exits 77 without changing it;
`--yes` does not turn a failed rekey into a reset. See [credentials](credentials.md).

## vault

Credentials, and the broker that lets a task use one without holding it. See
[authentication](credentials.md) and [vault keyslots](credentials.md).

| Command | What it does |
|---|---|
| `porelo vault init` | Creates an empty vault; asks for its passphrase twice, takes one line with `--passphrase-stdin`, or creates a share-only vault with `--share-stdin`. |
| `porelo vault rekey --share-stdin [--json]` | Reads exactly 64 binary bytes, old share then new share and end of input; changes a host key while keeping entries. Refuses a terminal and non-host vaults. |
| `porelo vault login [AGENT]` | Runs the agent's own login in a throwaway container and stores the result. An agent whose `login.flow` is `loopback` is refused over SSH, before anything is built or the vault asked, since the redirect would land on this machine; a refusal elsewhere never names this login for it. Ctrl-] ends the login from its terminal whatever the agent does with Ctrl-C; a cancelled login stores nothing, removes its container and exits 130. |
| `porelo vault renew NAME` | Marks a sign-in due; the next task's first request renews it on the host. A running task keeps its token until it ends. |
| `porelo vault import [AGENT] [--provider NAME]` | Copies an API key the agent already holds on this host, with `--provider` the one for that provider, stored under its name. A sign-in that ends is refused with exit 69 and one line naming the command that signs in for Porelo, or saying that no installed agent signs in to that provider. |
| `porelo vault put NAME [--type KIND]` | Stores a value from standard input; for a provider's name as that provider's record of the kind (`api-key` unless said), beside any other kind of it, and says what reads it: a declaration, or the credential that reads a project's builds, or `credentials:`; for a name nothing asks for yet, what may. |
| `porelo vault authorize NAME` | Grants an OAuth authorization once in any browser and keeps it. |
| `porelo vault list [--json]` | Lists what the vault keeps and what lies outside it, as `porelo credentials list` does: [one section per entry](credentials-details.md#the-listing-of-credentials). Never a value or its length. It asks for the passphrase; when none can be had it lists nothing and exits 70. `--json` prints the plain entries and the providers' records as [one JSON array](credentials-details.md#the-listing-as-json); a shut vault gives nothing on standard output, a line naming `porelo vault unlock` on standard error and exit 70. |
| `porelo vault remove NAME [--without-revoking]` | Removes an entry, or every credential record of a provider with the secrets they bind, revoking a granted authorization first. If revoking fails, the entry is kept unless `--without-revoking`. |
| `porelo vault unlock` | Caches a passphrase in the kernel's user keyring, with `--for` optional; `--passphrase-stdin` takes a line. `--share-stdin` takes 32 binary bytes; a share-only vault's share goes into the daemon's locked memory and the kernel keyring until lock, clear or reboot. |
| `porelo vault lock` | Drops the cached passphrase and share. |
| `porelo vault status [--json]` | Says whether the vault is open, shut or not there, by its exit code: 0, 3 or 4. |
| `porelo vault passphrase` | Changes an existing passphrase slot; refuses a share-only vault. |
| `porelo vault devices` | Lists what can open the vault: the passphrase and each device. |
| `porelo vault revoke ID` | Removes a device's way in. The last way in is never removed. |
| `porelo vault clear [--yes] [--dry-run] [--force] [--json]` | Removes the vault, its backup and lock, the daemon-owned share and what the keyring caches of it, with what the transports keep in it. Lists it first; `--yes` clears it. |
| `porelo vault serve` | The credential proxy a task's requests go through, on a loopback port of this host (`--port`). Started per task. |
| `porelo vault repositories` | The broker a task reads its project's package repositories with a credential through, on a loopback port of this host (`--port`, `--token-file`, `--reuse-token`): `GET` and `HEAD` under each declared prefix, the task's token required first in the path and removed before forwarding, the vault's credential added. Started per task. |
| `porelo vault agent --for URL` | An ssh-agent that signs with the one key git needs for that repository (the instance, `git`, the person), for the command it serves. No task is given one. |
| `porelo vault credential` | git's credential helper. Run by git. `--for <url>` states git's need at an https address, or at an http address on the loopback, and answers it with the credential declared for it ([A program reading a private repository](credentials.md#a-program-reading-a-private-repository)); `--entry <name>` reads a plain vault entry that is no forge credential and refuses a credential's or an old forge name, naming `--for`. The user name is the one the credential states, else `--username`, else the one the adapter of the forge at that address declares; without any the helper names that adapter, answers nothing and exits 1. |

### Authorization entry kinds

**`vault authorize`** entry kinds:

- `oauth-device` (settings `client_id`, `device_authorization_url`, `token_url`, `scopes`) shows a
  link and a code.

- `oauth-code` (settings `client_id`, `authorization_url`, `token_url`, `scopes`, `redirect_port`,
  default 9420) answers at `http://127.0.0.1:<redirect_port>/callback`. From another machine,
  forward that port with `ssh -L` first. A refusal is printed with the reason the service gives in its redirect,
  marked as the service's words; a reason that holds a value of the sign-in is left out.

- Either takes `revocation_url`.

- Either may instead name only `resource_url`: the endpoints come from the service's metadata, and a client is
  registered there once where the entry has no `client_id`
  ([A service that publishes its own endpoints](credentials.md#a-service-that-publishes-its-own-endpoints)).

### Vault status

**`vault status`** is for a program as much as for a person: a playbook branches on its exit code, 0 when what this
account keeps (a cached passphrase or a device's share) opens the vault, 3 when the vault is there and nothing kept
opens it, 4 when there is no vault, and 70 when the file is not a vault at all. "Open" is proved by reading the vault,
so a cached passphrase that no longer opens it answers 3. `--json` prints `{"exists", "open", "path"}`; those names
are kept.

### Locking the vault

**`vault lock`** releases the daemon-owned host share as well as the kernel's cached passphrase, device shares and
host share, the last also when no porelod is running.
It never reads the vault file to forget, even when it has been replaced by malformed content. An unreachable
socket counts as nothing held only after establishing that no porelod is running for this uid; otherwise lock and
clear refuse and name the expected socket path.

It answers whether something was cleared, nothing was cached, or
whether one is cached could not be established. The last exits 70 and says what to check: treat the
passphrase as still cached until the keyring answers. A cached passphrase that expired (`vault unlock
--for`) or whose keyring was revoked counts as not cached. The cache is looked for in the user
keyring first and the session keyring second, so a long-running process that outlived its login still
finds it. `vault passphrase` says so too when it cannot drop the cached passphrase, which is the wrong
one after the change.

### Clearing the vault

**`vault clear`** removes the vault in one step, in the shape of [clear](#clear): without `--yes` it
lists what would go and removes nothing, and each line says `removed`, `would go`, `not removed` with
why, or `for you`. It names what the vault holds - credentials, grants, the accounts a transport keeps,
stopped tasks' tokens - and removes the vault file with every device's keyslot, its `.old` backup and
its `.lock`, the daemon-owned host share, and the passphrase, device shares and host share cached in the kernel
keyring.

A deploy key made by
an earlier version is still forgotten here and named `for you` to remove at the forge.

A transport's account goes with it: once the vault is gone, the transport's account-wide `clear` runs. For
a transport that runs a server of the account's own, that removes the server whole: its unit,
its database, its port and its registration token, so a later start sets up a new one.

What this machine kept of each transport's conversations goes with it, but the names of the closed ones: a closed
conversation's name stays refused, and each room such a clear leaves on its transport is named in a `stays` line, as
[`project clear`](#clearing-a-project) names it, also where the removal failed and on every later clear, which then
names the room by its conversation's name.

A vault that
`PORELO_VAULT` names leaves the account-wide part alone, since that belongs to the account's own vault.
It refuses,
removing nothing of the vault:

- while a task runs with a token from the vault, even with `--force`: stop the task first. With the
  vault locked, every running task is named, since what it holds cannot be read;

- while the vault is locked, since what it holds cannot be named; `--force` clears it unread.

`--json` answers one object for a program that decides on `--force`: `items`, each with `kind`, `what`,
`status`, `why`, `transport` and `project` (the last two set on a transport's account of a project),
`refused`, `kept`, why the vault was kept - `tasks` or `locked`, `""` when it was
not - and `rooms`, one for each `stays` line, with `transport`, `project`, `room` (`""` where no record names its
address), `conversation` and `why` (`""` unless the closed conversations could not be read). It exits 1 when
anything was not removed, as without it.

Afterward `porelo vault init` starts as on a new machine.

## approve

`porelo approve [TASK] [--commit ID] [--yes]`, typed in the checkout a task was started from, brings that
task's work back into it. Everything else is known there: the checkout is the repository's source, the
work goes into it, and the branch is `porelo/TASK`, or the one the start named with `--branch`.

### Reviewed revision

**It shows what comes** - the full id of the commit waiting, its commits and the start of its diff, all
read from that one commit - and asks about that commit. After yes the branch holds exactly it; the
checked-out branch and the working copy are left as they are. After no, nothing changes and the work
still waits.

### Concurrent pushes and scripted approval

**What comes is the commit shown, never a later push.** A task that pushes while the person reads is
refused as moved since it was reviewed, and nothing moves. `--yes` brings work back only with
`--commit ID`, the full id an earlier run showed; `--yes` alone brings nothing back and names the
`porelo approve TASK --yes --commit ID` to run. A named commit the work has moved past is refused the
same way.

### Gate contents

**It brings back what is at the gate**, never what is only in the container: the agent commits and
pushes when its work is done.

### Exit codes

**What it ends with, for a script:** 0 when the work was brought back; 66 when nothing waits, or nothing
of the task named - at the command line or typed at "which one?" - with the names that do wait; 64 when
several tasks wait and none was named where nobody can be asked (`--yes`); 70 when no commit was named
with `--yes`, or the work moved past the commit shown or named; 74 when the work was brought back and how
its push ended could not be kept for its task; 1 after no, or when there is no terminal to ask.

### Existing target branches

**A `porelo/TASK` that exists moves only when the work fast-forwards it**; otherwise it says so before
asking, and nothing moves. A branch checked out in the checkout, or in a worktree of it, is refused before anything is
written, by `porelo gate approve` and the window too.

### Remote sources

**Nothing reaches a forge through it.** It lists the work whose start was one in this checkout, whatever its `origin` is.
Work of a task started with `-p`, or on a repository added to `default` by its address, goes to that repository with
`porelo gate approve`, and is no work of this checkout.

### No waiting work

Nothing waiting, or no task started from this checkout: it says so and exits non-zero. When a task
holds commits or changes it never pushed, it names them, so they are not mistaken for nothing.

## gate

Nothing an agent pushes reaches a real upstream without passing here.

| Command | What it does |
|---|---|
| `porelo gate pending` | Lists waiting pushes and how long each has waited. The line of a push whose task ran [with less protection](#a-task-with-less-protection) ends with `weaker: ` and why, and every runtime but the standard one is named there. |
| `porelo gate comments NAME [--json] [--cursor=CURSOR]` | Shows every comment thread of a pending push: each thread's id and state and who set it last, who wrote each item ("owner account" or "task NAME"), the file, side and lines, and the text, every line escaped and indented below its header. A line whose item or resolve came from a task no certified key signed for ends with `unsigned`, and one from a task [with less protection](#a-task-with-less-protection) with `weaker`. `--json` prints one page of the threads as SARIF instead and the next page's cursor on standard error; `--cursor` asks for that page. |
| `porelo gate resolve NAME THREAD [--reopen]` | Marks a thread resolved, or open again with `--reopen`. It changes only the thread's state: it clears no finding, changes no approval and approves nothing. |
| `porelo gate edit TASK ID --digest=DIGEST` | Changes the text of one held outgoing comment or reply before you release it. See [gate edit](#gate-edit). |
| `porelo gate decide TASK ID release\|refuse\|pass\|dismiss --digest=DIGEST` | Decides one held item: `release` or `refuse` an outgoing one, `pass` or `dismiss` an incoming one, if its content is still the one `--digest` names, as `gate held` showed it. It prints nothing when decided. A `release` waits for the forge's answer: when the item did not go out, or no answer says whether it did, it says why, exit 70, and the item stands in [`gate held`](#gate-held) again. One that is not sent yet, since porelod does not run or has not come to it, is said so, exit 0, as is one the forge has not answered for within 90 seconds. A refusal is named as the daemon names it, `NoSuchItem`, `DigestChanged`, `AlreadyDecided` or `Lapsed`, with the item's id, exit 70; a decision that does not fit the item's direction, or none, exits 64. |
| `porelo gate checkout NAME` | Opens waiting work as a read copy. It can only go back to the gate. |
| `porelo gate reject NAME --commit=ID [--reason] [--force]` | Discards a push and tells the task. `--commit` is the full commit you reviewed, as `gate review` shows it, and only it is discarded: when the push is no longer that commit, a newer push waits for its own review and the reject is refused, exit 70, with nothing discarded, recorded or told. `--reason` reads why from standard input. A push somebody pushed upstream by hand, which `gate pending` marks "already upstream", is refused without `--force`, since discarding it would record the opposite of what happened. When the push was discarded and how it ended could not be kept for the task that pushed it, it says so on standard error and exits 74. |
| `porelo gate protect` | Installs a pre-push hook that catches unapproved agent work. |
| `porelo gate check` | The check that hook runs. A push it cannot judge - the installed agents cannot be asked, the push cannot be read, git cannot list its commits - is refused like one carrying unapproved agent work; `--no-verify` pushes anyway. |
| `porelo gate backup` | Writes the mirror to a verifiable bundle file. |
| `porelo gate restore` | Restores a mirror from a bundle; never overwrites one. |
| `porelo gate serve [--pinned REF --pinned-repository DIR]` | Serves the mirror for an agent to push to. Started per task. A reviewer's gate is started with `--pinned` and `--pinned-repository`: it serves the reviewer's own repository, which holds only what the pinned head and base reach, shows that one ref, read only, refuses a request for any commit it does not show, and refuses every push. |

### gate review

`porelo gate review NAME [--against=REF] [--ignore-line-endings] [--commit=ID]`

Shows what a pending push would change: the instruction, every file ranked, the log and the whole patch, then the `runtime` of the task that pushed it, what it `lacks` and, for one [with less protection](#a-task-with-less-protection), why it is `weaker`. Ends with the captured full commit ID and its approval command, or why none is offered: a project that forwards nothing, or a `--commit` the push has moved past. `--commit` shows that captured revision, including the full view of a cut review, even after a newer push; when it no longer waits, it offers no approval and exits 70.

An `--against` that names nothing in the gate's mirror is refused, exit 70; without a base the patch and the log cover the whole history to the commit. A mistyped NAME is answered with the names that wait.

### gate comment

| Command |
|---|
| `porelo gate comment NAME -p PROJECT [--repository REPO] --commit=ID --path=PATH --side=old\|new --lines=START[-END] --text=TEXT [--replacement-file=FILE]` |

Opens a comment thread on lines of a pending push, as the owner account. `--commit` is the full commit you reviewed; a push that moved past it is refused as `MovedSinceReview`, exit 70, and nothing is kept. Lines count from 1, both ends included, on the review's base (`old`) or the reviewed commit (`new`). `--replacement-file` proposes its lines in place of those lines, on the `new` side only.

With `--reply-to=THREAD` instead of the path, side and lines, it answers that thread. A refusal is named as the daemon names it, such as `TextRefused` or `NoSuchThread`, exit 70; a malformed option exits 64.

### gate held

`porelo gate held [TASK] [--json]`

Lists the review items held for your decision, oldest first, for one task (by its own name or its container's, as `gate edit` and `gate decide` take it) or every task of this machine: outgoing ones a task's run wrote for its place, incoming ones a forge's conversation wrote for the run.

Each shows its id, task, direction and operation (`comment` or `reply`), run and time, the word `unsigned` when no certified key of its task signed it (a reviewer task off a host), the word `weaker` when that task ran [with less protection](#a-task-with-less-protection), the word `edited` when you changed its text, where it goes, the commit the run pinned, its digest, a comment's file, side and lines or a reply's thread, an incoming one's writer as "forge account NAME", and its text and suggestion, every line escaped and indented below its header.

`--json` prints them as a JSON array of the daemon's `HeldItem`, the text exact, an unsigned one with `"mark": "unsigned"` and every other without `mark`, one whose text you changed with `"edited": true` and every other without `edited`. An outgoing one has `weaker`, and `runtime` and `lacks` when they are known, as its task stood when it wrote the item; an incoming one has none of the three. An incoming comment whose thread its forge calls outdated has `originalCommit`, the full id of the commit its lines are of; without it they are of `commit`.

An item you released that did not arrive is listed again with the reason, and stays until you decide, over later runs of its task too:

- **It did not go out**, since the forge refused it, could not be reached or asked to wait, or the vault is locked. Porelo does not try it again by itself: release it again, change its text with `gate edit`, or refuse it. In `--json` it has `"undelivered": {"outcome": "refused", "reason": "..."}`.
- **It may have gone out**, and no answer says whether it did: look at the forge, then take it off with `refuse`. It is never sent again, so a `release` or an edit is refused as `AlreadyDecided`. In `--json` it has `"undelivered": {"outcome": "unknown"}`.

Without a task, each task whose journal cannot be read is named in one escaped line on standard error, as `porelo doctor`'s `holds` line names it, and the others are listed; exit 70 when nothing was listed and something could not be read. A task this machine has no task of is refused, exit 69; "nothing held" is said only for a known task.

### gate edit

`porelo gate edit TASK ID --digest=DIGEST`

Changes the text of one held outgoing comment or reply, if its content is still the one `--digest` names, as `gate held` showed it. The new text is read from standard input, never from an argument, since a process list is world-readable:

```
porelo gate edit porelo-shop_review 5f0c... --digest=9a41... < comment.txt
```

The line feed that ends the input's last line is no part of the text. Only the text changes: the file, side, lines, thread and suggestion stay, and so does the word `unsigned`.

It prints the changed item as `gate held` shows it, marked `edited`, with its new digest. `gate decide` takes that digest; the earlier one is refused as `DigestChanged`. Once released, the changed text goes out under your account, never the original. The text the item already has changes nothing and marks nothing.

The new text passes the same rules as the agent's: at most 8 KiB, not blank, and no control or format characters. Written for the forge, with its backslashes, brackets and braces escaped, the comment must fit in 32 KiB too. A refusal is named, exit 70, and changes nothing:

- `TextRefused` or `TooLarge`, with the rule or limit and never the text.
- `NoSuchItem`, `DigestChanged`, `AlreadyDecided` or `Lapsed`, with the item's id.

An incoming item, a resolve, which has no text, and input that is not UTF-8 exit 64.

### gate approve

`porelo gate approve NAME [--branch=NAME] [--commit=ID] [--signed]`

Forwards a push onto the task's branch, `porelo/<task>` unless its start named another, at the place its start settled: the checkout the task was started in, as [`porelo approve`](#approve) does, with no pull request; for any other start the repository's upstream, the host's own forge or a plain git remote; `--branch` wins, and `--branch main` reaches the starting branch. Work of a task that [goes on in a pull request](how-it-works-details.md#going-on-in-a-pull-request) goes to that pull request's branch, only while the pull request is open, and no other is opened. With a [`branch` block](project-file.md#branch), uses the task's recorded branch, and a named one must match the pattern. On the host's forge it opens or reuses a pull request to the default branch with the task's token and prints its URL. `--commit` names the reviewed revision and refuses if the push moved.

Without it nothing is forwarded, at a terminal or in a script, with `--signed` too: it names the waiting commit and the bound command with `--commit` to run after reviewing it, and exits 70. A mistyped NAME, an offline project or one without an upstream is refused before any command is offered. A push that arrives while a signed approval fetches the upstream is refused as moved, naming both commits. `--signed` merges it as a commit signed with your own git key.

When the push was forwarded and how it ended could not be kept for the task that pushed it, it says so on standard error and exits 74, the code `porelo approve` and `gate reject` give for the same case.

For a task on [a checkout made of several repositories](how-it-works-details.md#a-checkout-made-of-several-repositories) it first sends each source its part and prints one `source` line for each: `pushed`, `unchanged`, `refused` or `uncertain`, with why. With one `refused` or `uncertain` nothing is forwarded, the push stays pending and it exits 70; the same command goes on from there. `--branch` and `--signed` concern the checkout's own repository alone. `Approve` answers the same as `sources`, or `SourcePushRefused`.

All but `protect`, `check`, `held`, `edit` and `decide` take `-p PROJECT` and `-r REPOSITORY`.

Every git Porelo runs has a [bound of memory](security.md#what-a-program-on-the-host-can-take), and one that
meets it is refused in words that name it. Git reads what waits under a limit of memory and time. A push past it is said to be too large to review: no part of it
is shown, checked out, bundled or approved. It stays waiting, `gate pending` goes on listing it with every other, and
`gate reject` discards it. A comment is refused as too large where git cannot read its place within that limit, and
work that cannot be compared with the upstream within it goes on waiting.

`gate review` and `gate pending` show each waiting commit by its full id, which is what `gate approve --commit` and
`gate reject --commit` take;
a shortened id is refused, since another commit could be made to share it. Use the command printed at the end of the review, such as
`porelo gate approve -p PROJECT -r REPOSITORY --commit FULL_ID NAME`. The patch, log and command all use
the same captured revision, even if another push arrives while they are read; a newer push is refused as
moved, never approved in its place. Running and stopped tasks
follow the same rules, including `--signed`.

### Approval protocol

The daemon's `Review.commit` names the revision whose evidence was returned. `Approve.commit` stays optional in
the wire schema, but an omitted, null or blank value is refused as `CommitNotNamed(name, waiting)`. A client
must review the waiting revision and submit a separate authenticated approval naming that full ID.
SARIF verdicts, suppressions, baselines and empty findings never authorize forwarding.

The daemon's `Reject.reviewed` is required: the full ID of the revision the person reviewed. Only it is discarded. When
the push is no longer that revision, the reject is refused as `NewerPushWaits(name, reviewed, now)`, with nothing
discarded, recorded or told; `now` is what waits, for its own review, and is absent when nothing waits.

### Signed merge protocol

`SignedMergePrepare` and `SignedMergeMake` merge a change that waits on another machine on the computer the person sits
at. The window takes the change there with `PendingBundle` and gives it to the daemon here, which opens no gate of its
own for it. No command does the same, and neither call is ever offered to a task or over MCP.

`SignedMergePrepare` names the project, the change, the full commit reviewed, the bundle and the repository's address,
and a branch when it is not the repository's default. It signs and pushes nothing. It answers the branch and its commit,
the change's commits and files, the whole diff from the branch to the merge, the merge's message, and the keys the
person's SSH agent serves, the one their git signs with marked.

- **The address is an `https` one without a user, a query or a fragment**, and when the person's organization names a
  repository for the project, it is that one: another is `NotTheProjectsRepository`. An organization that cannot be read
  now is `UpstreamUnreadable`, and nothing is merged until it can.
- **The repository is read and pushed to with the person's own credential** kept on this computer; without a usable one
  the answer is `MergeCredentialMissing`.
- **The merge carries the name and address of the person's git**, or of their card when git has none; without either it is
  `NoAuthor`.
- **A change is shown whole or refused.** One beyond the limit is `MergeTooLarge`, and is merged with git instead. One
  that does not merge cleanly is `MergeConflict`, with the files.

`SignedMergeMake` names the preparation, both commits as they were shown and the fingerprint of one of the keys. It
signs exactly the merge that was shown, checks the signature and pushes it, only while the branch is still at the commit
shown; otherwise it is `BranchMoved` and nothing is pushed. When an answer to the push is lost, the branch is read again
before anything is said. `MergePushRefused` says why a merge is not on the branch, or that it cannot be told.

A preparation can be made once, within 30 minutes, whatever that one call answers; after that it is `PreparationGone`.
A value that is not the one shown is refused as `InvalidParameter` and leaves it standing. The daemon keeps no
preparation over its own restart.

### Comment protocol

The daemon's `Comment`, `Reply`, `Comments` and `ResolveThread` are the same three commands over the daemon's
socket, through the same intake, for the owner account alone: a task's MCP socket is never offered them,
and a task answers a thread through its mailbox. `Comment` and `Reply` take the reviewed `commit` and an
optional retry `id`, which answers the item kept first instead of keeping a second.

Each refusal has its own
error: `NoSuchPush`, `MovedSinceReview`, `AnchorOutsideBlob`, `NotARegularFile`, `FixOutsideAnchor`,
`OldSideFix`, `TextRefused(rule)`, `TooLarge(limit)`, `NoSuchThread`, `CursorRefused` and `IdReused`. A
comment or reply is kept with the push and bound to the container of the task that pushed it, so a later
task of the same name inherits no thread.

### Held-item protocol

`HeldItems`, `DecideItem` and `EditItem` are `gate held --json`, `gate decide` and `gate edit` over the daemon's
socket, over the same held items, for the owner account alone: a task's MCP socket is never offered them. `HeldItems`
answers the undecided items and those that did not arrive, oldest first, in pages; a cursor is bound to the items before it, so after a decision
among them it is refused as `CursorRefused` and the list is read again from its first page.
`EditItem` takes the item's `task`, `id`, `digest` and the new `text`, and answers the changed `item`, with
its new digest and `edited`; it is refused as `DecideItem` is, or as `TextRefused(rule)` or `TooLarge(limit)`,
and for an incoming item or a resolve as `InvalidParameter`.

Without a task, a task whose journal cannot be read, or an entry of the store that is no task's, is named
in `unreadable` and every other task's items are listed.
`DecideItem` answers nothing when decided and each refusal by its own error, `NoSuchItem`, `DigestChanged`,
`AlreadyDecided` or `Lapsed`, naming the item's id; a decision that does not fit the item's direction is
`InvalidParameter`.

`HeldItemFile`, for the owner account alone too, takes the `task` and `id` of a held comment on lines and answers the
file it refers to, on both sides, from the project's mirror:

- `commit` is the item's, `base` the commit it is compared with. Porelo keeps the base with the item when it is held, so
  a later run does not change it. `base` is absent when the push has none.
- For a comment of an outdated thread `commit` is the item's `originalCommit`, which its lines are of, and `base` is
  absent, since what that commit was compared with is not known.
- `new` is the file at `commit`, `old` the file at `base`; a side that has no file at that path is absent.
- A side carries the file's exact bytes in Base64 as `content`, up to 1 MiB, or says as `withheld` why not, and the other
  side is answered all the same:
  - `tooLarge`, also when git met its limit of memory or time;
  - `notARegularFile` for a link, a submodule, a directory or a path through a link, none of which is followed;
  - `commitGone` when the mirror no longer holds that side's commit, or, for `old`, when the base is not known, as for
    an outdated thread or an item held before Porelo kept a base.

An item `HeldItems` does not list is `NoSuchItem`, `Lapsed` or `AlreadyDecided`, a reply or a resolve
`InvalidParameter`, and a task whose mirror cannot be found or read `PlaceUnreadable`.

### Review summary

The daemon's `ReviewSummary`, for the owner account alone too, answers how much of the reviewed `commit` is
still open, as the daemon counts it: `openFindings`, `openThreads` (a resolved thread is not counted) and
one `ReviewRun` per run that reviewed the push, with its `name`, its `findings` and its `completeness`
(`complete`, `partial`, `failed` or `unknown`); a push no run reviewed answers no run, never a made-up one.
It is refused only as `NoSuchPush` or `MovedSinceReview`.

### Review limits and pagination

Every review the daemon sends (`Review`) names in `base` the full commit it was read against, "" for the whole
history, and in `baseBranch` the branch that commit was taken from. `baseBranch` is absent where the caller named
`against`, where there is no base, and where the repository's default branch cannot be told.

A review the daemon sends (`Review`) is one answer of at most 4 MiB. When the whole patch does not
fit, its `diff` ends at a file boundary, never inside a file, and its `cut` says so: how many files' patches
are shown and omitted, the omitted paths, and the `porelo gate review` command that prints the whole review
on this machine: it names the project, repository, task, the captured `--commit` and its `--against` base, so
it shows that commit after a newer push too. `porelo approve` names the same full view when it cuts its diff.

The file list, each file's rank and the log stay whole, and the ranking was made from the
whole change before anything was cut; `paged.diffNext` says where the rest of the patch starts. When the
file list, the commits or the log do not fit either, the review comes in pages: the reply holds each part's
first page, and `paged` gives each part's whole size, where its next page starts and `base`, the commit
the review was read against ("" for the whole history).

The daemon's `ReviewPage`, called with the reviewed
`commit`, `paged.base` as `against`, the `ignoreLineEndings` Review was asked with, a `part` (`files`,
`commits`, `log` or `diff`) and that position, answers the next page of exactly that review, each one
message, until a page has no `next`; the daemon keeps the newest four reviews it read for ten minutes, so a
page of one answers from it without reading the change again, and a page of one no longer kept reads it again;
a default base that moved since never changes the pages; a push that has moved since is refused as
`MovedSinceReview`, and a position no page gave as `InvalidParameter`.

Only a review whose own fields do not
fit with every part empty is refused as `ReviewTooLarge`. The gate reads a long history in windows, and the
patch and the file lists whole from the files git writes them to, however large; a review whose patch and file
lists together hold more than 256 million characters is refused naming the patch's size and how many files
changed, as is one whose commits and log together hold more than that, naming how many commits it has.

A `Review` or `ReviewPage` whose caller goes before it is answered stops: when the connection that asked
ends, the daemon ends the git programs reading that review, keeps nothing of it for its pages, and says in one
line of its log that the caller went. A caller that ends its half of the connection counts as gone, so a
script that pipes one of these calls into `porelo daemon connect` hears no answer.
`porelo gate pending --project default` lists waiting work of every repository in `default`.

### Absent mirrors

Looking at a gate only reads: for a repository this machine holds no mirror of, `gate pending` and the daemon's
`Pending` answer that nothing waits and reach no network, and `review`, `approve` and `reject` are refused, since only
a task's start makes the mirror.

### Amended approvals and host identity lifetime

A branch that was there before the task only ever takes a fast-forward: no approval and no push of an online task
carries a force option there. On a branch the gate made for the task, and in a pull request the task goes on in, an
amended commit replaces the one before it, using `--force-with-lease` on the commit the gate sent there last; on the
host's own forge the same pull request follows the amendment. Work that leaves out a commit somebody else added is
refused, even once the gate sent a commit on top of it. What was forwarded for a removed task is not a new task's of
the same name.

A refused branch **moved at the upstream**: the refusal names it and the commit it holds, nothing is replaced and the
work waits. The task finds that commit at its gate under `refs/porelo/moved/<task>`, fetches it, merges it and pushes
again; no other task is shown it. A signed approval merges onto what the branch holds and so only adds to it. Into a
checkout nothing is ever replaced, since the person may already stand on the branch.

If the forge refuses
the pull request call, the command exits non-zero and names its status and message: the push has
already happened, and approval stays pending so `gate approve --commit FULL_ID` can be retried after the refusal is resolved, with the same reviewed ID.
Complete host approvals before removing the task: removal retires its forge identity and forgets its
token.

A pending ref outlives the container, but does not keep that credential alive.

## forge

Installed adapters describe the services and functions they serve, the credential kinds they take, and their
git addresses. The project file names the instances used for git and reviews; `reviews.comments` chooses
`extended` (the default, with the message filter's inbound check) or `trusted` (format and size checks).

| Command | What it does |
|---|---|
| `porelo forge list [--json]` | Lists installed adapter descriptions, including Porelo's built-in `git`, and each refused adapter with its refusal. JSON has an `adapters` list; each row carries `adapter`, `builtIn`, `description` and, when refused, `refused`. |

The daemon's `Adapters` query also lists the instances readable project files name per service. A review instance
has `comments: EXTENDED` or `TRUSTED` and the projects using that policy. Different policies at one address are
listed separately. Descriptions and project instances are readable with the vault shut.

See [git and review instances](project-file-details.md#git-and-review-instances) for configuration.

## review

Has an agent review a pull request, and says what is open in a review and how it was decided.

### review

| Command |
|---|
| `porelo review [URL] [-P TEXT] [--online] [--agent NAME]` |

Starts a task of `default` at a pull request, typed in a checkout of its repository, and waits for the agent's end as `porelo task start` does.

- **Which pull request:** the one `URL` names, else the one open from the checkout's current branch at its central repository. Where several are open from it, they are listed with number, target, title and address, and you choose one; without a terminal none starts, exit 64, and you name the address. One opened from a fork's branch of the same name is not among them. A checkout on no branch, a branch without an open pull request and a place outside a checkout are refused in words.
- **What the agent may do:** answer threads and open new ones, and change code. Its comments wait for your release and its commits for your approval.
- **`--online`:** comments signed with the task's certified key go out at once; an unsigned one still waits. The agent may change no code then.
- **What the agent is told:** a prompt that comes with Porelo, the same for every agent. `-P` adds to it.
- **`--agent`:** as for `porelo task start`.

The task is named `review-<number>`, or the next free name after it, such as `review-7-2`. A second `porelo review` at the same pull request from the same checkout runs that task again, with the class and the rights it has. It is recognized by its recorded place and rights, not by its name. That holds while its container is still up after its run; only while its agent still works is a second one refused. `--online` at a guarded one is refused, since a task keeps its class, and so are several matching tasks, which are named.

A window does the same through the daemon. `CheckoutPullRequests` gives the pull requests open from a branch of a checkout page by page, each with the task that reviews it and whether that one works now. `StartReview` starts the review of one and answers as `Start` does, with the task's name on every answer:

- **Class:** `online: true` starts an online review, anything else a guarded one, each with the rights named above.
- **A task that reviewed it before:** runs again only when the call names its class. For the other class, in both directions, the call is refused as `ReviewKeepsClass` with the task and its class, also while that task's agent works. A task whose class cannot be read is refused either way, with an empty class.
- **The key:** an online review, a new one or one run again, ends with `certification_refused`, exit 65, when no key of yours certifies its task. A new one ends with `credential_refused` when no credential pushes to the checkout's central address over https. Nothing is made then, and the checkout is not added to `default`.
- **What was checked holds until the start:** a task that was removed, replaced or changed in between is not started; the call ends with `rights_changed`, exit 69.

Exits with the start's code; 64 for a refused request, 69 when the pull request cannot be found or read.

### review open -p

| Command |
|---|
| `porelo review open -p PROJECT (--gate-push NAME [--repository REPO] \| --pull-request URL \| --own-pull-request) [--task TASK] [--json]` |

Says what is open at one place for the asking task, and the place's decision, read anew from the gate's records at each call; it stores nothing and starts nothing. For a gate push: `OPEN` while it waits, `RETURNED` after a reject that carried open threads, `REJECTED` after one that carried none, each with the task that rejected it when a task holding `reject` did (`rejectedBy`, "by task"), `APPROVED` or `LANDED` with the commit that went and its branch, and when that decision began.

Each point is an open thread whose last item is not the asking side's: at a gate push the push's own task, or no `--task`, asks as its author and any other task as its reader; at a pull request the side is read from the task's recorded parts; with its file, line, who wrote last and when; a task's last item no certified key signed reads `task NAME, unsigned`. `--json` prints one object with the daemon's field names.

Exits 0 with the answer; 64 for no place, two places, `--pull-request` or `--own-pull-request` without `--task`, with nothing on standard output; 69 for a typed refusal, printed as `{"refused": NAME, ...its fields}`; 70 when anything else cannot be read. For a pull request, named by its https address with `--task`, the task whose run asks: `OPEN`, `MERGED` with its merge commit and the branch it went onto, or `CLOSED`, read whole through its forge's adapter at each call, with its address as `pullRequest`;

a point is an open thread whose last item is not the task's side's own (at a pull request, the instance's account), and a thread the forge marks resolved is no point; `held` counts the task's undecided items there, and `complete` is false with `RateLimited`, `PagePartial`, `PageRefused` or `Unreachable` for a short read, `JournalUnreadable` when the findings cannot be counted and `TimeMissing` for a merged or closed one while the forge answers no time for it;

an open one needs none.

A host that is no forge of this machine is refused as `UnknownForge`, an address the forge does not know as `NoSuchPullRequest`, a head the task's gate never forwarded as `HeadNotInGate` with the head, a forge without a callable adapter or token as `PlaceUnreadable` (`ForgeAdapterMissing`, `MissingForgeToken`); `--pull-request` that is not an https address exits 64. `--own-pull-request` finds the pull request open at the forge from the branch the task's start recorded, as a start at it does, and answers as `--pull-request` with its address would; none open is refused as `NoPullRequest` naming the branch. An answer at another repository than the project's, though at the same instance, is refused as `Unreachable` and no credential is asked for it. A pull request's head is fetched with the git fetch credential of the repository's instance, never with the review token; with none, the pin is refused as `MissingForgeToken` in the words of the need.

The daemon's `ReviewOpen` answers the same over the daemon's socket, for the owner account alone: a task's MCP
socket is never offered it. Every time is UTC, RFC 3339, in whole seconds. The gate keeps when it took a
task's push, in place of that task's last end, and the push's reject, approval or landing carries that
time along; an `OPEN` push's `decisionSince` is that time, never its commit's.

A review item carries the
time it was kept, and one kept before items carried a time reads as the time its push was taken. `version`
is a SHA-256 digest of the rest of the answer, so equal answers have equal versions. `complete` is false,
with `reason`, only when part of the answer could not be read: `JournalUnreadable` for a review journal
refused, `TimeMissing` for a push taken before the gate kept that time, `RecordMismatch` for a gate record
of another push or another commit than the one waiting.

A push that neither waits nor has a kept end is
refused as `PlaceUnreadable` (`NoSuchPush`), a project or repository this machine does not have as
`PlaceUnreadable` (`NotInProject`), and gate records that cannot be read as `PlaceUnreadable`
(`Unreachable`); `porelo review open` exits 70 for those.

## credentials

Which secret a destination uses, and where it lives. Nothing here prints a value.

| Command | What it does |
|---|---|
| `porelo credentials list [--json]` | Lists every entry the vault keeps and every credential record whose value lies outside it, as [one section per entry](credentials-details.md#the-listing-of-credentials), the same text as `porelo vault list`. Never a value or its length. `--json` prints every record as [one JSON array](credentials-details.md#the-listing-as-json). |
| `porelo credentials declare --id ID --instance ADAPTER@ADDRESS[/PATH] [--service S[:F,...]] --holder KIND[:IDENTITY] [--account LOGIN] --kind K [--parameter NAME=VALUE]... [--source vault\|file\|environment\|agent] [--location L] [--json]` | Records a credential and, for `vault`, stores its secret, read on standard input and never from the command line. The instance is asked whose it is first: a different login is refused and nothing is stored; where it cannot say, the record is `not confirmed`. A second credential for one need is refused naming both ids. |
| `porelo credentials sign-in --instance ADAPTER@ADDRESS[/PATH] [--id ID] [--account LOGIN]` | Signs you in at a forge instance with the grant its adapter names (a code to type in any browser, or a browser that comes back to this machine) and stores the token as a credential of yours, confirmed by the instance's own answer to whose it is. Without `--id` the credential is named `<login>-<host>`, numbered where that would repeat. The last line names the id, the login and whether the account is confirmed. The token is never printed. |
| `porelo credentials check URL [--no-connect]` | Says which credential a URL would use and, for git, reads the URL with it as a start does: a refused key, a missing repository or a host out of reach is named with its fix. `--no-connect` only says what would be used. |
| `porelo credentials forget ID` | Forgets a record. The value is left alone. |
| `porelo credentials keys` | Lists file keys and public SSH agent identities, with their fingerprints and sources. |
| `porelo credentials try-push URL --repository PATH --refspec SOURCE:refs/heads/BRANCH` | Tries only `--agent --key FINGERPRINT` or `--file PATH` with `git push --dry-run`; saves no credential and publishes no work. |

### credentials sign-in

`porelo credentials sign-in --instance ADAPTER@ADDRESS [--id ID] [--account LOGIN]` runs the grant the instance's
adapter names, in the same way `vault authorize` runs a provider's, and keeps the token as a credential. See
[A credential made by signing in](credentials-details.md#a-credential-made-by-signing-in) for what is stored.

- **Exit codes:** 0 when the credential is stored; 1 when the grant ends without a token (denied, expired,
  unreachable); 64 for an `--id` that is no id; 65 when Porelo refuses it before or after the grant (no adapter of
  that name, an adapter that serves no `sign-in`, no client id set for the instance, a shut vault, another
  credential answering the same need, an account that differs from `--account`, an instance that does not say whose
  the token is); 70 when the token was granted and could not be kept; 130 when interrupted. Whenever it exits
  non-zero, nothing is stored.
- **`--account`** names the login the sign-in must be made as; a different one is refused.
- **Last line:** `signed in  <id>  <login>  confirmed`.
- **Nothing is stored in the terminal's output:** no line carries the token, the refresh token or the device code.

### credentials trust-host

`porelo credentials trust-host HOST[:PORT] [--fingerprint=SHA256:...] [--json]`

Shows a host's keys and records the one you confirm. Name the port when its ssh is not on 22 - `forge.example.org:7999` - as the hint at a start does. `--json` answers `{"host", "keys": [{"type", "fingerprint", "key"}], "known"}`, recording nothing, or with `--fingerprint` `{"host", "recorded": {"type", "fingerprint"}}`. A host of which no key is read is exit 70 with the reason `ssh-keyscan` gave on standard error, and one that offers no key with that fingerprint is exit 70 too. On Windows `ssh` reads the keys, as `nobody`, without your keys, your agent or your `known_hosts`. A start with `--host` on a host your organization's card lists needs none of this: the card pins its key.

The daemon's answers about a host this machine never met carry its offered keys as `hostKeys`, each with `published`: `true` for a key the host's forge publishes as its own, `false` when the forge publishes only others, absent when nothing is known. Porelo asks the installed adapter that covers the host for the published keys at the forge's https address, `https://<host>/`, a second way beside the ssh connection, without a token and for at most five seconds. It asks only for a host on port 22, keeps an answer for an hour, and never trusts a key by it: you still confirm the key.

## card

A person's card says who they are and names the one key they sign, log in and certify with. It is a
YAML body - `login`, `name`, optional `email`, `key` (`ssh-ed25519`), `created`, `expires`, and `predecessor` when the
card changes the key - followed by one or two armored SSH signatures in the `porelo` namespace over the body's exact
bytes.

The first is the card's own key; a change of key is signed by the old key as well, so neither a stranger nor
the old key alone can hand an identity on. `ssh-keygen -Y verify -n porelo` checks each signature over the body too.
The email is shown as the person wrote it; nobody checks it.

| Command | What it does |
|---|---|
| `porelo card verify CARD --pinned SHA256:... [--earlier CARD]... [--krl FILE] [--json]` | Accepts the card when its key is the pinned one, or a chain of changes of key, each signed by both keys, leads back to it through the earlier cards given. A chain through a key on the revocation list (`ssh-keygen -k`) is refused; the card's own key on it is answered `revoked`. Exit 0, or 65 naming why; 66 when a file cannot be read, the revocation list included. Needs no vault, home or network. |

`--json` answers `{"login", "name", "email", "ssh", "expires", "revoked", "chain"}`: `email` is `""` when the card
has none, `ssh` the card's key, `chain` the fingerprints from the pinned key to the card's.

A host card says where a host is reached and what listens there. It is a YAML body - `host` (a lowercase DNS label),
`address`, `ssh_port`, `ssh_host_key` (an OpenSSH public key line, `ssh-ed25519 AAAA...`), and `services`: a list of
`{name, port, opens}`, every port a plain number from 1 to 65535, and a service the
card does not offer left out - followed by one armored SSH signature in the `porelo` namespace, the host admin's.

The
body names no signer: whoever reads the card names the key they trust for the host admin.
`address` is a host name or an IP address written one way only: IPv4 as four decimal parts with no leading zero,
IPv6 without a zone, brackets or IPv4 part; a name whose last label is digits or `0x` hex is refused, since a resolver
reads it as an address.

An RSA `ssh_host_key` has at least 2048 bits.

| Command | What it does |
|---|---|
| `porelo card verify-host CARD --signer SHA256:... [--json]` | Accepts the card when the key with that fingerprint signed it and nothing else; `services` holds only what the card offers, and the text says `no services` when it offers none. Exit 0, or 65 naming why - a bad signature, another signer, a host name that is not a lowercase DNS label, a field missing or a port of a service it offers; 66 when the file cannot be read. Needs no vault, home or network. |

### card make-host

| Command |
|---|
| `porelo card make-host --host NAME --address ADDRESS --ssh-port PORT --ssh-host-key FILE [--service NAME=PORT:OPENS]... (--key FILE \| --agent-key FINGERPRINT\|PUBFILE)` |

Writes a host card to standard output, signed with the host admin's key: run on their own machine, since nothing on the host holds it. `--ssh-port` is the host's own SSH port; the host serves its services on sockets only, so each `--service NAME=PORT:OPENS` (repeatable, at most 16) is one local end a person's tunnel forwards: `NAME` a lower-case word the host chooses, unique on the card (the name `porelo service connect` takes), `PORT` the local port, unique too, and `OPENS` what a person's machine does with it, one of `browser`, `git`, `messaging` or `telemetry`, the host's collector of traces, measures and log lines. A card with none lists no service. A name, port or `OPENS` that is none is wrong use (64); `--ssh-host-key` is the host's `.pub` file, its comment dropped; `--key` an unencrypted Ed25519 OpenSSH private key file; `--agent-key` instead signs through the ssh-agent `SSH_AUTH_SOCK` names, with the Ed25519 key of that `SHA256:` fingerprint or of that `.pub` file, reading and writing no private key file.

Either way the card is the same bytes. Each key file is read only as a regular file of at most 16 KiB, never through a symbolic link. Exit 0; 64 unless exactly one of `--key` and `--agent-key` is given; 65 naming why, and with `--agent-key` naming the key's fingerprint when no agent answers, it does not hold the key, the key is not Ed25519 or the agent does not sign; 66 when a file cannot be read.

`--json` answers `{"host", "address", "ssh_port", "ssh_host_key", "services": [{"name", "port", "opens"}], "signed_by"}`, the ports as numbers, `signed_by` the signer's fingerprint.

## identity

The person's own card, kept at `$XDG_CONFIG_HOME/porelo/identity/card` with its key's line beside it as `key.pub`.
No private key is read, written or kept by Porelo: every signature is the agent's, the one `SSH_AUTH_SOCK` names, but
a backup key's, which `ssh-keygen` makes into a file and signs with, asking its passphrase on the terminal itself.
These verbs act on the organization `organization.yml` names, through its store.

Contacts are `{"login", "name",
"email"}` from the accepted cards, `name` and `email` `null` where none says them. Every `--json` answer carries
`revision`, the state it rests on, `null` when nothing was accepted yet. A typed refusal is one line `{"reason", "words",
"revision", ...}` on stdout, `words` also on stderr, with the exit codes of `org`, and for a change `no-key` (69) when
the agent does not serve or does not sign with the key.

Text passes the same printable filter as every answer; the
card's text keeps its line ends.

A change of key is kept as an operation at `$XDG_STATE_HOME/porelo/identity/ops/ID.json`, owner-only, before the
new card is filed, so a run stopped half way is read back by its id, never made again. The card is kept here as the
person's own once the store took it. Before each push the record is marked, and only an answer that says nothing was
pushed clears the mark: a refusal of the first try, whose record goes, or a fetch that failed, whose record stays
unmarked.

A later state of the store clears nothing, since a forge may serve an older state again, so a marked record is
never deleted on the store's word. After `cannot-say` or `failed` the same id goes on with the same card; a local write
failing after the push is 70 `failed` with the `id`, and the same id finishes it.

The same id again answers that change
with `again: true`, whatever key is named and although the store moved on. A new id with another key replaces a
pending change that reached nowhere, and is 65 `exists`, naming the id, for one whose card stands in the organization or
that is marked and hands on from the card kept here: go on under that id, or with `identity revoke --lost`, which retires
every record that hands on from the key it replaces, marked or not, and names their ids under `retired`.

The `identity` and `ops` directories are set `rwx------` whatever the umask, and refused when one of them, or a
directory between them and `$XDG_CONFIG_HOME/porelo` or `$XDG_STATE_HOME/porelo`, is a link or another account's;
this is checked before the card or a record is read, too (66).
A record is taken only when its `id` is its file name and its card verifies, is of the keys it names and of the
login whose card is kept here; else 66 `operation-damaged`.

Every card made is checked as `card verify` checks it
before it is kept or filed. Backup owners are never named in `who_may`. No URL is printed or kept with its user part:
in each word holding an `@`, all up to its last `@` is left out but for a `scheme://` it begins with, so a mail address
keeps only its domain.

### identity show

`porelo identity show [--json]`

Answers the card kept here and where it stands, public values only:

| Fields | Meaning |
|---|---|
| `login`, `name`, `email`, `fingerprint`, `key`, `created`, `expires` | Public card values; email is `null` when absent. |
| `days_left`, `renew_due` | Days left, negative once past the end; renewal is due from 7 days before the end. |
| `predecessor`, `card` | The previous key's fingerprint or `null`, and the card's text as kept. |
| `card_file` | The full path of the kept card's file. |
| `agent`, `agent_holds_key` | Agent state: `holds`, `not-held` when an agent answers without the key, or `absent` when none answers; whether it holds the key. |
| `revoked` | The key is in `$XDG_CONFIG_HOME/porelo/revoked.krl`, or the organization says it is revoked. |
| `card_refused` | `null`, or why the card does not verify, as `card verify` says it. |
| `organization` | None, or one `{address, filed, why, revision, stale, may_file, who_may}`. |
| `forge` | `{login, key_listed, keys_url, account_url}`, or `null` with no organization; `keys_url` is the page of the account's public keys and `account_url` the page where the forge adds an SSH key, each as an installed adapter for its host declares it, and `null` when none does. `key_listed` is asked of the forge, and is `null` when it could not be asked or the state is stale. |
| `pending` | Each unfinished operation as `{id, action, fingerprint}`, naming the new key's fingerprint, except a lost key's card an owner accepted. Unreadable records are left out. |
| `sole_without_backup` | Each place the person alone holds without a backup key, as `{role: organization-owner\|host-admin, scope: {kind: organization\|host, name}}`. |

Organization `filed` states:

- `done`: its accepted, trusted card is this one.
- `pending`: first seen, or another key's card is accepted.
- `key-changed`: the login held this card's key before; it was changed on another computer. Nothing here is to be filed:
  open the database of the new key and run `porelo setup --organization ADDRESS` again.
- `refused`: refused with `why`.
- `absent`: no card of this login.

`stale` means the store was out of reach and this is the last state.
For a card with no predecessor over another key's accepted card, a lost key's, `may_file` is `false` with `who_may`; only an owner files it.

Exit 0; 65 `no-identity` when no card is kept here; 66 for a card or revocation list that cannot be read; 69 `cannot-say` when the store is out of reach and no state was read yet; 65 `refused-state`.

### identity keys

`porelo identity keys [--json]`

Lists the keys the agent serves, in its order, as `{"revision", "stale", "keys": [{fingerprint, key, comment, usable, reason, key_listed}]}`: `key` without its comment, `usable` when `identity create --key` would take it, else `reason` `key-not-ed25519`, `revoked` or `key-on-another-card` (with `login`: the organization holds an accepted card of that login with the key, any login but the kept card's). `key_listed` is asked of the forge for the kept card's login; `null` without a card, an organization, or on a stale state.

Exit 0; 69 `agent-absent` when no agent answers, on Windows also when the agent's service is stopped or missing; 66 for the kept card or the revocation list that cannot be read, a linked or foreign directory on the way to one included.

### identity propose

`porelo identity propose [--forge URL] [--json]`

Proposes login, name, optional email and an Ed25519 signing key from Git, the agent and the forge, with each source, missing fields, ambiguities, notes and an `ssh_add` line when needed. Writes nothing and asks no question. Without a vault on the machine it asks neither Git nor the forge and exits 77, with `--json` as `forge-token-needed`: it says to sign in to the forge in the browser, read the login there and name it with `porelo identity create`. With a vault that is locked it proposes what it finds without the vault's token. SSH discovery checks only Porelo’s confirmed host keys, with strict checking and batch mode, on the organization’s configured SSH port (otherwise 22).

An unknown or changed host key leaves the login missing and is explained in `notes`; only an unknown key gets a `credentials trust-host` instruction. `ready` means login, name and a unique key in the agent are found. The forge is the one `--forge` names, else the organization’s; with neither, or with a bad option, the exit is 64 `usage`; 69 `cannot-say` when the organization's forge adapter is missing or several fit. A noreply address that Git holds is replaced by the forge profile’s email when it has one. Exit 0 even when the forge cannot answer.

### identity create

| Command |
|---|
| `porelo identity create --login LOGIN [--name NAME] [--email EMAIL] --key FINGERPRINT\|PUBFILE\|--keepassxc DATABASE [--entry GROUP/NAME] [--id ID] [--base REVISION] [--json]` |

Makes the first card for a key the agent serves, named by its fingerprint or its `.pub` file, signed through the agent and valid 30 days from today (UTC). With an organization the first card is kept before filing through its store; a refused push names `porelo org join`, and answers `{"revision", "id", "again", "login", "fingerprint", "key", "card", "agent": "holds", "forge", "next": []}`.

The store takes a first card only for a key the forge lists: 65 `not-allowed` otherwise, so the key goes on the forge first. With no organization, or one whose repository holds nothing yet, it is kept here, `revision` and `id` `null`, `next` `["setup"]`, or `["org create"]` when one is named; a repository that holds nothing although this machine read a state of it is 69 `cannot-say`.

A card so kept, of the same login and key with `--key`, is filed as it is once one is named. The same `--id` with `--key`, the same login and name, and a card kept that the organization holds as it is or nobody was asked to file, answers as made, `again` `true`.

Where the organization accepted a card of the login, no new one is made:

| The accepted card, and what is named | Answer |
|---|---|
| Of the key named with `--key`, which the agent serves | That card is kept here and nothing is filed: exit 0, `again` `true`, name and email the card's. `--name` is not needed. A card of the same key that is kept here already and ends later stays. The same `--id` answers the same card again, also after a renewal. |
| Of another key, or `--keepassxc` is given | 65 `exists`, with `fingerprint` of the card's key and the next step in words. No key is made. |
| None: nobody vouched for it, or it is refused or revoked | As for a login without a card; `--name` is needed, 64 without it. |

After `identity revoke --lost` here, `--key` with the new key answers the card that waits for an organization admin and files nothing.

Exit 65 with `identity-exists` (another card is kept), `key-not-ed25519`, `revoked` (with `who_may`, the owners) or `key-on-another-card` (with `login`); 69 `no-key` when no agent answers or it does not serve or sign with the key; with `--keepassxc` the refusals of a new key made into KeePassXC below, and a refusal of the store after it was made names its `entry` and `fingerprint`, to go on with `--key`.

64 for a login, name or email a card does not take, or both ways at once.

### identity renew

`porelo identity renew [--id ID] [--base REVISION] [--json]`

Gives the card a new term of 30 days from today (UTC), with the same key: signed through the agent and filed through the store, under the id given or one made as `ren-<UTC date>-<n>`. A card past its end may be renewed. On a machine without an organization the new card takes the place of the one kept here and is filed nowhere: `revision` is `null`, and so is `id` when none was given; 65 `moved-on` when the card kept here or the machine's organization changed meanwhile. Answers `{"revision", "id", "again", "of": "organization", "action": "renew", "fingerprint", "expires"}`. Exit 78 `no-organization` for a renewal begun for an organization this machine no longer names; 69 `cannot-say` when the store is out of reach and `no-key` when the agent does not serve the key; 65 `moved-on`, `exists`, `revoked` (with `who_may`), `no-identity`; 66 `operation-damaged`.

Where the organization's accepted card has the same login and key and ends later, it was renewed on another computer: `identity show` and `identity renew` keep that card here first, unless this machine's organization or its card was changed meanwhile.

Where the key was changed on another computer, `identity renew` ends with 65 `key-changed`, with `fingerprint` of the key the organization has now: nothing is signed and no operation is kept.

What the key signed under its earlier card stays signed: a renewal moves the end of its term, and a lapse between two cards signs nothing.

### identity rotate

| Command |
|---|
| `porelo identity rotate --key FINGERPRINT\|PUBFILE\|--keepassxc DATABASE [--entry GROUP/NAME] [--id ID] [--base REVISION] [--json]` |

Changes the card's key to one the agent serves, named by its `SHA256:` fingerprint or its `.pub` file: a new card valid 30 days, signed by the new key and the old, both through the agent, and filed through the store, under the id given or one made as `rot-<UTC date>-<n>`. An owner's change is two commits in one push: the old key signs `owners.yml`, the new key the card.

Answers `{"revision", "id", "again", "of": "organization", "action": "rotate", "fingerprint", "predecessor"}`, the fingerprints the new key's and the old one's. Exit 78 `no-organization`; 69 `cannot-say` when the store is out of reach and `no-key` when the agent serves either key not; 65 `moved-on`, `exists`, `revoked` (the old or new key; with `who_may`), `key-not-ed25519`, `key-on-another-card` (with `login`), `no-identity`; 64 when the key is the card's own or the use is wrong; 66 `operation-damaged`.

No KeePassXC entry is made for a change refused before it could be signed.

### identity revoke

| Command |
|---|
| `porelo identity revoke --lost [--login LOGIN] --key FINGERPRINT\|PUBFILE\|--keepassxc DATABASE [--entry GROUP/NAME] [--dry-run] [--id ID] [--json]` |

Replaces a lost or stolen key: a new card signed by the new key alone. It files nothing: the store takes no such card from the person. `--login` is needed only where no card is kept here: the organization's accepted card of that login is the one replaced; 65 `no-identity` without it or without such a card, and 64 when a card of another login is kept or `--id` names a replacement of another login. It answers `{"revision", "stale", "id", "again", "action": "revoke-lost", "fingerprint", "predecessor", "card", "plan": {"who_may", "accepted_with", "order"}, "retired"}`, `retired` the ids of the changes that handed on from the replaced key, whose records go, `who_may` the owners who may accept it with `porelo org person replace LOGIN --card FILE`, and the card is kept here.

The order matters: **a backup key works only while the old key is still on the forge, so first the backup, with `identity backup-key --use`, then the key off the forge; after that only an owner's `org person replace` helps.** It is never refused for a pending change: a rotation that reached nowhere goes, unless it is marked, when its record stays; one that reached the organization has its card stand, and the new card is made against it.

A store out of reach answers on its last state, `stale: true`; with none, 69 `cannot-say`; with no organization, `revision` `null` and no owners. `--dry-run` keeps nothing and answers `{"revision", "stale", "plan", "hosts", "sign_ins"}`: each host the login is on, its vault made again (`"vault": "reset"`), and the vault entries whose sign-ins are lost with it (entry names only; none are known here yet).

The id is made as `lost-<UTC date>-<n>`. `--dry-run` with `--keepassxc` makes no key.

### KeePassXC key creation

`--keepassxc DATABASE [--entry GROUP/NAME]` on `identity create`, `rotate` and `revoke --lost`

KeePassXC is taken from one place on each system, since it gets the master password, and never searched in `PATH`; nobody else may be able to change it there:

| System | Place | Who else may write on the way to it |
|---|---|---|
| Linux | `/usr/bin/keepassxc-cli` and `/usr/bin/keepassxc` | nobody but root |
| macOS | `/Applications/KeePassXC.app` | the administrators of the Mac |
| Windows | `KeePassXC` in the program folder Windows itself names | the system, the administrators and Windows' installer |

One that lies elsewhere is not used: give `--key` with a key your ssh agent serves already.

First reads what it needs, changing nothing and before any password: that this KeePassXC starts and has its SSH agent extension, that its settings turn the agent integration on (settings not found are said and do not refuse), and that it runs. On Windows its settings must also choose *Use OpenSSH* and not *Use Pageant*, and the service *OpenSSH Authentication Agent* must run, which an administrator switches on. A KeePassXC of another account signed in at the same time counts as running there; yours is then opened with the database, for you to unlock.

What is missing is refused as `key-store-not-ready`, each with its next step. It then makes the new Ed25519 key in memory and adds it to the KeePassXC database with `keepassxc-cli`: an entry (default `porelo-<login>-<UTC yyyyMMdd-HHmmss>` at the database's root) with the private key as the attachment `id_ed25519` and the agent settings as `KeeAgent.settings` (added to the agent when the database is opened or unlocked, removed when it is locked, never saved to a temporary file).

Each attachment reaches `keepassxc-cli` on a pipe, read as `/dev/fd/3` and `/dev/fd/5`: the key never in a file or an argument, the settings, no secret, in an argument to the shell. The master password is asked once, on your terminal, by the shell Porelo starts for this, which gives it to each `keepassxc-cli` on a pipe; the Porelo process never holds it, and it is on no command line.

Windows has neither that shell nor such paths. There the Porelo process asks for the master password itself, without showing it, holds it for the seconds of its calls and gives it to each `keepassxc-cli` on standard input. The key and the settings go over a named pipe of a random name that only your account may open; the key is made only once the `keepassxc-cli` Porelo started has opened it.

Porelo then forgets the key and waits for the agent to serve it: the one `SSH_AUTH_SOCK` names, on Windows always Windows' own, whatever that variable says. KeePassXC loads an entry added while its database is open only once that database is unlocked again, so when the agent has not served the key after 3 seconds, Porelo locks every database the running KeePassXC has open (`keepassxc --lock`; the others stay locked until you unlock them), asks it to show the database, says so on your terminal and waits up to 60 seconds for you to unlock the database in KeePassXC's window; a KeePassXC that is not running is not started, and the answer is `key-not-served` at once.

Then it makes and signs the card through the agent as for `--key`. The answer is the verb's, with `"entry"` and `"agent": "holds"`. Exit 64 `no-terminal` where standard input or standard error is no terminal this account can open, `terminal-not-yours` on another account's, under `su` or `sudo -u`, both before `keepassxc-cli` starts, `no-password` when a prompt waits 120 seconds, and for an entry path with an empty part or a leading `-`;

65 `key-not-in-agent` when no agent answers (nothing is made), `key-store-missing` without `keepassxc-cli`, `key-store-refused` when it refuses (a wrong password, an entry that exists, no database at that path; nothing is kept here), and `key-not-served` with `id`, `entry` and `fingerprint` when KeePassXC took the entry but its agent did not serve the key in time (the database not unlocked in time, or its SSH agent integration off;

at once when KeePassXC is not running; the words say which): the entry is kept and no card made; ask again with that `--id`, which makes no second key, asks for no password and answers the first run's entry, or name the key with `--key FINGERPRINT` once the agent serves it.

An entry made whose attachment is then refused is removed, to the database's recycle bin if it has one, where the private key stays until the bin is emptied; the answer says which, or that it is left for you to remove. KeePassXC from the deb `keepassxc-full`; the snap cannot reach the agent socket under `/run/user`.

KeePassXC takes the key out when the database is locked; after KeePassXC ended without locking it, `ssh-add -d FILE.pub` with the key's public half in a file does so, and `ssh-add -D` takes out every key.

### identity backup-key

| Command |
|---|
| `porelo identity backup-key (--organization \| --host HOST) (--out FILE \| --use FILE --card NEW_CARD) [--base REVISION] [--id ID] [--json]` |

A second, offline key for an owner's place or a host admin's. `--out` runs `ssh-keygen -t ed25519 -f FILE` on the terminal, which asks the passphrase twice and writes the file for your account alone; FILE and `FILE.pub` must not exist, unless the same `--id` asks again, when the public half is read from FILE. On macOS and Windows it is the system's own `ssh-keygen`, by its full path, and refused (65) where another account could change it. It is filed through the store, signed by the person's key through the agent, and answers:

| Response |
|---|
| `{"id", "scope": {"kind": "organization\|host", "name"}, "fingerprint", "file", "revision", "again", "of": "organization", "pushed": true}` |

A file whose key was refused is removed; after `cannot-say` or `failed` it stays, and the same id files it. Every answer and refusal names the `id`, a made one (`bk-<UTC date>-<hex>`) on stderr too, so a retry can name it.

Asked again under an id that made another change, a file whose key the place does not hold, or a card that does not stand, is 65 `exists`, the file left as it is; so is a card that stands by a change this backup key did not make.

`--use` reads the public half from the file's clear part and replaces the person's key by `NEW_CARD`'s, a card of the same login, signed with the file through `ssh-keygen`, which asks the passphrase; for the organization's place the new key signs the card, so the agent must serve it.

It answers `{"id", "scope", "revision", "again", "of", "pushed", "replaced", "by"}`. It works only while the old key is still on the forge. Exit 65 `not-allowed` (the person does not hold the place, or the file's key backs none of it), `exists` (a backup key is there already), `revoked`, `moved-on`, `file-exists`, `no-terminal`, `card-login`, `not-the-backup`, `wrong-passphrase`; 66 `not-found`; 69 `no-key` or `cannot-say`; 78 `no-organization`.

A person may hold a backup key whether others hold the place or not.

## org

[Who may do what](roles.md) in it. The organization comes from the repository `organization.yml` names; `porelo setup` writes that file. Each
command that makes a decision fetches and walks what is new first. `org` and `project show` instead answer from the
checked state kept here, with `stale: true`, and refresh separately after answering, including after a cached refusal.

Their `checked_at` is the last complete check's UTC timestamp and `age_seconds` its nonnegative age; both are `null`
for an older record with no check time. With no usable kept state they fetch and check before answering. Add
`--refresh` to wait for a freshly checked replacement answer;

an incomplete or failed check stays stale. An interface
can render the first answer and then replace it with the `--refresh` answer, using `stale` until that completes.
`stale_why` says why an answer is stale, `null` when it is not: `{"cause", "said", "at"}`, `cause` one of `kept` (the
state kept here, a check runs after the answer), `host-key` (the forge's ssh host key is not trusted here), `key-refused`
(the forge refused the key or credential offered), `no-network`, `timeout`, `unreachable`, `not-allowed` (the forge
says that you may not read the organization's repository), `missing-or-not-allowed` (it finds none, or does not say that
you may not read it), `incomplete` (the check could not judge everything new), `forge-token-needed` (the first check on this machine has no token, below) or `failed`;

`said` is git's own lines, never what the forge said through it, or
`null`.

For `incomplete` and `forge-token-needed`, `said` is where the check waits and what for, in Porelo's own words, as
`waits at <short commit>: <what> (<why the forge could not say>)`: the founder's ownership or key, whose card it is,
or a signer's card not vouched for yet; the part in brackets is one of `no answer`, `rate limited`, `another status`,
`an answer that does not read`, `no token for the organisation's members` or `the token cannot see the organisation's
members`, and is left out when the forge was not asked. The same words are among the `warnings`. `at` is when the
check was tried.

A kept answer gives the cause of the last display refresh that failed after
its check. A stale `project show` answers its repositories `cannot-say` with a `why`.
A cached project answer uses no old signing key to judge newly fetched project content: use `project show PROJECT
--refresh` for its repository details. Refresh failures are recorded in `$XDG_STATE_HOME/porelo/organization/refresh.log`;
`porelo org --refresh` asks again in the foreground. Each line of that log begins with the time it was written in
UTC, `entry=` and the name of the credential entry the fetch was lent (`none` when nothing was lent), `forge-entry=`
and the forge token's entry when the forge was asked who holds which key, and `cause=` with Porelo's own word for the
outcome: a cause above such as `key-refused` or `no-network`, `timeout` when the refresh ran past its limit, `failed`,
or `unknown` when none is known; then Porelo's own message. No line holds a credential's value or the forge's words.

### The number of a project's repositories

Each row of `projects` in `porelo org` has `repositories`: `{"count", "read_at", "cause"}`. `count` is how many
repositories `project show` names for the project, `null` when that is not known, and `read_at` when it was read. `cause`
is `null` after a successful read and otherwise says why the number is missing or was not renewed.

`porelo org`, with `--refresh` or without, answers them from a record on this computer and asks no forge for them.
`porelo org --repositories` checks the organization as `--refresh` does and then reads each project's own repository with
your own access, eight at once and each at most every ten minutes, times `limits.polling`, whether that read succeeded
or not. All reads together end after 20 seconds, times [`limits.services`](configuration.md). Where the organization is
not reached, no project is read. The option takes a token as `--refresh` does. `project show` renews a project's number
whenever it reads the project.

| `cause` | Meaning | A number read before |
|---|---|---|
| `not-allowed` | The forge says that you may not read the project's repository. | is dropped |
| `missing-or-not-allowed` | The forge finds no such repository; several, GitHub among them, say the same of one you may not read. | is dropped |
| `refused` | The project's file is not to be believed; `project show` says why. | is dropped |
| `not-opened` | No repository is filed for the project. | there is none |
| `not-read-yet` | It was not read on this computer yet. | there is none |
| `host-key`, `key-refused`, `no-network`, `timeout`, `unreachable` | The forge was not reached, as in `stale_why`; `timeout` also when the reads' common limit ended this one. | stays, with its `read_at` |

### When the organization cannot be reached

Other reads that cannot reach the store answer the last state trusted, with
`"stale": true` and exit 0, or `cannot-say` (69) when it has none. No security check rests on a stale state. `--json` answers one
object in `snake_case`, with `revision`, except for the card proposal shapes below; a refusal is one line `{"reason", "words", "revision"}` and `words` on standard error too,
and a `by-hand` refusal adds `entry`, the YAML a person writes into the file, when there is one.

A computer without Git, or without the `ssh-keygen` Git checks signatures with, exits 69 `git-missing` as soon as the
organization's repository is to be read, and `words` name what to install.

An `https` address the forge shows to nobody without a login exits 77 `address-needs-ssh` on a machine without a vault,
as long as nothing is known of the organization yet; `setup --organization` answers the same, before `exists`, and writes
nothing. The
refusal adds `address`, the same repository's address for ssh, or `null` where the `https` address names a port, which
says nothing of the port ssh listens on.

The first read of an organization on a machine takes a token: the forge says who owns the organization to nobody
without one. Without a token `org` answers with exit 0 and `stale_why.cause` `forge-token-needed`, and `setup
--organization` exits 77 `forge-token-needed` and writes nothing. Both take the token for that one read, in a terminal,
ask for it only once the read waits for it, and keep it nowhere: `--ask-token` asks for it, `--token-from-keepassxc FILE` reads the password of the entry
`forge-central-token` at the top of that KeePassXC database. `keepassxc-cli` asks for the database's master password
itself, and Porelo never holds it. It is taken from one place on each system: `/usr/bin/keepassxc-cli`, on macOS
`/Applications/KeePassXC.app`, on Windows the folder `KeePassXC` in the program folder; one that another account may
change is refused. With `org` both options go with `--refresh`. Without a terminal on standard input and output, with
both options, or with what is no token, the exit is 64 `usage`, and 64 `no-token` where none was given: an empty line,
or an entry without a password; where KeePassXC gives none, 69 `cannot-say`. Later reads
need no token for this.

A change judges the organization from its founding on, so on a machine without a vault every change of a private
organization takes the token, not the first alone: each change `org` and `project` file in the organization, and
`identity create`, `renew`, `rotate` and `backup-key`; so does `org create`. All of them take the same two options, ask at
most once, and only where the forge waits for a token; a public organization's change asks for nothing. Without the
token they exit 77 `forge-token-needed` and push nothing. A token goes to the forge of the one organization it was asked
for: where the settings name another by the time it is given, the command exits 65 `moved-on` and does not send it there.
`identity revoke` takes the options for what it reads. `project sign` and `project sign-repository-file` change a
project's own repository and refuse them as `usage`.

What needs a forge token that only a vault holds is refused on a machine without a vault: `project create-repository`
and `org project add --create-repository` with 77 `vault-shut` where the repository has to be made,
and `org join`, `org person proposals`, `accept` and `decline`, which use the forge with your own token, with 69
`cannot-say`.

A cached refusal also
carries `stale`, `checked_at` and `age_seconds`; an unknown check time is explicit in text too. It
exits 64 `usage`, 65 `not-allowed`, `refused-state` or `by-hand`, 66 `not-found`, 69 `cannot-say`, 70 `failed` and 78 `no-organization`.

Once `organization-admins.yml` exists, the roles below apply. Before it exists, owners do the Organization Admin's work;
project and machine admins keep their earlier rights to name admins. An owner who is not listed does none of the Organization
Admin's work. A person holding more than one role may exercise each of them.

| Command | What it does |
|---|---|
| `porelo org [--json] [--refresh\|--repositories [--ask-token\|--token-from-keepassxc FILE]]` | Answers the organization: `name`, `kept_in`, `vouched_by`, `revision`, `stale`, `checked_at`, `age_seconds`, `me` (`null` for a person with no card), `owners`, `organization_admins` (a list of logins, or `null` before the list exists), `people`, `projects` (each with [the number of its repositories](#the-number-of-a-projects-repositories)), `hosts`, `warnings`, `refusals`, `sole_without_backup`, `forge` (the host its repository lies at), `forge_name` (the name to show for that forge, such as `GitHub`, or `null` where no installed adapter names that very host). `me.organization_admin` is a boolean saying whether you do the Organization Admin's work. `vouched` is what the identity source says on a fresh check, and `cannot-say` on a kept answer; `cannot-say` is never read as yes. |
| `porelo org card LOGIN [--json]` | Answers a person's card as filed, whole, with `state`. |
| `porelo org host-card HOST [--json]` | Answers a host's card as filed, whole. |
| `porelo org signers --state FILE --project PROJECT --json` | Builds from the state `org fetch` answered a project's `signers` and `certifiers`, in allowed signers format: only the keys in force, each until its card ends, and a locked member's not at all. |
| `porelo org add-read-key --settings FILE --key FILE --json` | Adds a host's read-only deploy key to the organization's repository, with the host admin's token on standard input and nowhere else; the token is not kept. Asked again it answers `added: false`. A key the repository holds with write access is `not-allowed`. `revision` is the forge's word for the latest commit, or `null`; nothing is judged by it. |
| `porelo org create ADDRESS [--forge-adapter NAME] [--id ID] [--replace]` | Fills an organization's repository, which you make on the forge first, empty, and makes you its first owner and lists you as its first Organization Admin; this machine then answers from it. A machine holding another organization answers `exists`; `--replace` puts this one in its place, as `setup --replace` does, and only once it is filled. Your key must stay on the forge until a card is handed on, so keep a second owner or a backup key. |
| `porelo org owner add LOGIN`, `porelo org owner remove LOGIN` | Changes who owns the organization: an owner alone. A write, like every one below: `--base REVISION` refuses a store that moved on, `--id ID` names the change, and asked again it answers `again: true`, `--json` answers `revision`, `id`, `again` and `of`. After 69 or 70 keep the id, since the change may have been made. |
| `porelo org admin add LOGIN`, `porelo org admin remove LOGIN` | An owner adds or removes an Organization Admin. `exists` for one already listed, `not-found` for one not listed, and `not-allowed` for anyone but an owner. Removing the last leaves an empty list; owners no longer do that work until one is listed again. |
| `porelo org person accept LOGIN [--json]`, `porelo org person decline LOGIN [--json]` | On a fresh read requires an organization admin (an owner while `organization-admins.yml` is absent) whose trusted, unrevoked key is in the agent. Accept judges again, refuses anything not ready, then pushes the person's commit unchanged to main as a fast-forward with `--force-with-lease` on the tip judged. Main moving meanwhile refuses the push. If the forge has not marked the pull request merged, it is closed with an acceptance comment. Decline closes with a comment. JSON is `{"state": "accepted" or "declined", "pullRequest": URL}`. |
| `porelo org person revoke LOGIN`, `porelo org person replace LOGIN --card FILE` | Withdraws a card, by its person or an Organization Admin, which revokes its key so that coming back takes a new one; or puts a new card in place of a lost key's, by an Organization Admin. Before the list exists, an owner does that work. The only owner's card cannot be withdrawn: replace its key from a backup, or name another owner first. |
| `porelo org host add HOST --admin LOGIN`, `porelo org host remove HOST` | An Organization Admin adds a host with its first Machine Admin. An Organization Admin or that host's Machine Admin removes it. Before the list exists, owners add and remove hosts. |
| `porelo org host change HOST [--address A] [--ssh-port P] [--host-key K] [[--service NAME=PORT:OPENS]... \| --no-services]]` | A Machine Admin files the host's card, signed through the agent; fields not named stay as they are. The Organization Admin role grants no right here. The `--service` entries named replace the card's whole list, none named keeps it, and `--no-services` takes every service off the card (named together with `--service` it is wrong use). |
| `porelo org host admin add HOST LOGIN`, `porelo org host admin remove HOST LOGIN` | Once the list exists, an Organization Admin adds or removes a host's admins; a Machine Admin cannot. Before it exists, a Machine Admin does this. The last admin stays. A removed admin's backup keys go with them. |

### org leave

`porelo org leave [--base REVISION] [--id ID] [--json]`

Withdraws your own card, removes your owner entry and, only as an owner, your Organization Admin entry. Signs the admin removal before the owner removal and the card removal last, then pushes all commits together against the exact base read. A concurrent change refuses the whole leave. The last owner is refused with `last-of-its-kind` (65), naming other Organization Admins as candidates, else people with trusted cards.

Host admin and project admin/developer entries stay written and grant nothing once the key is revoked; an Organization Admin can tidy them. An Organization Admin who is not an owner also leaves their organization-admin entry written. After the push stands, forgets this machine's organization settings and kept state; your own checkouts stay. JSON answers exactly `{"organization", "login", "left": [roles], "stillListed": [{"file", "role"}], "forgotten": true}`. `left` names the removed role entries: `owner`, `organization-admin`; `stillListed` uses `organization-admin`, `host-admin`, `project-admin`, `developer`.

An interrupted leave keeps its original id, base and answer locally: run `org leave` again to finish it before setting up another organization. Refusals use the usual `reason`, `words`, `revision` and exit code.

### org fetch

`porelo org fetch --host HOST --settings FILE --ssh-key FILE --known-hosts FILE --pin FILE [--since REVISION] --json`

Run by a host as root, with no home, vault or person. Fetches with the host's read key alone, against the forge's pinned host key, judges by the same rules as a person's machine with the forge's public key list asked anonymously, and answers `revision`, `host_card`, `admins`, `persons` and `projects`. `refused-state` for anything older than `--since` or a change of the host's files not signed for the pin; `cannot-say` when it cannot be reached, never a stale state. A person's first card the forge cannot say of waits, and the answer stays at the earlier revision.

### org remove-read-key

`porelo org remove-read-key --settings FILE --key FILE [--json]`

Removes the host's read-only deploy key from the organization's repository, with the forge token on standard input as for `add-read-key`; the token is not kept. This is the organization's key, removed at a host's down or when it carries nothing any more; the host deletes its own per-repository keys itself. Matches the key's type and base64, ignoring its comment. Answers `revision` and `removed: true` or `false`; a key not there is no error. Text says "Removed." or "It was not there." `revision` has the same meaning as for `add-read-key`.

### org create

`porelo org create ADDRESS --check [--forge-adapter NAME] [--replace] [--json]`

Says what founding at this address needs and how each need stands, by the calls the founding makes, and answers 0 whatever it finds. It changes nothing on the forge and nothing here, except that an empty state directory may appear on a machine that had none. Each need in `needs` has a `name`, a `state`, `words` and a `next` step.

A state is `ready`, `missing`, `cannot-tell` or `not-known-until-created`, and `ready` in the answer is false only for a `missing` one. The names are `this-machine`, `forge-adapter`, `card`, `key`, `token`, `token-reach`, `owner`, `key-listed`, `host-key` (an ssh address only), `repository`, `empty` and `push`. `key-listed` says whether the key is listed to log in or to sign with. `token-reach` says whether the token may do what a move asks of it in the organization: read its members, make a repository and add a host's read key (administration), push and fetch (contents), and change a workflow file (workflows).

`token` is looked for as the founding looks for it, so it is `missing` only where the founding would stop for it. Its `next` is a whole `porelo credentials declare` command that takes the token on standard input, after `porelo vault init` where this account has no vault; once it has run, the check finds the token. A token the forge refused, or one whose value cannot be read here, is replaced under its own id; any other credential is kept. Beside a login declared for git's `fetch` at the organization's repository itself no token can win, so `next` then says to declare that login without `--service`, which leaves room for one. `token-reach` asks with the token declared for git's `admin` function, which a move uses, and is `cannot-tell` with none declared.

`forge-adapter` also has `forge_adapters`, a list of names. It is `ready` with the one adapter that fits the address or that `--forge-adapter` names, and `missing` with all that fit when several do and none is named, or when the one the settings name is not installed; the forge is then not asked, and only `this-machine`, `forge-adapter`, `card` and `key` are answered. Where no installed adapter fits, the need is left out. Founding with several fitting adapters and none named is refused as [setup](#setup) is.

Each permission it lacks is named as the forge names it (a classic GitHub token's scopes, a fine-grained token's or another forge's permissions). It asks by the reads the move makes: a classic GitHub token's scopes are told, and of a fine-grained or another forge's token only what a read shows, so a write it does not show is `cannot-tell`, with the step of a move that would show it.

A refusal for a rate limit or single sign-on is `cannot-tell`, never missing. It reads only and makes nothing. Asking may ask for the vault's passphrase at a terminal; a vault left shut makes `token` `cannot-tell`. Whether the forge takes the push is known only by pushing. `followable` is false for an https address, which no machine can follow.

### org join

`porelo org join [--withdraw] [--json]`

Files the card kept at `$XDG_CONFIG_HOME/porelo/identity/card`, signed through its own ssh-agent, or proposes its one commit on main's tip. With no kept card, says to run `porelo identity create` first. Tries main, then branch `porelo-card-<login>` in the organization, and forks only on a refused branch push. The forge is asked through the adapter installed for its instance, which waits for a new fork to read within one call. The token is lent by the vault or declared credentials for the forge, to that adapter alone. When the adapter refuses or fails, the refusal ends with what it said, the token taken out, printable and at most 512 characters.

A private repository must be readable. Repeating updates the same open proposal with a new commit on the new main tip. `--withdraw` closes only the person's own proposal with a comment. JSON is `{"state", "pullRequest"}`, where `pullRequest` is a URL or `null`; states are `filed`, `proposed`, `accepted` (the same card is already on main), or `withdrawn`.

### org person proposals

`porelo org person proposals [--json]`

Lists only open pull requests to main from `porelo-card-<login>` opened by forge user `<login>`. A listed pull request that cannot be a proposal by what the forge lists of it is passed over without being read: one missing its author, branch, source repository's owner or base branch (as for a deleted account or fork), or whose branch is not its author's card branch. One that can be is read afresh, and refuses the list while the forge does not say one of those fields, its opening time or its head. JSON is `{"proposals": [{"login", "name", "fingerprint", "pullRequest", "opened", "state", "reason"}]}`, with a pull request URL and forge timestamp. State is `ready`, `stale` (parent differs from main's tip; run join again), or `refused`, with the reason. Each commit is fetched from the organization's pull ref into a scratch clone and judged with TreeWalk.

It must be one commit adding only the previously absent `people/<login>.card`, signed by its card's own key, with no predecessor, no key held by another login, and `created <= today <= expires` (UTC). An open proposal grants nothing.

### org project add

| Command |
|---|
| `porelo org project add PROJECT --admin LOGIN [--create-repository [--review required\|optional]]`, `porelo org project remove PROJECT`, `porelo org project admin PROJECT LOGIN` |

An Organization Admin adds a project with its first admin, who becomes a member; removes it; or names another first admin. With `--create-repository`, where you name yourself, the project's repository is created in the same step. It is two steps and not atomic: if the forge refuses, the project stands, the refusal says so, and the same `--id` finishes it.

The answer then adds `address`. Without `--review`, the first file leaves review unset, which means `optional` regardless of the number of admins. An explicit `--review` is written as given. On creation with `required` and fewer than two unlocked admins, the answer adds `note` and the text explains that a merge waits for a second admin's approval; `porelo project review PROJECT optional` shows the entry an admin writes and commits signed.

A completed retry answers its receipt without inferring review from ignored options. Use `project show` for current review.

### org host refresh

`porelo org host refresh HOST [--json]`

Hands the organization's forge token to `/usr/sbin/porelo-host org refresh` over direct root SSH, as root without `SUDO_USER` on the host, so the organization operator's key must be in root's `authorized_keys` there, at the address and port of the host's accepted card, trusting its host key alone. The token goes on standard input. A host takes a repository it carries a read key for without this command. A missing host, card, key or token, or a shut vault, refuses before SSH.

The token is the organization owner's admin token: the credential declared for git's `admin` function at the organization's instance; with none, refresh exits 69 naming the `porelo credentials declare` line. If fetching the organization would put that token in a process environment, refresh refuses and names the vault declaration to use. `--json` answers only `handedOver` and `answer`: the host's safe status object on success, otherwise `false` and `null`; diagnostics go to stderr.

Host exits 64 (input), 65 (refused state), 69 (dependency) and 73 (file operation) keep their codes; a host without that program (127) or where it cannot run (126) is 69, naming the program and the porelo-host collection (0.5.13 or later) that installs it. A host refusing a caller that is not root (77) and SSH failure are 69; an unexpected exit or invalid answer is 70.

Success confirms the host accepted the handover; its status describes the follow's result.

### org host carry

`porelo org host carry HOST PROJECT [--repository NAME]...`, `porelo org host uncarry HOST PROJECT [--repository NAME]...`

A Machine Admin changes which projects the host carries, in the organization alone. Without `--repository` the whole project; with it, those repositories are added to the ones the host carries of the project, or taken off, and taking off the last takes the project off.

A repository is on one host at most, and a project carried whole keeps each of its repositories off every other host: `on-another-host`, exit 65, names the host and the repositories. `uncarry --repository` of a project carried whole is `refused-state`;

take it off whole and carry the repositories it keeps. `--json` answers `project` and `repositories` (empty for the whole project): the host deletes the read key it made for each repository taken off, and `uncarry` deletes no key itself.

The Organization Admin role grants no right here. The host does the rest at its next follow, so success says nothing of the host yet. `carry` refuses a project no host could follow: `not-opened`, exit 66, for one never opened, and `refused-state`, exit 65, for one whose address stands refused; the words name the command that mends each.

`porelo org host refresh` first says on standard error that it asks the host to follow the organization, then shows
each line the host writes there as it comes, after the host's name; a line holding the token is replaced by a
sentence saying it was withheld. Standard output stays the one answer, with `--json` too.

## commit

### commit verify

| Command |
|---|
| `porelo commit verify --repository GIT-DIR --signers FILE --certifiers FILE [--krl FILE] [--certificates FILE] [--json \| --json-lines]` |

Run from a host forge's pre-receive hook, the hook's `<old> <new> <ref>` lines on standard input (at most 1 MiB), without a home, a vault or the network; every file it reads is named, and it writes nothing but the scratch files ssh-keygen reads - the keys, allowed-signers lines and signatures it is given - in an owner-only directory of their own under `TMPDIR` (else the system's temporary directory), removed before it answers.

Each commit new to the repository - `git rev-list <new> --not --all`, merges included, a deleted ref bringing none - must carry an SSH signature in the `git` namespace that holds now, at its arrival, whatever time the commit names: a person's by a key of `--signers` (allowed-signers lines;

a `valid-before` or `cert-authority` line signs nothing new), verified as git verifies it by each principal `ssh-keygen -Y find-principals` names for that key's lines in force and answered as the one that verified, so a line naming no principal (`!alice`, `""`) signs nothing, a task's through its certificate, issued by a key of `--certifiers` (the certifiers' `cert-authority` lines) for exactly one principal `task:<project>:<task>` whose task `task start` could make (its container name at most 64 characters) and valid now, or a task's plain key when `--certificates` holds a certificate for that key that would itself be accepted.

A certifier's line counts on both paths only while it is in force at the arrival: no `valid-before`, a `valid-after` no later than the arrival, and a `namespaces` pattern, if any, that admits `git` as ssh-keygen matches it (`git,!git` does not).

The lines are read as ssh-keygen reads them: a blank is a space or a tab only, a principal list may be quoted and then hold spaces, a `\"` inside a quoted value is a quote within it, and a time may end in `Z` or `UTC` in any case, a time without either read as UTC too;

a day up to 31 and a second up to 61 roll over into the next month or minute (`20210229` is March 1), and any other field out of range, or a time not after 1970 began, makes the line unreadable.

The signature is the commit's first `gpgsig` header, `gpgsig-sha256` in a SHA-256 repository, and what it covers is the commit without any header whose name starts with `gpgsig`, with its continuation lines, as git verifies it. `--certificates` has one line per certificate, the JSON record `porelo-host task show` answers (its `certificate` read, the rest not believed) or the certificate line alone. `--krl` is checked against every key, certificate and certifier.

Anything else - no signature, a GPG or X.509 one, any other key - is refused. The pushed objects are read through the hook's quarantine: `GIT_QUARANTINE_PATH`, `GIT_OBJECT_DIRECTORY` and `GIT_ALTERNATE_OBJECT_DIRECTORIES` are passed to git, and no other variable, configuration or hook of the account. Every commit is judged, so standard error names each refused one on a line of its own, `<commit> <reason>`; input that is not such lines is refused as a whole with one line `porelo: <reason>`.

A push is judged however many new commits it brings: git is asked for them 4096 at a time and each verdict is answered as it is reached, so no list of the push is kept. Exit 0 when every commit is accepted, 65 when any is refused, 64 for wrong use (an empty path too), 66 for a named file that is missing or cannot be read as what it must be (a record line that is no JSON too), 70 when git or ssh-keygen cannot be run, or the scratch files it reads cannot be written.

`--json` answers `{"checked_at", "accepted", "commits": [{"commit", "ref", "verdict": "accepted"|"refused", "signer",
"reason"}], "reason"}` on standard output: `signer` is `null` when no key was attributed to anybody, else `kind`
(`person` or `task`), `fingerprint` (for a task its own key's), `principal`, `certificate` (`certificate` or `recorded`
for a task, `null` for a person) and `signed_by` (the certifier's fingerprint for a task); a commit's `reason` is `""`
when it is accepted, the top-level `reason` `""` unless the push was refused as a whole. A commit refused because
its key is no signer in force and has no record in `--certificates` has one more field, `key`, that key's fingerprint
(`SHA256:` and 43 base64 characters), by which porelo-host hands a second check the records of that key; every other
verdict has no `key` field at all. Every text, a certificate's
principal too, is printable (a control or format character becomes `?`), one line, at most 16 KiB.

`--json-lines`, which porelo-host passes, answers the same verdicts, `key` included, one JSON object per line as each is reached,
then one summary line `{"checked_at", "accepted", "count", "reason"}`, `count` being how many verdicts came before
it; standard error then names only the first 100 refused commits, and one line `porelo: <n> more commits are
refused` for the rest. `--json` and `--json-lines` exclude each other (64). Under either, an exit of 66 or 70 can
leave standard output an incomplete answer: only exit 0 or 65 answers in full.

## talk

A task's mailbox. Each command names the task by its container name.

| Command | What it does |
|---|---|
| `porelo talk peers --project=NAME` | Lists the peers the project file names, whom every task of the project may address. `default` names none. |
| `porelo talk held TASK [--json]` | Lists messages waiting for a person: held, refused by the filter, refused by Porelo's own review check, or unsendable, each with the `mark` it was held with (`unsigned`, `unverified`), never the message's own word, and the word `weaker` when this machine's task that sent it ran [with less protection](#a-task-with-less-protection). `--json` answers one array, an entry per message with `message` (the file, which `talk read` takes), `standing` (`held`, `refused-by-filter`, ...), `id`, `role`, `peer`, `kind`, `at`, `reason`, `direction` (`out`, `in` or "") and `mark`, all strings, "" where not known, never the text, and `weaker`, with `runtime` and `lacks` when they are known, for a sender that is a task of this machine; nothing held is `[]`, exit 0; a task without a mailbox exits 1 with nothing on standard output. |
| `porelo talk read TASK ID` | Shows one such message in full, with control and format characters written out. Its `mark` line, and the `from` line after the role the message claims, carry this host's verdict, so an unsigned message never reads as simply from a person. |
| `porelo talk release TASK ID [--refuse] [--reason]` | Releases it for the next pass, or delivers it despite the filter’s refusal. `--refuse` refuses it for good and tells the sender. |
| `porelo talk hold TASK PEER [--release] [-p PROJECT]` | Holds a peer's messages for every task of `TASK`'s conversation, or releases them. How closely a peer is watched is set in [`project.yml`](project-file.md) (`mail.rules`), not here. |
| `porelo talk say TASK PEER [--kind=KIND] [--context=ID]` | Writes your own message to a peer, from standard input. |
| `porelo talk tell TASK` | Writes your own words into the task's inbox, from standard input. |
| `porelo talk verify TASK` | Names the first entry of the message record that does not check out: a message changed after it arrived, or one signed by a key whose task certificate this machine and its host no longer keep. |
| `porelo talk machine` | Prints the name this account goes by on a transport, its login, as a transport that takes it is given it with `--login`, which a project admin lists to let it into a conversation. |
| `porelo talk members --project PROJECT --conversation NAME` | Lists each person who joined the conversation and their account, or says nobody has joined. Exit 69 where no installed transport keeps conversations. |
| `porelo talk remove --project PROJECT --conversation NAME PERSON` | Removes a person through the transport, then drops them from the members list; a failed removal leaves them listed. |

### talk pass

`porelo talk pass TASK [--project NAME]`

Moves the messages along once, without waiting for the daemon. `TASK` that is no task's container name, or with `--project` no task name, is refused (64) before any mailbox is opened. With `--project`, `TASK` is that project's task, by its name or its container's, never another project's task of the same name, and is refused (66) when a container of that name, or the record a removed task's start left, belongs to another project; what arrives is judged by that project's certifiers, and its conversation, peers and holds apply, whatever the task's name says.

A task of `default` believes the person who certified its own key only when that key is certified for that very task.

### talk log

`porelo talk log TASK [--json]`

What happened to each message, never its text. `--json` writes one object per record line, in record order: `at`, `event`, `peer`, `message` (file name), `detail`, `id` (message id), `to` (list of recipient names), `via` (`room`, or `host` on a note Porelo wrote, null when absent), `all`, `woken` and `mark` (this host's verdict as the line keeps it, `""` where it has none), then `weaker`, with `runtime` and `lacks` when they are known, for a sender that is a task of this machine.

The audience fields come from the retained message, matched by file name and the recorded id when present, with an absent `to` read as an empty list and an absent `all` as false; `woken` is true only when that file name is in this task's `wake-announced`. If no retained message matches, `messageMissing` is true and `to`, `via` and `all` are null; otherwise `messageMissing` is false.

Malformed audience metadata refuses without printing its content. An empty record writes no JSON lines. In the table the line of a message from a task [with less protection](#a-task-with-less-protection) ends with `weaker`.

Where the transport could not take the task into its chat for now, such as a chat server that allows no more sign-ins for a while, a first line says so with the server's words, and so does the detail of each message that waits. `porelod` takes the task in by itself, looking once a minute; the line is gone then, or once the task stops.

### talk join

`porelo talk join --project PROJECT --conversation NAME PERSON`

Makes a person an account in one conversation of the project and shows the login once, in the transport's words. A person who has joined already is refused (exit 1). `PERSON` is a login, `[a-z][a-z0-9-]{0,31}`, or refused before any transport runs, as it is by `talk remove`.

A message is never edited. Read it before you release it. A message released despite the filter is
recorded as such, and the receiving peer may refuse it again.

## agents

`porelo agents [--verbose] [--supply-chain] [--json] [--directory=<path>]` lists the installed agents.
`--verbose` adds what each needs to reach, the reasoning efforts `task start --effort` takes for it, and under
`trailer` the command Porelo's `commit-msg` hook in a task runs for its commits' trailer lines;
`--supply-chain` shows what its install pins; `--json` answers a
program, as [A host a playbook brings up](hosts.md) says.

## ecosystems

| Command | What it does |
|---|---|
| `porelo ecosystems [--json]` | Lists installed ecosystem adapters with `name`, `path`, and `refusal`, null when usable. Each usable adapter is asked once about an empty folder; one that gives no answer has `failed:` and the cause there. The account's adapter wins over a packaged adapter with the same name, even when refused. |

## project

```
porelo project list [--json]
porelo project show PROJECT [--json]
porelo project remove NAME [--dry-run] [--force] [--json]
porelo project clear NAME [--yes] [--dry-run] [--force]
porelo project default [list [--json] | add ADDRESS [--name=NAME] | remove NAME]
porelo project secret-known PROJECT PATH:LINE [--repository NAME] [--from BRANCH]
```

### Project listing

**`list`** lists the organization's projects you are in, then those of this machine alone, then `default`.
`--json` answers `{"revision", "stale", "projects"}`, one row each: `project`, `source` (`organization`, `local` or
`built-in`), `role`, `locked`, `host`, `opened`. On a host, a project the host carries for this person is listed from
the host's file, with no organization named in the account, also before a first start there: the host names a person's
projects in a file only that person may read, and does not list them otherwise, so that nobody learns the name of one
they are not in.

A host file that does not read stays on that project's line with its file and reason
(`host_file_error` in JSON), and the other projects are listed as usual. Every row's `hosted_here` in JSON says
whether this machine is a host of the project for this person: its host file is here, readable or not.

An organization named here and never read
yet, and out of
reach, answers 69 `cannot-say`, though a project of this machine alone would start. `Projects()` and `WatchProjects()` carry `lastUsed`: the latest
recorded task start or message event here, an ISO-8601 instant, or `""` when none is recorded.

They also name a project the host carries for this person before a first start there, with `carried` true and `file`
empty, having fetched nothing. `TakeProject(project)` brings its file, when the person acts on that row: it answers `file`,
or `reason` and `words`; on a host it replaces the person's forge token, so no list calls it.

Each of a project's `repositories` names its own `tasks` and `running`, a task naming no repository counted on the
project's own. On a host of the project, `carriedHere` says whether this host carries the repository: the host's file
names it or carries the project whole, and the repository's `central` gives its forge a copy; the project's own goes
with the project.

A start on a repository the host's file does not carry, or of a project whose host file this
person cannot read, is refused, and a gate command forwards nothing of it. Off a host `carriedHere` is
absent. Before a carried project is taken, its rows are the repositories the host's file names, nothing measured.

Projects and their repository rows also report optional `hostState` and `hostWhy` from the checked host publication.
A project's optional `hostFileError` names its unreadable host file and reason without hiding other projects.
Every project's `hostedHere` is true where this machine is a host of the project for this person, its host file
here whether it reads or not, and false everywhere else: a program on a host decides from it alone that the project
is its own to plan, never from `hostState`, which is also absent on a host for an older publication.
Project states are `pending`, `carried`, `taking`, `waiting-for-token`, `held`, and `refused`; any state other than `carried`
withholds both the project's `carried` flag and each repository's `carriedHere`.

Waiting rows remain listed before
a first take. `waiting-for-token` means the host still lacks a repository: it takes one with the read key it carries,
and needs the person's forge token for one it carries no key for or whose key central refuses. `taking` means a live
follow is copying repositories, with a token or with the keys it carries. `hostTakingSince` names its start in UTC; `hostTakingDone` and
`hostTakingTotal` count completed copies and deduplicated repositories to copy, absent while counting.

All three fields are absent outside `taking`. Root's `porelo-host org status` answers during the run.
An older Porelo reports `cannot-say` while `taking` is published. While the project waits, each repository carries that state
and explanation. Otherwise published repository progress permits carrying only for `taken`, still subject to the
placement file; `waiting`, `not-carried`, `held`, `no-central`, and an omitted repository withhold it.

Unreadable or refused publications report `cannot-say` and withhold carrying; a refusal names its field or value
in bounded printable text. A valid older central file without progress keeps the placement answer and omits
these fields. A repository outside this host's placement is not carried whatever the publication says.

#### Central repository state

On a host, the upstream timer reads once per carried project what the host's follow last found of central, from
`/etc/porelo-host/organization/central/<project>.json` in the person's own account (no sudo, and only while root alone
can write the file and its directories), and a listing reads what it recorded: `central` is `up-to-date`, `ahead`,
`moved-on` (central has commits the copy lacks), `cannot-say` or `no-central` (the row names no `central`, so the
host keeps no copy), and `centralWhy` says why it cannot say: the host's reason (`no-read-key`, `unreachable`,
`no-central-main`, `not-on-host`, `local`;

`unreachable` too for a repository the host did not list), or Porelo's own,
`host-answer-refused: <field/value>` for an answer that is not what the file may hold and `host-command-failed` where the file could
not be read or trusted. `ahead` is the commits for `ahead` and 0 for `up-to-date`, with `aheadMeasured` the
time the follow read it;

otherwise absent, never 0 in its place, and a refused or failed answer keeps the earlier
`ahead`. `behind` stays the gate's own measure.

Off a host, or where `carriedHere` is not true, none of them is
present.

### Removing a local project

**`remove`** removes a project of this machine alone: its file or link, mirror, image, build directory and tasks.
The repository and upstream are untouched. It refuses while work waits at the gate or tasks run. `--force` removes it
all the same and destroys that work; with `--force` a project that is not here is not an error, and whatever is left
of it is swept, so it is the one command a cleanup script can run blind after a failure. A project of the organization
and `default` are refused: 65 `not-allowed`.

### Clearing a project

**`clear`** clears the project from this machine in one step: its tasks with their workspaces and
mailboxes, its mirrors and image, its placed file, what the transport keeps for this login in its conversation (its relays and tasks
leave the room and log out; the room stays) and what this machine kept for it,
and any deploy keys made by an earlier version from the vault. Without `--yes` it only lists what
would go. Each earlier key is still forgotten here and named for you to remove at the forge,
alongside this machine's line in a `machine-signers` an earlier version had the project list, which
nothing reads any more. See [clear](#clear).

A clear is never refused for a closed conversation. After the conversation's clear, whether it went through or was
not removed, it names each room the project's conversations closed when their last task was removed, one line each:
`stays       room  <room> on the <transport> transport - closed; it stays readable on the homeserver`.
The room is named by its address where the conversation's setup recorded one, else as `of conversation <name>`; what
the records say is printed with its control and format characters escaped. A record of closed names that cannot be
read, is a link or holds a name that is no conversation's gets one line of its own instead,
`stays       room  the closed ones of <project> on the <transport> transport, which could not be read: <why> - each stays readable on the homeserver`,
without what the record holds; every other project's rooms are named as usual. A project with no closed conversation
gets no such line.

Both take a container of the project's label that no task record verifies, which the task list does not
show: without `--force` they name it and remove nothing, and with `--force` they remove it with its
records, so its name is free again. With `--force` both also finish each start of the project whose container is
gone, with its runtime folder, task record, session and secrets, and list its retired claim as `CLAIM`; a reserved or
live start refuses them even then. Both also take the hand-in record, the record of files taken out, the build
record and the handed-back file of each of the project's task names, so a later task of the same name shows none of
them; the event log keeps each hand-in and each file taken out, and each removed task's name stays its own, free for
a new start of the same task in the same project. A container that carries the project's label but has no claim of
the project and a name the project and its task label do not make is removed, and the records kept under its name
stay; one whose claim names another project refuses the clear, and the listing says so instead of naming it. `prune`
counts a running container of a project's label that the task list does not show as a running task of that
project, so it never stops a running container.
`default` is never cleared this way: `porelo clear` removes the tasks of `default` the task list shows, each as
`task remove` does, and leaves the project, its other containers and its task names' records.

### The default project

**`default`** is the project every machine has. It is `guarded`, reaches only
the agent's provider, refuses blocked connections and has no conversation. `task start` without
`-p` in a checkout adds that checkout to it under its directory's name, spelled as a
repository name and the next free one (`work-2`) when another has it; a checkout already in it keeps its name.

Its `origin` is kept to be shown, never with a user, password or token in it; the plain user of an ssh address
stays, and an origin without a credential is kept as given. An address whose password cannot be told apart from the
rest, an `@` in a URL's path among them, stops the start before anything is written or named, as `project init` does:
the refusal names the git remote to correct and never repeats the address. `project default add` and a start's
`--upstream` refuse such an address the same way, with exit 64. A repository an earlier start kept with one is used
no more, and a start on it names the `porelo project default remove NAME` that takes it out.

It cannot be removed. A repository in it changes its settings
for itself through its `porelo.yml` and the checkout's `.porelo.yml`, each change allowed once per machine
([the project file](project-file.md#a-repositorys-own-settings-in-default)); for other settings, make a project of your own.

### Leaving the default project

A repository stays in `default` until you take it out, also once a project of the organization names it: a start in its
checkout goes on in `default`, and one in that project is asked for with `-p`. `porelo project default list` names the
project beside the repository.

`NamedDefaultRepositories()` lists such repositories for an interface, each with `project` and
`projectRepository`, and `LeaveDefault(name)` takes one out on the person's word, refused as
`DefaultRepositoryInUse` while a task of `default` works on it and `NoSuchDefaultRepository` for a name `default` does
not have. `AddToDefault` takes a checkout or an address, never both: a checkout is entered as a start in it enters it, so
its approved work comes back into it.

`porelo project default remove NAME` refuses the same way, naming the tasks of `default` on it, changes
nothing and exits 70 while they work on it; for a name `default` does not have it exits 64, wrong use, and names
what `default` holds.

`porelo project default list --json` answers one array, one entry per repository of `default` in the order they are
held: `name`, `upstream` (as the printed list shows it, null where a password in it cannot be told apart), `usable`
(false for an entry no task can use) and `claimedBy` (the words naming the place that already claims the upstream, or
null). An empty `default` answers `[]`, exit 0, the hint on standard error; `--json` with `add` or `remove` exits 64.

### Tools proposals

Each repository of `default` carries `proposal` in `DefaultRepositories()`: `UNASKED`, `ASKED`, or `CONFIGURED` when
it has a `porelo.yml` or `.porelo.yml` where its image reads them (its checkout, or for a repository added by its
address `$XDG_CONFIG_HOME/porelo/projects/default/<repository>/.porelo.yml`) or a project of the organization names
it. `CONFIGURED` is
worked out each time and never recorded. `ProposeProject(project, repository)` asks every installed ecosystem
adapter about the repository's checkout, as `porelo project init` does, and streams one reply per adapter, then
the merged proposal: the `project.yml` draft, each value with its file, line and adapter, disagreements, and each
credential by its id with the command that stores it, never its value.

Asked without `more` it is refused with
`StreamRequired`. `TakeProposal(project, repository, choice)` with `TOOLS`, `TOOLS_AND_DRAFT` or `NONE` records
`ASKED`; `TOOLS` and `TOOLS_AND_DRAFT` write the tools found as the checkout's `.porelo.yml`, excluded in its
`.git/info/exclude` (see [the project file](project-file.md#a-repositorys-own-settings-in-default)), or for a
repository added by address as `$XDG_CONFIG_HOME/porelo/projects/default/<repository>/.porelo.yml`, and under
`TOOLS_AND_DRAFT` it answers the draft. A `.porelo.yml` already there is never written over: refused with
`NotProposable` (`configured`), nothing recorded.

A repository added by address is read from the gate mirror's
default branch, exported read-only into a private runtime directory removed after; one whose mirror holds no
default branch yet or whose checkout is gone, or a project other than `default`, is refused with `NotProposable`
(`no-checkout`, `not-default`) and stays `UNASKED`. `porelo task start` at a terminal asks the same once for an
`UNASKED` repository ([`task start`](#task)); `Start` never asks.

An older
daemon answers `MethodNotFound`, which a client reads as "this machine cannot propose".

### Credentials for default repositories

Work of `default` that goes to a forge - an online task's, and approved work of a repository added by its address -
reaches it with your own ssh agent or key, or a token stored with
`porelo credentials`; never handed into the task. The daemon uses the agent that your
systemd user environment names in `SSH_AUTH_SOCK`, else the one it was started with; for an agent started in a
shell, run `systemctl --user import-environment SSH_AUTH_SOCK` there. Without one, only a key without a
passphrase works through the daemon. Trust an ssh host first with `porelo credentials trust-host`; until then the
task does not start.

### Known secret findings

**`secret-known`** acknowledges a place that `task start` named as looking like a credential as none, on this
machine. It searches the repository's mirror again, at the branch a task starts from by default or at `--from`, and
takes only a place the search finds, else 65. It keeps the place and a digest of the file and the match,
owner-only under `$XDG_STATE_HOME/porelo/secrets-known/`, never the match; a start says the place again once that
file changes. `--repository` names a repository other than the project's own.

The start's line names the command
with what it needs. Nothing in the repository acknowledges a finding.

### project member

| Command |
|---|
| `porelo project member add PROJECT LOGIN --role admin\|developer`, `porelo project member remove PROJECT LOGIN`, `porelo project member role PROJECT LOGIN admin\|developer`, `porelo project member lock PROJECT LOGIN`, `porelo project member unlock PROJECT LOGIN` |

Once the list exists, a Project Admin adds, removes, changes, locks and unlocks developers. An Organization Admin does those acts on admins and changes roles to or from admin; the Project Admin role grants no right to change admins, and the Organization Admin role grants no right to change developers otherwise. Before the list exists, a project admin changes members and an owner may make or unmake admins.

### project review

| Command |
|---|
| `porelo project review PROJECT [NAME] required\|optional` |

Shows the key that says in the project's own file whether a merge needs another person's approval, in the repository `NAME` or, without one, in the project's own. `required` is what a file saying nothing means. A person working alone says `optional`. Porelo changes no project file that exists: it is refused with `by-hand`, exit 65, whose words hold the key to write.

### project address

| Command |
|---|
| `porelo project address PROJECT ADDRESS` |

A Project Admin changes the address of a project that is opened, or files again one a lost key filed, which a new reader refuses; `not-opened` otherwise. The Organization Admin role grants no right here.

### project init

| Command |
|---|
| `porelo project init CHECKOUT [--name NAME] [--json] [--project PROJECT [--yes]] [--central ADDRESS] [--upstream ADDRESS] [--review required\|optional]` |

Reads a checkout through installed ecosystem adapters and prints a `project.yml` draft without changing the checkout or saving the proposal. Sources accompany each finding. Disagreements are left out, unknown and unplaced settings remain visible, and the credentials a build tool's settings hold are offered, never named by a bare id.

At a terminal and without `--json`, each credential an adapter offers from the tool's settings is offered once (`[y/N, or another id]`) with the file and line that hold it and whose credential it is (yours); an answer that is no credential id is said and asked again. A plain secret is asked of the adapter after the answer and written to the vault at once; one the tool keeps encrypted or in the environment is typed by the command that stores the record. The secret is in no draft, answer, line or argument. A credential the adapter cannot offer, or whose address only the checkout names, is listed with its reason.

A locked vault is said and nothing is offered; a declined offer stores nothing and is asked again on the next proposal. A user, password or token in origin is left out of the draft. An origin whose password cannot be told apart from the rest, an `@` in a URL's path among them, is refused with exit 64, as is an `--upstream` or `--central` that holds or may hold a password or token; the refusal never repeats the address. A project on a host names its own forge with `--upstream`, where a task reads the repository, and the checkout's address becomes `central`, where the host takes it from.

With `--project` it also answers `entry`, the repository's entry as that project's own `project.yml` holds it: Porelo changes no project file that exists, so a Project Admin adds it and signs that commit. `--yes` is refused with `by-hand`, exit 65, whose words hold the same entry. An `--upstream` on a host's forge, `http://127.0.0.1:<port>/`, proposes `security_class: online` and the project's own address on that forge, as only an online project's gate passes a task's work on; change it in the draft to choose otherwise.

A `--project` whose name leaves a task too little of a container name's 64 characters for `work-2` is refused, exit 64, naming the room and the longest name that fits.

### project repository add

| Command |
|---|
| `porelo project repository add PROJECT NAME --upstream ADDRESS [--central ADDRESS] [--review required\|optional]`, `porelo project repository change PROJECT NAME [--upstream ADDRESS] [--central ADDRESS] [--review required\|optional]`, `porelo project repository remove PROJECT NAME` |

Porelo changes no project file that exists: each is refused with `by-hand`, exit 65, and its words name the project's own `project.yml` and hold the entry to write, YAML as the file holds it. `add` gives the whole entry, `change` only the keys it names, and `remove` names the entry to take out. A Project Admin writes it and signs that commit. Nothing is fetched or opened; a name, review or address that cannot be is `usage`, exit 64, as is a `central` ending in another name than its `upstream`.

### project sign

`porelo project sign PROJECT [--full] [--yes --base REVISION] [--id ID] [--json]`

A Project Admin signs the project's file anew; the Organization Admin role grants no right here. Used when the project's `project.yml` stands refused: signed by someone who is no admin now, changed by an unsigned commit, or older than this machine accepted. Without `--yes` it changes nothing and answers `project`, `revision`, `of`, `state`, `why`, `signer`, `file`, the file's text, `compared_with`, `changes`, `not_compared`, and `blocked`, what a signature would not change: read [what is shown](#what-is-shown-before-signing) first, since anyone with write access may have written it and your signature takes on the whole of it.

With `--yes`, `--base` must name the revision you read, or `moved-on`; it signs an empty commit whose trailer `Porelo-Signs-Anew: project.yml` makes it the file's newest change, so the file stays byte for byte. The machine it was signed on [takes the file at once](project-file-details.md#between-starts); where it cannot, a line on standard error says why, and the signature stands. A file that reads on this machine is signed too, since another may refuse it as older than it accepted. `refused-state` when the file does not read, names another project or is gone, which a signature would not change: an admin mends those and signs that commit. `not-allowed` for anyone but an admin; `usage` for `--yes` without `--base`, or `--base` or `--id` without `--yes`.

#### What is shown before signing

`project sign` and both forms of `project sign-repository-file` show what changed in the file since its last signed version, and the whole file only with `--full` or where there is no such version to compare with. The line to sign with follows.

| What is found | What is shown | `compared_with` | `changes` | `not_compared` |
|---|---|---|---|---|
| An earlier version, another text | the changed lines with three unchanged ones around each change | its revision | the lines | `null` |
| The same text | that the text is unchanged | its revision | empty | `null` |
| No version with a valid signature | that none was found, and the whole file | `null` | `null` | that none was found |
| A version or a history that cannot be read, such as a link in the file's place | that, why, and the whole file | its revision, or `null` | `null` | why |
| A file that cannot be shown | why | `null` | `null` | why |

- **The version compared with** is the newest on the branch's first-parent line whose signature counts today: a project admin's for `project.yml`, a project admin's or developer's for `porelo.yml`. A version signed by someone who lost the right, or with a withdrawn key, is passed over for an older one. Where the newest such change took the file out, there is none, and the whole file is shown. Every change since is shown as one sum, unsigned commits and merges among them; what came and was taken back again is not in it.
- **Lines:** `@@ line N @@` names where a block starts in the file as it stands, `-` marks a removed line and `+` an added one, red and green in a terminal and never colored in a pipe or a file. White space and line ends count as changes; git's `\ No newline at end of file` stands under a line that has no line end.
- **Characters that cannot be seen** or told from a space, a tab among them, are printed by their number, such as `<U+200B>`; where the file itself holds `<U+`, its `<` is printed as `<U+003C>`. The whole file prints a control or format character as `?`. Letters that only look alike are shown as they are.
- **A line that hangs on unchanged ones far above it** is not explained by the three around it; `--full` shows them.
- **A file that cannot be shown**, being no regular file, larger than 1 MiB or no UTF-8 text, is named as such and not signed.

### project sign-repository-file

`porelo project sign-repository-file PROJECT REPOSITORY [--full] [--yes --base REVISION] [--id ID] [--json]`

A Project Admin or Developer signs the repository's `porelo.yml` anew with their card key, valid today. The project must have been taken from the organization on this machine; its judged project file names the repository's `upstream`, and its recorded project keys decide who may sign. Without `--yes`, shows [what changed in the file](#what-is-shown-before-signing) at the upstream's default branch, and its newest change.

JSON answers `project`, `repository`, `revision`, `of` (`repository`), `change`, `state`, `why`, `signer`, `file`, `compared_with`, `changes`, `not_compared` and `blocked`. Read it before signing: the signature takes responsibility for the whole file.

#### Signing the reviewed revision

With `--yes --base REVISION`, makes an empty signed commit carrying `Porelo-Signs-Anew: porelo.yml` and pushes with the credential declared for that upstream. Answers `revision`, `id`, `again`, `of`, `project` and `repository`; retrying the same `--id` finds the original signed commit, even with the original base. `not-allowed` for any other key, including an expired or revoked one; `moved-on` when the tip differs from `--base`; `refused-state` for a missing file or one that cannot be shown; `usage` for the same invalid option combinations as `project sign`.

The signature takes on the file as it stands, so a machine that refused an unsigned change since it last took the file takes it again; it repairs no rewritten history and no invalid settings.

### project sign-repository-file

`porelo project sign-repository-file [-C PATH] [--full] [--yes --base REVISION] [--id ID] [--json]`

The same signing from the checkouts you keep, with no project taken. `porelo setup` names the organization's checkout and the projects' checkouts once. The organization's checkout is walked where it stands, as a machine reads its organization, against the record it last trusted; it still asks the forge whose keys are whose.

Each project's `project.yml` is judged in its checkout, and the repository is the one whose `upstream` is the address the checkout's `origin` names; none, or more than one, is refused naming them. Without `--yes`, shows [what changed in the file](#what-is-shown-before-signing) at the checkout's `main`.

With `--yes --base REVISION`, signs that `main` while it stands at the revision read: one empty signed commit carrying `Porelo-Signs-Anew: porelo.yml`, pushed to that upstream as a plain step forward, and only then put into the checkout, whose `main` moves by that one commit; nothing else of the checkout changes, and its hooks, settings and address rewrites have no say.

`moved-on` when the checkout's `main` is no longer `--base`, or the forge's `main` is not the checkout's; retrying the same `--id` with the original base finds the signed commit. `refused-state`, naming them, when the checkout holds commits the forge does not, and for a file that is missing or cannot be shown; `usage` for a shallow checkout, another account's, or `--yes` without `--base`.

Answers as the first form, with `checkout`, and `checkout_moved` when the checkout's `main` moved meanwhile: the forge holds the signature and a fetch brings it.

### project verify

`porelo project verify --repository GIT-DIR --signers FILE [--json]`

Run by a host at each follow, with no network, home, vault or person. Reads `project.yml` in a copy of the project's repository, bare or not and owned by anyone, at `main`, and judges its newest change against the keys in `FILE`, the project's admins in allowed signers format, judged by day: a `valid-after` or `valid-before` holding a time of day is usage, 64.

An address holding a web user, a password or a query is refused, 65, and not repeated. Answers `project`, `revision`, `project_review`, and `repositories`, each name with `review`, `upstream` and `central`, in the order written. A repository's `review` left out is the project's; the project's left out is `optional`. A file not signed by a signer, or one that does not read, is `refused-state`, exit 65, naming why; a bad `--signers` is `usage`, exit 64.

Nothing is written but a scratch directory under the temporary directory.

### project create-repository

| Command |
|---|
| `porelo project create-repository PROJECT [--review required\|optional]` |

A Project Admin creates the project's repository on the organization's forge, private and empty, with the organization owner's admin token (git's `admin` function; with none declared it refuses naming the `porelo credentials declare` line), signs its first `project.yml` and files its address, all in this one command. The Organization Admin role grants no right here. A run stopped anywhere is answered again under the same `--id`. The answer adds `address`. Without `--review`, the first file leaves review unset, which means `optional` regardless of the number of admins.

An explicit `--review` is written as given. On creation with `required` and fewer than two unlocked admins, the answer adds `note` and the text explains that a merge waits for a second admin's approval; `porelo project review PROJECT optional` shows the entry an admin writes and commits signed. A partial retry keeps the first commit's review choice even if membership changes; a completed retry answers its receipt without inferring review from ignored options.

Use `project show` for current review. 77 when the vault is shut and may hold the token.

### project show

`porelo project show PROJECT [--json] [--refresh]`

Answers a project for every person of the organization, or one registered on this machine alone or `default`, from Porelo's settings, its organization fields `null`. A person who is no member gets `me` `null` and `lent` empty, and may change nothing. A login that is no person of the organization, or whose card is revoked, gets `not-allowed`. The repositories are read with your own access, so the forge says whether you may read them. Before a project repository is filed, `repositories` has `state` `not-opened` with `names` empty. A stale organization read has `state` `cannot-say` with `names` empty. Beside `cannot-say` there is always a `why`, a sentence, and a `cause`: one of [those of the number](#the-number-of-a-projects-repositories) that say what the forge answered or why it was not reached, or `not-read-yet` for a stale read, whose own reason is in `stale_why`. With any other `state` the `cause` is `null`. Every answer carries `repositories.own`, the name of the project's own repository, null for `default`, which has none. With a filed repository and a fresh read, `repositories` adds `file_signer`, the login of the admin whose signature makes the file read, `null` while it stands refused: an interface warns before removing, locking or demoting that person, as the file then stands refused until another admin runs `project sign`. `repositories.review` and each of `repositories.names[].review` say the effective setting, `required` or `optional`; an omitted project review is `optional`.

For an organization project with fewer than two unlocked admins, each `required` review gains `review_waits: "no second admin"` beside it, and the text says in one line, for the whole project or naming the repositories concerned, that this setting cannot be met, so no merge there can be approved, with the `project review` command that changes it.

Optional reviews and projects known only to this machine carry no such warning.

## providers

`porelo providers` lists the model providers declared here (by agent packages or files under
`$XDG_DATA_HOME/porelo/providers`), which agents use each, and what the vault holds for it. It never
shows a value, and says when the vault is locked.

### Provider model discovery

The daemon's `Models` answers which models a provider offers this machine, for a window to offer as a list beside
`ProviderModels`, which says only the default. It asks the provider with the credential the vault holds for it, in
the header the broker puts it in, at the path and in the shape its file's `models` section names (see
[model providers](credentials.md#model-providers)), with a model's name and the reasoning efforts it lists where the
provider gives them.

A list is kept in the daemon for an hour per provider, and `fresh` asks again, but a provider is asked at most
once a minute and one read at a time: within that minute its last answer or failure is given again. A task's MCP
socket is answered what was kept, its `fresh` not honored, and a next page is followed only on the provider's own
https origin.

The optional `agent` names an installed agent; an unknown name is `InvalidParameter`. A provider list wins,
including an empty list. Where the provider gives no list or its ask fails, the selected agent's `models` for that
provider answer `from: "agent"`, with each `name` as its `label` and no `efforts`, so the window offers the agent's
efforts.

The static list makes no request, needs no vault unlock, and is neither cached nor limited per minute;
a shut vault still permits it. `porelo agents --verbose` prints the declared lists per provider.

### Model discovery failures

Without a matching agent list, a provider that refuses the credential, cannot be reached within 20 seconds or
answers what does not read is `ModelsFailed`, and so is a shut vault. A provider the vault holds nothing for,
one whose file names no `models`, and one that cannot broker the kind stored answer `from: "none"` with no models,
and a window then takes the model as text. An undeclared provider is `ModelsFailed` even when the agent names models
for it. Omitting `agent` asks only the provider.

## setup

```
porelo setup [--hooks-only] [--uninstall [--json]]
porelo setup --organization ADDRESS [--forge-adapter NAME] [--replace] [--ask-token|--token-from-keepassxc FILE] [--json]
porelo setup [--organization-checkout PATH] [--project-checkout PROJECT=PATH]... [--json]
```

Makes this account ready. Each step runs only if needed, so running it again is safe:

- registers the OCI hooks in your podman configuration (a task start does this too);

- starts the daemon (`systemctl --user enable --now porelod`), or says what to run instead;

- creates the vault, **only at a terminal**, since a person must type the passphrase.

- says, for each installed agent that needs a model provider's credential the vault does not hold, how to give
  it one: first the sign-in for Porelo, which Porelo renews - `porelo vault authorize PROVIDER` where the provider
  grants one, else `porelo vault login AGENT` of the agent, or of another installed one whose sign-in is for that
  provider - and `porelo vault import AGENT` second, as the alternative where the agent holds an API key on this
  machine. Neither is run and nothing is asked. A start refused for the same want says the
  same two commands in the same order, and the daemon's answer to a start check carries them whole as
  `loginCommand` and `importCommand`.

- says of a sign-in that ended and that Porelo cannot renew, and of an API key whose end has passed, when it ended
  and what puts a new one in its place, in the words a refused start has. It judges the credential a start would use:
  where that one is good, it says nothing of another that ended.

It ends by saying whether the account is ready. `--hooks-only` registers only the hooks.

`--uninstall` takes Porelo off this account, for good and without asking:
[what goes and what stays](running-details.md#taking-porelo-off-an-account). While something blocks it, it changes
nothing, names each on standard error as `--json` does, and ends with 7. Where something cannot be read or removed it
says why and ends with 69; run it again then, and it goes on. It ends with 0 once Porelo is off the account.

`--uninstall --json` changes nothing. It prints one line that says what blocks taking Porelo off this account and what
would be lost, for the setup script, which joins the answers of a machine. It works while the daemon is stopped and the
vault is locked, and ends with 0 also where something blocks:

- `task`: a task runs, or its start or removal is unfinished.
- `commits`: commits wait for a release, also of a task that is gone.
- `unpushed`: a stopped task holds commits it never pushed or changed files, or nobody knows what it holds. This rests
  on the note of the task's last stop: a missing or broken note blocks too. The count is there only where the note names
  commits.
- `lost` names the vault where its file lies in one of Porelo's folders, the settings, the copies of projects and what tasks said and printed, each only where it is
  there.

Where anything cannot be read whole, such as a mirror, a folder that is a link or one of another account, it prints no
answer, says why and ends with 69.

With `--organization`, it points this machine at an organization once that answers. If your
ssh-agent lists the key of one person the forge vouches for, it keeps that person's card here, so
this machine can change things too; it only asks the agent to list, and signs nothing. Without such
a key the machine only reads, and it says what to do. Run it again after your key changed on another machine.
An ssh address may leave out `git@`, as `porelo org --json` answers it.

The first read of an organization takes the forge's token: `--ask-token` and `--token-from-keepassxc FILE` give it, as
[for `org`](#org).

`--replace` puts this organization in the place of the one configured here, once it was read. If it cannot be read or
the settings cannot be written, the configured one and what this machine trusts of it stay.

`organization.yml` keeps the organization's address as `settings.repository` and the adapter of its forge as
`settings.forge_adapter`. Everything at that forge goes through that adapter; at any other forge the adapter is found
by the address. The one installed adapter that fits the address is written without a question, by `setup`, by
`org create`, or by the first command that uses the organization once one fits. Where several fit, `--forge-adapter
NAME` says which, on `setup --organization` and on `org create`:

- without it, both stop with exit 65 before the forge is asked and before anything is written. With `--json` the
  line is `{"reason": "several-forge-adapters", "words": ..., "forge_adapters": [names]}`. An
  organization command that meets settings without a name stops the same way and names the `setup` line to run; an
  `identity` command names the same line and answers `cannot-say`, exit 69.

- a name that is not installed, or whose adapter serves no forge at the address, is `usage`, exit 64.

A host reads the name from its own copy of the settings and never writes it. A named adapter that is not installed is
refused by its name, exit 69, with what to install or run; no other takes its place, and a project file that names
another adapter at that forge does not change it.

`--organization-checkout PATH` and `--project-checkout PROJECT=PATH` name, once, the checkouts you keep of the
organization's repository and of a project's repository, for signing a repository's `porelo.yml` from them with
`porelo project sign-repository-file -C PATH`. Each must be a checkout of this account with a `main`; they are kept in
`checkouts.yml` beside `organization.yml`, a project's checkout named again replaces the one before, and the others
stay.

## events

`porelo events [--since INSTANT]` shows this account's event log: every approval and rejection, every connection
allowed or denied while a task ran and every change of a task's clearance mode, every file handed in, taken back or
taken out, the credentials a start gave a task beyond its agent's own, every project file applied, and every stop of
all tasks at once. It also shows each task's life: `task-created`, `run-started`, `run-ended`, `run-numbers`, `task-stopped` and
`task-removed`. A run is the time a task works, from its start or from being brought back to its first end; what it
used is read in the file, see [a task's life](security.md#a-tasks-life-in-the-log). `porelo events --verify` checks the log's chain and every line against the hashes the user's systemd
journal holds, and exits 1 when a line was changed, added or removed afterward. It names a hand-over to the journal that
was not finished, as after a kill, and still exits 0; see
[the event log](security.md#the-event-log).

## telemetry

| Command | What it does |
|---|---|
| `porelo telemetry export add ADDRESS --kind KIND... --project PROJECT... [--from NUMBER]` | Names a collector and what it gets. |
| `porelo telemetry export remove ADDRESS` | Sends that collector nothing any more. Exit 69 when nothing goes there. |
| `porelo telemetry export status` | Shows each collector, what it gets, and how far it is. |

- **`ADDRESS`** is `http` or `https`, for OTLP over HTTP with protobuf. One with a user, a query or a fragment is refused
  and not repeated. An address is there once: to change what it gets, remove it and add it again.
- **`--kind`**, at least once: `lifecycle` for `task-created`, `run-started`, `run-ended`, `task-stopped` and
  `task-removed`, and a span for each ended run; `numbers` for `run-numbers`, and running totals of them as metrics. There
  is no other choice.
- **`--project`**, at least once: the projects whose tasks are sent. The name is not checked against this machine's
  projects.
- **`--from NUMBER`** starts at that line of the event log; without it only what is written afterward is sent. A number
  the log does not hold, or the next one, is refused.
- **Exit codes**: 64 for a choice that is refused, 74 when a file cannot be read or written.

Only these commands choose it: neither `porelod`'s calls nor a task's MCP tools can. The choice stands in
`$XDG_CONFIG_HOME/porelo/telemetry-export.json`.

`status` shows for each collector:

| Line | What it says |
|---|---|
| `kinds`, `projects` | What it gets |
| `logs`, `spans`, `metrics` | For each of them it gets: the number of the last line it took, how many wait, the first one's number and since when, or why the export stopped |
| `refused` below each | How many lines it refused for good; for the metrics how many points, which the next sums hold again |
| `last no` below each | When it last did not take a batch, with its status and its own words, or `no answer` and what stood in the way |

`porelo task status` has the line `export` while lines of that task wait. What is sent, and what a collector's answer
does, is in [sending task records](telemetry.md#sending-task-records-to-a-collector).

## doctor

`porelo doctor` reports paths, the daemon's hardening, what the daemon offers and protects a task with, and whether
this machine can run a task. Each
dependency is checked by name: podman, the hook registration, podman's rootless network, `nft` with a kernel that has
the hook a task's firewall stands on, `git`, `git subtree`, `nsenter`, the SELinux policy and the kernel keyring, beside the vault,
the daemon and each project, and what `--keepassxc` needs with an answering ssh-agent, none of which
makes a machine not ready. Each line has one of four states:

| State | Meaning |
|---|---|
| `OK` | present and working |
| `DEGRADED` | works, less well than it should; the line says what it costs |
| `UNKNOWN` | the check could not tell, and says so rather than assume the good case |
| `MISSING` | a task would fail, or run without something it needs |

Every state but `OK` names the one thing to do. On a terminal the states are colored - `MISSING` red, `DEGRADED`
and `UNKNOWN` yellow, `OK` green - beside the same words; piped, redirected or with `NO_COLOR` set there is no color,
and `--color=always|never` decides it for one run. `--json` says the same as one JSON object, for a program:
`findings` with the network block proof after the machine checks and before private files, each with
`check`, `state`, `detail` and `remedy` (`null` when `OK`); `notes` for what
is installed and not used and for the failure log, each with `kind`, `file` and `detail`; `paths`; `process`;
`version`; and, where the daemon answers, `functions` and `protections`.

It carries no color whatever `--color` says, and exits as the text does. Only `MISSING` fails the command (exit 69); a degraded
machine runs tasks. A machine using slirp4netns rather than pasta, for example, is not ready: only pasta maps
this host's loopback, where a task's git gate listens, into a container, so every start is refused until the
package `passt` is installed and podman uses it.

The text report shows all machine checks, private files, forges, review holds and KeePassXC before the
network block proof. Each finding is printed and flushed as its check finishes, so an earlier line
is visible while a later check runs, including when output is piped. The `proving` line is flushed
before the proof starts. The proof starts a throwaway task and
reports its finding when it finishes. Doctor answers only after the throwaway task's helpers have ended, within a
grace the machine's limit factor scales; a helper that still runs, or a record whose process cannot be verified
while its pid runs, is named with its pid, is never signalled when unverified, and keeps the task's state, and the
finding is `DEGRADED`. The KeePassXC lines check what identity commands need with
`--keepassxc`; doctor reports them even when those commands are not used. For example, an excerpt
from a healthy report:

```text
podman              <version>
...
private files       this account's alone
forges              no installed adapter describes a review service
holds               nothing held
keepassxc-extension  it has its SSH agent extension
...
network block       proving: starting a throwaway task
network block       held in a throwaway task from <image>
```

With `--json`, the complete report is printed once after the proof finishes; it has no progress line.

An adapter hidden by another copy is named with both halves:

```
not used /usr/libexec/porelo/adapters/<name>/adapter
         hidden by $XDG_DATA_HOME/porelo/adapters/<name>/adapter
```

An adapter whose describe is refused - it does not answer, names a contract or version Porelo does not speak, or
describes another name than its directory's - is said as `not taken <file>` with the reason. A program left in a
directory adapters were found in before (`agents/`, `ecosystems/`, `transports/`, `builds/`, `agents.d/`) is
not found; it is said as `not used <file>` with the `mkdir` and `mv` command that moves it, and nothing is moved.

The `usage limits` line names the installed agents that cannot tell Porelo a usage limit is reached, those whose
describe leaves out `read-usage` as `porelo agents --verbose` shows it, or says `reported by every installed agent`; it
is `OK` either way, since a program that starts tasks only cannot hold a start back for those agents' limits.

The `unrecognized state` line is `MISSING`, so doctor exits 69, while the transport records under
`$XDG_STATE_HOME/porelo/transport` hold a path their current layout, `<scheme>/<kind>/<project>/<conversation>.json`
for `addresses`, `displays` and `enrolled`, does not keep: a file or link where a directory belongs, such as an older
layout's file for a whole project, a record over 1 MiB, or a record that is no JSON object. Every task start is refused while one is
there. The line names each path as `unrecognized <path>` with the `rm -r` command that removes it, or as
`unreadable <path>`; a path holding a control or format character is shown with `?` and has no command to copy.
Porelo reads, moves and removes none of it, nor does `porelo prune`; nothing of an older layout is carried over.

The `projects` line is `DEGRADED` for a project whose file exists but does not read, and names the file's error on one line
and the file to correct.

The `podman` line is `MISSING` when podman fails with `cannot re-exec process to join the existing user namespace`
and `libpod/tmp/pause.pid` in the runtime directory names a process that does not run: a podman call was ended while
it started podman's pause process, and every call fails while that file is there. The line names the file to remove,
as a failed task listing does. Porelo removes nothing of podman's, and a file that is a link, is not a process id or
names a running process is not reported.

The `hooks registered` line is `DEGRADED` when the hook files are of another version of Porelo, as after an upgrade: the
next start of a task renews them, and is refused where it cannot. It is `MISSING` when no hook files are there, when a
program they name is gone, or when another file in `containers.conf.d` points podman elsewhere.

The `image storage` line is `MISSING` when a default access list (`setfacl -d`) on the folder podman keeps its layers
in lets the group or others write, as a list on the home folder is handed on when podman makes its storage. `/etc/porelo`
in an image built there is then open to the agent, and every start is refused with `/etc/porelo can be written by the
agent's user` or `is not root's alone`. It is `DEGRADED` when only a layer there has such a list, which may be of an image
no task is made from. A layer this account cannot enter, as podman's mapped copy of an image belongs to another uid, is
left out and counted, and changes nothing about the state; a start asks the image itself. The line names the folder and
the two steps that mend it:
`podman unshare setfacl -R -k` on that storage with no container running, then `porelo task prepare --rebuild
EVERYTHING` for each project, since an image keeps the rights it was built with. Porelo changes nothing there itself. A
list that lets others only read is not reported.

### Message checks

The `messages` line says whether this machine can carry its projects' messages. For each project that names a
transport, the transport must be installed and answer `describe`, and where every address its messages reach is on
loopback, something must take a connection there within a second; a server elsewhere is not asked. Any of these
failing is `DEGRADED`, a project file that does not read `UNKNOWN`, and a machine whose projects name no transport
`OK`, needing none.

### Daemon hardening

`daemon dumpable` is about the daemon, the process that holds the vault's secrets, not about `doctor` itself: `no`
when its entries under `/proc` belong to root, which is how the kernel shows a process that cannot be core-dumped or
traced by its own user; `yes` with the restart that fixes it; `not running`; or `unknown`. `--json` carries it as
`process.daemon` with `pid` and `dumpable`.

### What the daemon offers

The `functions` and `protections` lines print the running daemon's answer to `Describe`, the daemon's method that
says which functions of its contract it offers and which protections it keeps for a task that runs here now
([what the daemon offers](running.md#what-the-daemon-offers)). Only the daemon knows what it registered, so doctor
asks it and adds nothing; `protections` says `none` where it names none. Where no daemon answers, one `functions`
line says so and why, and `--json` carries neither key.

### gVisor

The `gvisor` line says whether this machine can run a task under [gVisor](security.md#a-task-under-gvisor), its
release and what such a task lacks. A machine that cannot is a fault only where a project of this account asks for
`gvisor`: the line then names the projects and the one command an administrator runs, which `porelo setup` prints too.
An older release that still carries a task is no fault, and the line names both releases. Where gVisor can run, the
`network block` proof is made under it as well.

### Forge file checks

The `forges` line says whether the [forge file](#forge) can be read and is this account's alone; a file another
could write has every forge's comments read as extended, and is `DEGRADED` with the `chmod` that mends it.

### Vault, daemon and waiting messages

The `vault` line says whether a vault exists yet. The `daemon` line says whether `porelod` runs, and
whether it is the same version as this command: after an update it restarts itself, and the line says
when one did not (see [After an update](running.md#after-an-update)). The daemon answers the same
checks, and a `ready` flag by the same rule, so a machine is never ready to one and not to the other.

The `messages waiting` line appears only while the vault is locked and a message waits for it: a task's finished
message not yet sent, or a signed one that arrived for a task and is not yet delivered. It says how many, as
`DEGRADED` with `porelo vault unlock`, which sends them; when the mailboxes cannot be counted it says `UNKNOWN` and why.

The `stored addresses` line appears only while the file of a destination or a model provider is refused because its
address holds a user name or password. It names each one and its file, never the address, as `DEGRADED` with
[what to do about it](credentials-details.md#more-than-one-credential-in-a-task), and leaves the exit code as it is.

The `messages waiting` line never changes the exit code. A message a transport holds for the account's login, not yet fetched while the vault is
locked, lies on the other side and is not counted.

It runs external programs, so it takes a moment and is not something to poll.


## installation

```
porelo installation [--json]
```

Prints the installation's kind, then one line per feature in the installation's order, `matrix`, `forge`, `kvm`,
`vm-pool`, `filter`, `gvisor`, each with its state, and under an installed feature one line per program that
[holds it](feature-locks.md). It reads them as the daemon's `Installation` answers them, and needs neither the daemon nor
an open vault.

- **How the features stand is said by the installation's entry**, `/usr/libexec/porelo-host/installation`, where
  `porelo-host-collection` installed it. It is asked with the account's own rights, and only when it and every
  directory above it are root's and nobody else may write them. An entry that may not be run, fails, does not end in
  time or answers what this Porelo does not understand makes every feature `unread` with that reason; the records
  are not read in its place.
- **Without an entry the installation's records under `/etc/porelo-host` are read**, each only when it and every
  directory above it are root's and nobody else may write them. What stood before Porelo and what is missing is then
  not known and not shown. `gvisor` has no such record: its state is read from its own files.

- **The kind** is `installation` in `/etc/porelo-host/host.yml`, `local` or `host`; with no such file it is `minimal`.
- **A feature's state** is `installed`, `absent`, `installing` or `removing` while a run holds the installation lock,
  `partial`, or `unread`, naming what could not be read. An unread feature is never shown as absent.
- **`already on this machine`** stands behind a feature whose every part was there before Porelo: Porelo uses it and
  takes nothing of it out.
- **A partial feature names its missing parts**, and what a run that stopped halfway was doing. One that names no such
  run was never set up by Porelo; for the filter it is a package not wholly installed.
- **Without the entry, the filter** has no record: its package `porelo-message-sluice-filter` is asked of the package database,
  `dpkg-query` on Debian and Ubuntu, `rpm` on Fedora and the distributions like it. A package removed with its
  configuration files left counts as absent. The setup script asks for the virtual package
  `porelo-message-filter` instead, so another package providing it is a filter to the script and absent here.
- **Without the entry, whether a run holds the installation lock** is read from `/proc/locks` before and after the records, and the
  records are read again when the two differ. The lock file is not checked for its owner: anybody who holds a lock on
  it changes only whether a stopped run shows as running.

`--json` prints the object the daemon's `Installation` answers: `kind` and `features`, each with `name`, `state`,
`stopped` or `reason` where set, `before`, `missing`, and `holders` as `porelo feature holders --json` gives them.

Exit 0 with the answer; 69 when `host.yml` is there and cannot be read, is not root's alone or names no kind the
installation writes, with the reason on standard error and nothing on standard output; 64 for wrong use.

## limits

`porelo limits --line` prints the account's limits line on standard output, one line and nothing else: all four
factors in the order services, machines, polling, retries, each with at least one digit after its dot, exactly as
the daemon's `Limits` answers it as `line`. It reads the account's `config.yml` as `porelod` does, and needs neither the
daemon nor an open vault; with no file, or no `limits:` in it, it prints all four at 1.0. A program not started by
`porelod`, such as a service started at boot, passes the line to its own `--limits`. Under a leading
`--limits <line>`, the line given is what it prints.

Exit 0 with the line; 78 when `config.yml` reads but holds no valid settings (a syntax error, an unknown key, a bad
value), and 74 when it is there but cannot be read, each with its reason on standard error and nothing on standard output, so the caller fails closed and never
takes the defaults for a broken setting; 64 for wrong use, `porelo limits` without `--line` among it.

## settings

`porelo settings --json` prints one JSON object, the same one the daemon's `AccountSettings` answers: `certificateDays`,
`cardDays`, `renewNoticeDays`, `askedAboutDays`, `keptDays` and `checkouts`, the folder a new checkout is made in when its
start names none. It needs neither the daemon nor an open vault, and reads the account's `config.yml` at each call, where
`porelod` reads it at its start; without the file it prints the defaults. `porelo-client settings --json` answers the same.

Exit 0 with the answer; 74 when `config.yml` is there and is wrong or cannot be read, with `reason`
`settings-unreadable` and `words` in place of every value; 64 for wrong use, `porelo settings` without `--json` among it.

## tighten

```
porelo tighten
```

Every program of Porelo starts by making what it and its children create readable by this account alone, whatever the
umask. A machine that ran under an older Porelo still has its mirrors, registry and review checkouts at the old modes:
`porelo doctor` names them under `private files` and exits 1, though the machine can still run tasks, and this takes from each what anyone else had of it and says
what changed. Exit 0 when nothing is left, 1 when a path could not be changed, which that path's line names.

A folder can also hand access on by itself: with a default access list (`setfacl -d`), the system ignores the umask for
everything made in it, and a new folder gets the list too. `porelo` and `porelod` remove such a list from
`$XDG_CONFIG_HOME/porelo`, `$XDG_DATA_HOME/porelo`, `$XDG_STATE_HOME/porelo` and `~/porelo/reviews` when they start, and
stop with 70 and the folder's name when they cannot. From the folders below them `porelo tighten` removes it, and
`porelo doctor` names each that still has one. A list on a folder above, such as the home folder, is never touched.

What a task reads through a mount (its mailbox's `box`, its guide) and an agent's tree staged for a build are open on
purpose, inside directories of this account's alone. They are neither named nor changed: a running task would lose them.
A file with a second name, as an object hard-linked from a person's own clone, gets an inode of its own first, so their
clone keeps its mode. A review shared with someone is a copy a person makes.

## prune

```
porelo prune [--yes] [--including-work]
```

Lists what nothing owns any more, and removes it with `--yes` or terminal confirmation: projects no start placed whose project
file is gone, leftovers of tasks whose container is gone (after 15 minutes unchanged), and images or
records named after projects that no longer exist, and a reviewer's served repository left without its task. Running tasks and placed projects are never
touched. A project whose file exists but does not read is never listed or removed: nothing says it is empty.

**Unreviewed work is kept**: an unreviewed push, a stopped task's workspace, a held or unsent
message. `--including-work` removes those too. The clearance journal is always kept.

## clear

```
porelo clear [--yes] [--dry-run] [--force]
```

Clears this account in one step, for when you are done with a machine: every project as
`project clear` does, the tasks of `default`, then what each transport keeps for the account (a
homeserver it runs, say). With `--dry-run`, or without `--yes` when no terminal is available or `--no-input` is set, it lists all of it and removes nothing. The vault, your keys
and the installed packages stay: clearing is not uninstalling. `porelo vault clear` removes the vault.

Each line says `removed`, `would go`, `not removed` with why, or `for you`: a deploy key made by an
earlier version to remove at its forge, or this machine's line to take out of a project's
`machine-signers`, a file an earlier version had a project list and nothing reads any more. Each
earlier key is still forgotten here and named once. What this machine kept of each transport's conversations goes,
but the names of the closed ones, which stay refused; a `stays` line names each closed room the clear left on its
transport, as [`project clear`](#clearing-a-project) names it, also where the removal failed. A later clear names the
rooms again, by their conversation's name: with nothing else left it says `nothing to clear` and then the `stays`
lines.

Removing it at the forge
needs the forge's administration right, which your token for git does not need; changing
`machine-signers` needs your signed commit. Clearing attempts neither. It refuses, before it removes
anything, while work waits at the gate, a task runs, or a stopped task of `default` holds work or left no record of
what it holds; each is named with its reason, and `--force` clears those too. Run again, it says there is nothing to
clear.
With the vault locked, the earlier keys it cannot read are said to be unreadable, never answered as
none.

A deploy key made before 0.5.0 carries the project's earlier name in its title at its forge. Porelo never lists such a
key: it is yours to remove.

## panic

`porelo panic [--dry-run]`, or `porelo task stop --all`, stops every running task and helper. Each stop of everything
is one line in `stops.log` in the state directory - when, who, from where (`cli` or the daemon), what stopped and what
survived - written even when nothing ran; the daemon's `Panic` answers that line as `journalled`. Nothing is removed; everything can be
started again.

`porelo panic` (not `task stop --all`) first sets the account's emergency hold, before it lists the tasks: from then
on every start that runs an agent with nobody attached is refused (exit 75, `StartsHeld`), whoever makes it, until the
person runs `porelo lift emergency`; an attended start goes on. A stop with nothing running sets it too, and a second
stop keeps the hold that stands. The hold lies in the account's own state (`starts-held-emergency.json`); one that does
not read stands as held. A hold that cannot be written is said on standard error and the command ends 70, with the
tasks stopped all the same. `--dry-run` sets nothing and says that a stop would hold. The daemon's `Panic` answers the
hold as `hold` and a failure to write it as `holdFailed`.

A stop ends 0 only when no task it stopped still has its container running: a container counts as stopped only when
the runtime answers a stopped state for the id Porelo recorded, and anything else - stopping, paused, unknown, a failed
question - counts as still running. `task stop`, `task stop --all`, `panic`, `task remove`, `clear` and `project
remove` name each survivor on standard error as `porelo: still running: …` and end 70, and a removal that is not
confirmed keeps every record of the task, so a later stop or removal still finds it.

A helper and every process it started get SIGTERM and up to 2 s to end. `task remove --force` then sends SIGKILL to
whatever of them still runs and waits up to 2 s more; without `--force` nothing is killed. A process that has exited
and only waits for its parent to reap it (a zombie) counts as stopped.

## lift

The host's administration holds an account's unattended starts with a hold of kind `host`, by `host:porelo-host`,
while it locks the person (reason `lock`) or is taken down (reason `down`): `porelo-host starts hold` and `starts
release` set and take `down`, and the person's lock and admission set and take `lock`. The host's program writes it as
the account, in the account's state under `starts-host/hold.json`, beside its lock `hold.json.lock`, through a staged
file there. While `down` stands, every start is refused, including an attended start, a stopped task brought back
and the person's own `porelo task start`. `StartsHeld` names the hold and says that the host is being taken down and
starts go on after its up. Taking `down` allows attended starts again; `lock` alone holds only unattended starts.
The creation gate checks under the hold's lock before making the container and checks again after it is made.

The two steps it runs as the account are the host program's, hidden from the person's help and from the command
list: `porelo host hold-starts <reason>...` sets the reasons given, making the hold where none stands, and `porelo
host release-starts <reason>... [--hold <reason>]` takes the reasons given and sets each `--hold` reason in the same
write, so the hold never lapses between (an admission during a down takes `lock` and holds `down`). Both need
neither porelod nor an open vault, wait a few seconds at most for the hold's lock, and answer one JSON line,
`{"reasons", "changed"}`: the reasons read back after the write and whether they changed. Exit 64 for a reason other
than `lock` or `down`, 70 when the lock is not had in time, the hold that stands does not read, or the write cannot be
made or read back. Each change writes the event `starts-held` with the reasons left; taking the last one writes
`starts-lifted` first, and does not happen when that event cannot be written. The hold stands while one
reason is left; a refused start names it as held "by the host (lock, down)". A file that does not read stands as held,
named by a digest of what it holds, and the host's commands do not change it. No person lifts it: `LiftStartsHold`
answers `NotLiftable`. The hold stops honest starts; the account's own processes could rewrite their own state, so it
is no guard against the account itself.

`porelo lift emergency` is the person's Go on after an emergency stop: it ends that hold alone, starts nothing the stop
stopped, needs neither porelod nor an open vault, and ends 0 also when nothing is held. A lift whose event cannot be
written does not happen. Over the socket it is `LiftStartsHold("emergency", id)`; a hold of kind `host`, which the
host's administration sets, is `NotLiftable`.

`porelo lift restart` is the person's Go on after a restart of the host. After a restart, every start of the account
that runs an agent with nobody attached is refused (exit 75, the daemon's `StartsHeld` naming the hold): a new task
with a prompt before anything of it is made, a stopped task brought back by a prompt or from its inbox, and every run
from a task's inbox. An attended start, `--restarted` and every method that runs no agent go on. The account keeps the
boot it last let go on, as the kernel's boot id and the start of PID 1 (the boot id alone where PID 1 is hidden), in
its own state; another boot, or a record that does not read, is a hold. The first boot after Porelo came holds
nothing.

The lift keeps the present boot and lets this account alone go on; another account's hold on the same host stands. It
needs neither porelod nor an open vault, and ends 0 also when nothing is held. It writes the account's own state and
asks the runtime which tasks exist, to list those the restart interrupted. Over the socket it is `LiftStartsHold(kind, id)`, refused `NotHeld` when that hold no longer stands
(a second restart set another) and `NotLiftable` for a kind a person does not lift; neither a task's endpoint nor an
MCP client offers it. The event log records a hold when it is first read (`starts-held`) and each lift
(`starts-lifted`, with who).

The lift also brings back what the restart interrupted. Before the hold reads as lifted, it lists every task of the
account whose container does not run and whose work record has no end - one that was running when the host went down;
a stop, a panic, a run's own end and a removal write that end. An unattended task on the list comes back as a start of
it by name would bring it back: its container, helpers and kept tokens, then its agent from its inbox, continuing its
session, never its first prompt again; nothing is certified, asked or drawn from a stock, and its caller key makes no
claim; the run limit is the one its start recorded, and a certificate that ended refuses it. Where porelod answers,
`porelo lift restart` asks porelod's `LiftStartsHold`, so porelod lists and brings the tasks back at once, and again
when it starts and at every sweep; only where no porelod answers does the command lift, list and bring them back
itself and name each. A task counts as back once its container runs again and its agent's run from the inbox has
begun, never when that run ends; a pass claims one task at a time, reading its container and its record again just
before it starts it, so a task stopped, removed or started by hand meanwhile is not started. A task a person drove is not started: nobody is at its terminal,
and `porelo task attach` or `porelo task start --restarted` brings it back as before. `LiftStartsHold` answers the
names it listed.

Each task a restart took says how it stands, as `afterRestart` with its reason (`afterRestartWhy`) in `List`, `Watch`,
`Records` and `porelo task status --json`, which also answers the record's `endedAt` and `resumedAt`; `Records`
answers the same standing `List` does, also while the hold stands: `HELD` before the Go on, `WAITING` on the list,
`BACK` once it runs again (`resumedAt` says when), `NOT_BACK` with the reason it could not, and `PERSON` for a task a
person drove. A task with no work record is `NOT_BACK` from the start, with its event. A task stays on the list, and
waits with its reason on its record, while the vault is locked or another hold stands, or when its start was refused
for a reason that may clear (a locked vault, a hold); it comes back after the unlock without a new Go on. It leaves the
list, and its record keeps no standing, when it is stopped, removed or started by a person. A second restart before
the pass keeps it waiting: nothing comes back until its Go on. The list is kept with the boot it belongs to, in a file
only the account owns; a list of another boot, or one that is a link or another account's, brings nothing back. A task that cannot come back - its certificate ended, its start refused - is named and not tried again; the
person's own start is the way. Two lifts, or a porelod restarted in between, bring nothing back twice. The event log
records each `task-back` and `task-not-back`.

## keep

`porelo keep <dir>` copies the tasks' usage records, `usage/*.jsonl` in the state directory, into `<dir>/usage/`, up
to each record's last complete line, and their work records, `work/*.json`, into `<dir>/work/`, and nothing else. It
writes the copy into the directory it is given; taking it elsewhere and when are the caller's. `porelo keep --restore
<dir>` puts them back before a task starts, and is refused with exit 69 while a task runs or when the runtime cannot
say. A directory kept before the work records were is restored as it is.

A longer record is never shortened, in either direction, and only complete lines are copied. Once a removed task's
record holds all of what was kept under the task's own name, that copy is dropped, so a restore gives no request twice. Two records that differ before the shorter one ends are named,
both stay as they are, and the others are still copied. Exit 0, or 70 naming what could not be read or written.

A work record is rewritten whole as its task goes on, so it is taken whole: a copy of the same task's record (the same
`task` and `startedAt`) takes the machine's at a keep, and a restore leaves the machine's own, which is never older.
A removed task's record drops the copy kept under the task's own name, and a record of another task of that name is
named, both left as they are. A file that is no work record is named and not copied.


## feature

A feature is a part of the installation that can be taken out alone: `matrix`, `forge`, `kvm`, `vm-pool`, `filter`,
`gvisor`.
It is installed while its lock file `/run/porelo-features/<feature>.lock` exists; [feature locks](feature-locks.md)
defines the lock, the record and the removal for every program.

`porelo feature holders [<feature>] [--json]` prints every installed feature, or the one named, with every process
that holds its lock: its program, account, pid, since when and why, from its record, or its program name and "gave no
reason" when it wrote none. A named feature that is not installed says so. `--json` writes one object,
`{"version": 1, "features": [{"feature", "installed", "holders": [...]}]}`, each holder with `holder`, `user`, `pid`,
`start`, `since` and `why`, or for a lock without a record `holder`, `since` and `why` null and `comm` set. Exit 0;
64 for a name that is no feature's; 69 when the locks cannot be checked.

`porelo feature hold <feature> --why '<text>' -- <command> [<argument>...]` takes the feature's lock, writes the
record with the reason, runs the command without the lock's descriptor and lets go when it ends, as `systemd-inhibit`
does. The reason is at most 200 characters on one line, and every account on the machine reads it, so it names no
project, secret or path. Exits with the command's status; 64 for a wrong name, a reason the record refuses or no
command; 69 when the feature is not installed or its lock cannot be checked; 75 when the feature is being taken out,
and the command does not run.

`porelo feature take <feature> --until-pid <pid> [--at-most <seconds>]`, as root, takes the feature's lock exclusively
without waiting and hands it to a detached `porelo feature keep` in a session of its own, with no tie to the caller's
terminal or pipes, which keeps it until the process `<pid>` ends (matched by its start time), the lock file is gone or
replaced, `--at-most` seconds have passed (1 to 86400, 900 by default), or root gives it back. It is how a removal
whose steps run in several processes (a package's scripts, a playbook's tasks) holds the feature to its end. Exit 0
when taken; 64 for a wrong name, a pid that names no running process or an `--at-most` out of range; 69 when the
caller is not root, the feature has no lock file or the lock cannot be checked; 75 when the feature is held, every
holder printed.

`porelo feature give-back <feature>`, as root, ends a lock `take` keeps for the feature at once, for a removal that
failed after taking it. Exit 0 when no lock is kept any longer, whether one was or not; 64 for a wrong name; 69 when
the caller is not root, or when the feature is still held exclusively after five seconds by a removal that is no kept
lock.
## daemon

`porelo daemon connect` copies bytes between standard input and output and the daemon's socket, for use as an ssh
`ProxyCommand`. What passes is HTTP/1.1. The daemon is `porelod`; see [the daemon](running.md#the-daemon).

## service

`porelo service connect <name>`, run on a host over ssh once per connection, joins its standard input and output to
the Unix socket the host serves that entry on, as its root-owned `/etc/porelo-host/host.json` names it, so a window on another machine carries one service through one ssh
channel with no port of its own. It connects as the person, so the gate behind the socket takes the login from the
peer's credentials as for a local client; it carries no credential, reads no card and resolves no name.

The names are the `name` of the entries of that file's `services` list (`forge-web`, `forge-git` and `transport`
on a host that serves them); each entry's `socket` is the path it is served on. An entry with no `socket` is not
served here.

An entry with no `socket` still owns its name: a transport of the same name is not looked up for it, and the
connection is refused (69) as one that gives no socket.

A name that is no entry of that file is looked up in the `sockets` the installed transports' `describe` reports. A role
that exactly one transport reports connects to that socket; a role two transports report is refused (69) naming both.
Otherwise a name that is an installed transport's own connects to its only socket; a transport that reports none, or
several, is refused (69) in those words, naming the roles it reports, so no role name is special. A transport whose
`describe` is refused or cannot be run is named with the reason in these cases: it is the transport the name
asks for (refused, 69); nothing resolves the name and some describe failed (refused, 69, naming each such transport
and its reason); or one other transport reports the role, which still connects, with a line on standard error naming
the transports that could not be asked. When the host's own file cannot be read and no transport resolves the name,
that is the refusal (69), not an unknown name. Every name and role shown in a message has control characters removed.

### Socket trust and connection exits

Before connecting it checks that the socket is a socket nobody else may write and that every directory above it is
root's and written by root alone, since the socket's own owner is the service's account. Standard output carries the
service's bytes and nothing else; the end of standard input half-closes the socket, and the service's end ends the
command.

Once nobody reads its standard output any more, it closes the connection to the service and ends within seconds, though
the service is silent or goes on sending. Silence alone never ends it. Where the system cannot say whether standard
output is still read, a line on standard error says so, and the command may stay until the service ends.

Exit 0 when the service ends; 64 for a name the file does not list; 69 naming the name when the host serves none (no
socket), when its socket refuses, or when the socket or a directory above it is refused; 70 when the connection fails
while carrying or nobody reads its standard output any more.

## completion

```
porelo completion bash > $XDG_DATA_HOME/bash-completion/completions/porelo
porelo completion zsh  > <a-folder-in-your-fpath>/_porelo     # in $fpath before compinit
```

The deb and rpm packages already install completion; this is for a copied binary or a non-standard
completion directory. TAB offers the names each command can use (running tasks for `attach`, all
tasks for `stop`, projects for `project remove` and `project clear`). `task start` completes only its options. Pressing TAB
never changes anything.

### Names and container lookup

**Names.** No command asks for a missing name; a missing or unknown one is refused with the names
that would work.

- `--project` takes a name from `porelo project list`, never a path.

- A task works on one repository. In a checkout without `-p`, it is the checkout's repository. With
  `-p`, name it with `--repository`, even if the project has only one. The project's own repository
  (holding `project.yml`) is named after the project, and a task works there only in a project that lists no others.

- A task name is lowercase letters, digits and hyphens, starts and ends with a letter or digit, is not
  only digits, is none of `people`, `person` and `review` (the names a message gives the room's people, a person's own
  note and a review thread), does not begin with `porelo-`, the beginning of a container's name, or end in `-rescued`,
  which the gate puts after a task's name for its rescued work, and its name in a transport's contract,
  `porelo-<project>-<task>`, is at most 64 characters. A container name such as `porelo-myproject_backend` is taken
  as the task its recorded identity names, `backend`.

Task lookup checks the recorded container id and the project label or saved sidecar; the task and project
are taken from those, never read out of the container's name. It accepts legacy `porelo-<project>-<task>`
names and, with an explicit logical-task label, `porelo_<task>` in project `porelo` (`porelo-<task>` for
one made before) or `porelo-<project>_<task>` elsewhere. An exact actual name takes precedence over a
logical name; ambiguous or inconsistent ownership is refused. Hyphens and numeric suffixes are part of
the task name. Existing containers, state directories and sockets keep their actual names.

A new task is made under the new form: `porelo_<task>` in project `porelo`, `porelo-<project>_<task>`
elsewhere, with the project's `short` and the start's `--short` in place of either name when given. No
other project's task has either form. A start by logical name finds a task made before under its old
name and brings it back; it is never made again under the new one.
