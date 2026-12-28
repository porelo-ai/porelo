# How Porelo works in detail

Task isolation, gate behavior, credentials, network access and message handling.

## Platform requirements

Linux and podman 5 or newer are required. Older Podman versions cannot map the machine's loopback into a container.
Ubuntu 24.04 ships podman 4; Fedora, Debian 13, RHEL 10 and Ubuntu 25.10 or later provide a suitable version.
`porelo doctor` checks the machine; see [getting started](getting-started.md).

## A task

A **task** is one container doing one piece of work for one project, with one agent inside.

A **container** isolates a program from the host. Porelo's containers are **rootless**: your ordinary user account builds them, not the machine's administrator, so even the
worst case inside has no more power over the machine than you do, and much less. The container is
granted none of the special powers a container can have, and nothing inside can gain powers it did
not start with. The agent runs as an unprivileged user called `agent`.

### Task identity

A task has a name, unique within its project. Without one, it is named after its repository. That
name is the container's name, the name of its work at the gate, and the name of its log files.
The name is not what makes a container a task, though: anything that runs as your account can start a
container with any name and any labels.

**Porelo records the id podman gives the container when it is
made**, and a container is one of its tasks only while its id is that one. Every act on a task - start,
stop, remove, attach, its screen - goes to the recorded id, and podman's hooks check it before they give
a container a firewall.

A container that only looks like a task is not listed, not
stopped and not touched.

### Start sequence

`porelo task start` performs these steps:

1. Porelo reads the project's settings: which Linux to start from, how locked down the project is,
   and what the agent may reach.

2. It builds the **image**, the recipe the container is made from: the Linux the project named,
   then the agent, pinned and checked against a fingerprint of its exact bytes, then the project's
   own tools. `--dry-run` shows the recipe without building it.

3. It starts a resolver and a proxy for this one task on your machine, which know the names it may
   reach, writes a firewall that opens the way to them, and loads it before the agent starts. If any
   of it fails, the task does not start at all. This is **failing closed**:
   the failure is "nothing runs", never "runs unprotected".

4. It puts a copy of your repository inside as `/workspace`, cloned from the gate rather than from
   your working directory, so nothing the agent does can change your own files.

5. It prints what it wired up: the agent, the stand-in token, the ruleset, how many names resolve,
   the gate. Those lines are the security model in short; read them.

6. The agent works. By default you are in its session; `--attach shell` gives you a shell instead,
   and `-P "do this and that"` runs it **unattended**, with nobody watching.

An interface that starts an attended task over the daemon's `Start` (mode `AGENT`) can set `openSession`: the agent's
session then starts at once in the task's own screen, with nobody attached, as a first `porelo task attach` would
start it. The prompt is its first turn, no time limit applies, and the session stays up: a person attaches to it
later, and `porelo talk tell` wakes it. `Start` answers once the session stands; a session that cannot be started
ends the start with its reason, the task kept running and the prompt kept for the next attach. `openSession` with
any other mode is refused as wrong use before anything is made.

### Retention and resumption

**A task is kept until you remove it.** Leaving it does not end it, and `porelo task stop` keeps the
container, the workspace and any work that never reached the gate. `porelo task start` with its name
brings it back. Only `porelo task remove` destroys anything, and it refuses while work has not
reached the gate unless you say what to do with it. `--rm` at start throws the container away when
you leave.

An unattended run goes on, and keeps writing its log, when the process waiting for it ends: the command
that started it, or a restarted `porelod`. Within a minute of the run's end, or at its own start if the run
has ended by then, `porelod` records the end, takes the task's result and session, and cleans up as the start
asked. The run's tool calls are then recorded as `CANNOT_SAY`. A run that a restart of the machine interrupted
keeps its record open.

After a reboot nothing comes back by itself: `porelo task start --restarted` brings back
what went down, except a run nobody watches, which stays stopped until it is started again. Where its agent can name the session, a task that comes back continues the
conversation it was having, not only the files; `porelo task remove` forgets it with everything else the
task owns. See [commands](commands.md#task).

The agents differ in what they do inside a task, and in how hard their limits hold: see
[what each agent can and cannot do](agents.md).

## A project, and the project `default`

A **project** is what tasks are started *for*. It is a repository with a `project.yml` in it. A
project of your organization is read at each start: the start fetches the project's repository and
takes the settings from the file there, whose newest change must be signed by one of the project's
admins. A project can span several repositories; a task works on exactly one of them.

The file is short. For the common case:

```yaml
project:
  name: "myproject"
  security_class: "guarded"
image:
  from: "ubuntu:24.04"
egress:
  sets: [maven]
```

Every key is in [the project file](project-file.md). A project never runs; its name identifies its resources.

### The default project

**You do not need a project to start.** Every machine has the built-in project **`default`**, with
Porelo's own settings. A `porelo task start` in a checkout works in
`default`, on the repository named after the checkout's directory, and approved work comes back
into that checkout. `default` is `guarded`,
reaches only the agent's provider, refuses blocked connections without asking, and has no
conversation between tasks: a start there says it has no room and goes on, and a conversation or a
peer asked for `default` is refused, naming a project repository as the way.

Those are its settings
as it comes. A repository in `default` can change them for itself: its checked-in `porelo.yml`, and
your own `.porelo.yml` beside it in the checkout, may hold the project file's form, the project's name
and its repositories aside, and what they change is shown and allowed once on each machine before a
task runs under it. [The project file](project-file.md#a-repositorys-own-settings-in-default) says
how they add up.

## The gate: work leaves only after review

The agent does not push its work to the forge. It pushes to the **gate**: a copy of your repository on
your own machine, the **Git mirror**. In a `guarded` project, pushes land in a holding area, not on
any branch, so nothing you are looking at changes under your feet; an `online` project's gate passes
the task's own branch on to its `upstream` at once. The gate listens on your machine's loopback
only; nothing else on your network can reach it, and only the task's own container is connected to it.

### Mirror storage and checkouts

The mirror is a **bare repository**: git's database alone (its objects, branches and tags, settings and
hooks), with no working tree, which is the form a forge keeps a repository in. Nothing in it is
edited, built or run. Porelo makes it with `git clone --bare --no-hardlinks` from the upstream,
through the machine's own key lending, or with `git init --bare` when there is no upstream yet.

It
sets the mirror to take pushes over HTTP. There is one per project and repository, in Porelo's data
directory (`$XDG_DATA_HOME/porelo`): `mirrors/<project>/<repository>.git`, or `mirrors/<project>.git`
for a repository named as its project. A task's push lands there as `refs/porelo/incoming/<task>`.
Work is done only in clones of it. One is the task's `/workspace` in the container. The other is
what `porelo gate checkout` writes: a new repository of its own whose only remote is the mirror,
with its hooks switched off.

It is not a git worktree, so it shares no settings or hooks with the
mirror.

### Approval binding

A review captures one full commit ID for its patch, log and printed approval command. Use that command
to approve exactly what was displayed. A different pending commit is refused. Without `--commit` nothing is
forwarded, at a terminal or in a script: approval names the waiting commit and the bound command, and exits

70. Signed approval uses the same commit binding.

### Review size and pagination

A review shows the whole diff or says where it was cut. One daemon reply holds at most 4 MiB, so a
larger patch is cut at a file boundary, the files read first kept, and the reply names the files whose
patch it leaves out and the `porelo gate review` command that prints all of it, bound to the captured
commit and base.

Every changed file is
still listed and ranked from the whole change: a dangerous file beyond the cut is still named dangerous.
A review whose file list, commits or log are too large as well comes in pages: the reply holds the first
page of each and says where the rest starts, and the window asks for the next page as a person reads on.

### An online local repository

**A task of `default` is `guarded` unless its start chooses online**, for that one task. The choice is recorded with the
task, so a guarded and an online task of one checkout run side by side: the one's work waits for you and comes back into
the checkout, the other's goes on to the central forge as it is pushed.

**The central forge of a checkout** is the `central` its own files name, your `.porelo.yml` before the repository's
`porelo.yml`, else its `origin`. The start names the address before it makes anything. A checkout with neither starts
guarded tasks alone. The example gives the work a bare repository on your own machine to arrive in:

```
git init --bare ~/shop-central.git
git clone file://$HOME/shop-central.git ~/shop
cd ~/shop
git commit --allow-empty -m "Begin" && git push origin HEAD
porelo task start shop-work --online      # names ~/shop-central.git, then starts
```

To send online work elsewhere than to `origin`, name that place in the checkout's `.porelo.yml`:

```yaml
project:
  central: "https://forge.example/you/shop.git"
```

An online task starts from what the central forge holds. A branch of your checkout with a commit that is not there yet
is refused; publish it first. A `security_class` in the `porelo.yml` or `.porelo.yml` of a repository of `default` is
refused, whatever it says: no file makes a task online.

The agent's branch `porelo/<task>` arrives in `~/shop-central.git` as soon as the task pushes it,
never on the branch you have checked out. You take it as any other branch:
`git fetch origin porelo/shop-work`, then merge it. The gate may replace its own
commits there when the agent amends or rebases. It never replaces a commit of yours: the agent's next push is refused
until its work contains it.

In `guarded`, an approval is the only step that sends work anywhere, and the start settled where to. The work of a task
started in a local checkout comes back into that checkout as `porelo/<task>`, whichever way it is approved, and you push
it on yourself. The work of any other task goes to its repository's `upstream` - the immediate Git destination: the
host's forge or a central or company forge, named in the project file.

### A checkout made of several repositories

A directory that `git subtree add --squash` brought into the checkout belongs to a repository of its own, its source.
A task that starts on such a checkout sends its changes there too.

- **The start asks every source first.** Porelo finds the directories in the history of the branch the task starts
  from. Each needs an address you confirmed for this checkout, has to be readable with your credential, has to hold
  the commit the directory was last taken at, and must not have the task's branch yet. If one cannot take part, the
  start ends with exit 65 before anything is made and names each one and why.
- **An address is never taken from a commit, a remote or `project.yml` without you.** Those only suggest one.
- **A source with newer commits is named.** At a terminal the start offers to pull it into your checkout first, and
  does so only when you say yes.
- **The right to push is asked, not proven.** Where no installed forge adapter covers the address, the start says that
  it could not be checked. A rule or hook there can still refuse the push later.
- **The sources are recorded once, at the start.** A release reads nothing else, so nothing the agent writes can
  change where work goes.
- **Each changed directory becomes a branch `porelo/<task>` in its source.** In a guarded project that happens when you
  approve, before the checkout's own branch is forwarded; in an online one right after the gate passed the push on. A
  source whose directory did not change gets no branch. An offline project sends nothing and asks no source.
- **Porelo makes the source's commits itself.** Each stands on the source's own history and holds that directory alone,
  with the author and dates of the agent's commit. Its message goes along only when the commit changed nothing outside
  the directory; otherwise the message is a fixed sentence, so one repository learns nothing of another. The commits
  are not signed.
- **Nothing is ever overwritten.** A branch is made only where there is none, and goes on only from a commit this task
  put there. Work the agent rewrote after a release becomes one more commit on top.
- **A submodule or a `.gitmodules` file in a source's directory is refused**, in any commit of the release.
- **A source that refuses keeps an approval pending**, and the checkout's own branch is not forwarded; approve the same
  commit again once it is put right. In an online project the agent's push stays accepted, and the source is tried
  again at the next push, when the task's gate ends and when it starts again. What is still open, after a reboot for
  instance, stands in `porelo task status` with the `porelo gate approve --commit` line that sends it.
- **After you merged the branch in the source**, `git subtree pull --squash` brings it back into the checkout.

An agent that may read several repositories can copy from one into another, which no split can tell apart: review what
goes to each, and give a task only repositories it may mix.

### Reading landed work

A task never sees another task's work, with one named exception: a task started to read it.
`porelo task start --read-landed foo-1` (`readLanded` of the daemon's `Start`) starts a reader whose gate shows it, read
only, where `foo-1`'s work landed once a gate forwarded it: `git ls-remote origin` lists
`refs/porelo/landed/foo-1/<branch>`, and `git fetch` brings it as `origin/landed/foo-1/<branch>`.
The daemon's `List` and `Watch` say in a task's row where its work landed, as `landed`: the branch, the ref,
the name a reader sees and the commit, `[]` while it waits.

### Starting on landed work

A new task can start on what another task of the same project landed in the same repository, before that work is on
the starting branch: the daemon's `Start` and `CanStart` take `fromLanded` with the `task`, the `branch` where it landed on
several, and the `commit` the caller expects.

- **Only landed work is a base.** In a guarded project that is approved work, in an online one what the task pushed. A
  push that waits at the gate, and work of another project or repository, is refused before anything is made. A
  `commit` that is no longer the one there is refused with the reason `landed_moved`.
- **The gate keeps the base for the new task** as `refs/porelo/base/<task>`, which no push writes and no other task
  sees. Removing the first task, or a new task of its name, takes nothing from it. It goes when the new task is
  removed; where that task's work still waits for review, it stays until another task takes the name. While work rescued
  from an earlier task of the name waits, a start of that name is refused and offers a free one: the new task's gate
  would reach work nobody judged.
- **The review shows the new task's own commits**, compared with that base. The task also reads what the first one
  lands later, as if `readLanded` named it. Porelo rebases and merges nothing, and a pull request keeps its target.
- **The reply names the commit** the workspace was made from as `baseCommit`, for every start of a new task with a
  gate. For a start on landed work it also says how many commits the upstream's main branch holds that this work
  lacks (`baseBehind`), or why that is not known (`baseBehindWhy`), as in an offline project or when that branch moved
  while it was asked. Nothing is refused for it.
- **Only accepted work is left out of a certified task's signature check.** The gate keeps each commit it accepted: one
  whose whole push passed the signature check of its own task, and one an approval landed. The base and the landed work
  a task reads are left out only when that very commit was accepted or is on the main branch. Any other has the push
  refused at the first commit without the task's own signature, as where an online task without a certificate passed
  work on. A lookup that fails refuses the push.
- **A review says when its base is work nobody accepted**: one line names the commit, since the review does not show
  what is below it.
- **A start that is refused keeps no base**, and one refused for its landed work or its branch forgets nothing of an
  earlier task of its name.
- **Landed work stays after its task's removal**, until a new task takes the name.

`fromLanded` goes with no other choice of the base or the workspace: `from`, `upstream`, `noGate`, `readOnly`,
`allRepositories`, `sources`, or a place at another task's work. The command line has no option for it, and a task's
own endpoint refuses it.

### Going on in a pull request

A new task can go on in an open pull request whose own task is gone: the daemon's `Start` and `CanStart` take `goesOnIn`,
the pull request's address. The task works on that pull request's branch, so no second pull request is made.

- **The pull request is read at its forge**, with the project's read credential. One that is merged or closed is refused
  with the reason `pull_request_ended`.
- **Its branch must be the project's own to work on.** A pull request of another repository, one from a fork, one whose
  forge does not say the branch or its owner, the repository's default branch, and a branch `branch.pattern` does not
  match are refused with 64. So is a repository made of subtrees, whose sources have branches of their own.
- **One task holds a branch.** A branch a task of this machine still holds, a stopped one included, is refused with the
  reason `branch_taken`; removing that task frees it. Off a host, each start with a gate claims its branch with its
  name, so of two starts at once one is refused.
- **The task starts from the pull request's head.** The gate fetches that one branch and keeps the commit as the task's
  base, as for landed work. A branch that is not at the head the forge answered is refused with the reason
  `pull_request_moved`. A start that is refused leaves neither a base nor a record of the branch.
- **What the task pushes goes to that branch alone.** The gate keeps the branch and the starting head for the task's
  life, so both are the same after a restart of the daemon or the machine. A gate that cannot read them refuses the
  push.
- **Nobody else's commit is replaced.** A push, the host's and an approval included, goes only over the starting head or
  what this gate itself last put there. Over anything else it is refused, also where it would be a fast-forward, and so
  it is when the branch is gone.
- **Refused work waits for you.** The gate keeps it as `<task>-rescued` and tells the agent so. `porelo gate pending`
  shows it in every security class, and removing the task leaves it. It goes once a later push that contains it went
  through.
- **An approval asks whether the pull request is still open**, and opens none. With none open from that branch the work
  waits, and `porelo gate approve --branch` sends it to another branch.
- **A certified task signs its own commits only.** Its signature and trailer checks leave out the history of the
  recorded starting head, by its commit id. That head does not count as accepted for it: work on top of it is accepted
  only when that head is, and a review says when its base is work nobody accepted.

`goesOnIn` goes with no other choice of the branch, the base or the workspace: `from`, `fromLanded`, `branch`,
`upstream`, `noGate`, `readOnly`, `allRepositories`, `sources`, `checkout`, or a place at another task's work. The
command line has no option for it, and a task's own endpoint refuses it.

### Reading a waiting push

Work still waiting at the gate is seen only by a task started to read exactly that push:
`porelo task start --right reply --place push:foo-1` (`place.gatePush` of the daemon's `Start`), in the
same project as `foo-1`. Its gate shows that one push, pinned at its head and the base its review
compares with, as `refs/porelo/pinned/<task>` alone; it serves the task's own copy holding only
those two commits, so no other waiting push, not even of another task of the same project, can be
fetched or asked for by its commit, and every push is refused.

Its run's conversation is the push's
threads at the gate, the ones `porelo gate comments` shows, and what it writes there is shown as
`task NAME`; no account is used and nothing leaves the machine, so this serves a machine without a
host forge and an `offline` project alike. Such a task gets what a task reading a pull request gets:
no project services, no `push`, no added credentials, and a clearance that is never `allow` or
`off`.

A push of another project, or a name nothing waits under, is refused before anything is made.
No other task's work is shown.

### Run rights

What a task may do is set by its parts, recorded at its first start and kept: `rights`
(push, reply, open or resolve threads, start, stop, done, report, reject), `readLanded`, and whether it gets the project's services
(`projectServices`). Porelo decides from the place whether a task works on its own work or on
another task's, and holds every start to its own rules: a task at another task's work names its
rights, never pushes and never gets the project's services.

See
[Running](running.md#the-parts-and-place-of-a-tasks-run).
What a task may do, and who decides, is on one page: [What a task may do](rights.md).

### Security classes

Each project has a **security class**, and the class decides, never a flag on a task. `offline`:
no external host resolves and no Git work leaves on its own; the Git mirror is the end of the line,
and `approve` refuses. `guarded`: only what the project declares resolves, and work leaves only after
gate approval. `online`: the gate passes the task's own branch on to the `upstream` at once, for
review on the forge. A task cannot widen its class: adding a
destination to an `offline` project does not open it. See [security](security.md).

### Comments and replies

**A task's comments and replies wait only where its work waits.** At a waiting push at the gate
nothing is held: a task's comment or reply goes into the push's threads at once, shown as
"task NAME", where the task that pushed and the task that reads it see each other's items at once.
Towards a pull request the project's class decides: in a `guarded` project every item waits in
`porelo gate held` until you release or refuse it; in an `online` project it goes to the forge at
once, as the task's branch does; an `offline` project has no forge, and an item for a pull request
there is refused.

Nothing in the task decides it. A submission or a reply no certified key signed goes at a
gate push as a signed one does, since nothing leaves the machine, but its items and resolves are kept in the
push's local threads marked `unsigned`, and `porelo gate comments` ends each such item's or resolve's line with
`unsigned`. A reader of the threads gets `porelo/unsigned: true` on each such item's result; the review profile
has no field for who resolved a thread, so its SARIF does not show an unsigned resolve. Towards a pull request
it is held, marked `unsigned`, in every class, since only the hold shows you that. An item that went at once
is not in `gate held`; the event log has it, as an `unheld` line with its task and place. Towards a
pull request it is never held undecided either: the hold journal keeps it in one entry, released
by the rule, and says for every released item whether the rule or you released it. Its project's
class is read again before it is sent: once the project is `guarded` or `offline` it is not sent;
an item you released is sent whatever the class says now. An item that did not arrive, whoever
released it, stands in `porelo gate held` with the reason until you decide it again.

What a
forge's conversation brings in is still read.

## The vault and the broker: the container never holds the credential

An agent needs a credential, an API key or a subscription login, to talk to its AI **provider**.
Handing that key to the container would mean that any bug, any malicious instruction the agent read,
any careless log line could leak it, and a leaked key works for anyone until you revoke it.

Porelo does it differently:

- Your real credential lives in the **vault**: an encrypted file on your machine, unlocked with a
  passphrase. The vault answers with names, kinds and lengths, never with a value. Lose the
  passphrase and there is no recovery.

- The container gets a **phantom token** instead: random, valid only for this one task, expiring
  with it, and worth nothing to anybody else.

- On the way out, the agent's requests pass through the **broker**, a small process of Porelo's on
  your side that only this container can reach. It drops the phantom token, adds the real
  credential and sends the request on.

- No secret is ever put on a command line, where every user on the machine could read it.

So the provider's website *is* reachable from inside: what is kept in is the credential, not the
traffic. An agent that leaks everything it holds has leaked something that stops working when the
task ends. A key for git stays on your machine the same way, in every class: the gate on the host
uses it, and the container holds neither the key nor a socket that answers with it. See
[credentials](credentials.md).

## Egress: nothing is reachable unless named

**Egress** is the container's outbound traffic. It is denied by default. Before the agent runs,
Porelo loads a firewall that blocks everything, then opens exactly what the project declared:

```yaml
egress:
  sets: [maven, git-hosting]
  domains: ["nexus.corp.example"]     # a host no set covers
```

An **egress set** is a named, reviewed group of hosts: `maven`, `nodejs`, `python`, `git-hosting`
and others; `porelo shield sets` lists them. Naming a set means "reaching npm" is the same thing in
every project. `domains` is for a host no set covers. **Declaring nothing reaches nothing**, and a
new Porelo release with more sets does not quietly widen a project.

The refusal happens one step early, at the **resolver**, the phone book that turns a name like
`forge.example` into an address. It answers "no such host" for every name you did not declare, so no
connection is even attempted:

```
Could not resolve host: repo.maven.apache.org
```

A declared name leads to the task's **proxy**, a program on your machine that reads which name a
connection is for and passes on only the declared ones, without opening what is encrypted. An address
found some other way opens nothing: the firewall lets through only addresses you approved. The proxy
carries web connections alone, so allowing a code-hosting site does not hand the agent an `ssh` channel.
Every blocked connection is written to the task's log as it happens, whether or not anybody is watching. See [reach](reach.md).

### Clearance

**The clearance prompt.** When a connection is blocked to an address that is not allowed yet, a
**clearance** decides what happens. With `prompt`, the default, a desktop notification asks
**Allow** or **Deny**, once per destination and never again, in either direction, so an agent cannot
wear you down by retrying. A question nobody answers within 60 seconds is a **Deny**: the destination stays
blocked for the run, and only a person can still allow it, from the interface while the task runs.

Without a
desktop, or without a notification service on it, the question is not dropped: it waits the same 60 seconds for an
answer from the interface, the task is listed as waiting for it, and `porelo task list --watch` names it above its
table. `allow`, `deny` and `off` (do not ask) are the other modes; choose one
with `porelo task start --clearance` on a machine nobody watches, or change a running task with
`porelo task clearance`.

If your build really needs a host, declare it in `project.yml` rather than
clicking Allow: a clearance is one address on one run, a declaration is reviewed and applies to
everyone.

## Messages between tasks

Tasks whose starts name the same conversation can write to each other by task name, across the project's repositories.
A task whose start names none works on its own.
Where the conversation lives is in [messages between tasks](messages.md#where-the-conversation-lives);
a transport is a package of its own, and [writing a transport](transports.md) says what it answers.

### Filtering

A message passes a filter on the way, both ways. **The filter refuses** what does not belong in a
message between agents - an encoded payload, a key, a file - and the sender is told why. A person can
still read a refused message and deliver it. A project may set `mail.outgoing_filter: reporting`, and
then a task's outgoing message is only reported, never refused; a person holding it is shown what the
filter would have refused. A person can hold a peer and read or release what is held, and nothing is
ever edited. `porelo talk` shows and moves them; see [commands](commands.md#talk).

### Reviewer isolation

A task started as a reviewer, whose recorded parts read another task's work, takes part in no
conversation and writes to its review alone: what it read has not been reviewed, so none of it leaves
the machine. A message it addresses to anyone else is refused by the rule `readsAnothersWork`, the
task is told, and nothing of the message is kept; see
[what the host guarantees](messages.md#what-the-host-guarantees).

## What Porelo does not do

- **The gate is a review step, not a network control.** It holds because the container has no
  credential for your code-hosting account, not because that host is unreachable. A usable token
  left in your work tree could push, whatever the class says. Keep credentials out of the
  repository.

- **The secret scan at start is a net, not a proof.** Before the container is made, Porelo searches the tree the
  task will check out, in the gate's mirror, for the credential forms it knows: forge, provider, cloud, chat,
  registry, Porelo and web tokens, and a private key's header line. Each finding is said with its file, line and
  kind, never its text, as `secret         deploy/key:1  looks like a private key; the agent can read it`.

  The project's
  `secrets` decides whether the start goes on (`warn`, the default) or ends with exit 65 (`refuse`). Only that one
  tree is read: a credential removed in an earlier commit is still in the history the task receives, and a form
  Porelo does not know is not found. A false finding is acknowledged on this machine with
  [`porelo project secret-known`](commands.md#project), never in the repository.

- **Declaring a code-hosting set makes that host reachable.** That is legitimate, agents clone
  dependencies, but it removes one of the two reasons the gate holds. Porelo says so at task start.

- **The image build is not behind the firewall.** The firewall governs the running task; the build
  is when you install your tools, and it can fetch from anywhere.

- **The Fedora package set cannot be complete.** Fedora's package manager downloads from mirrors
  that differ by region and by day, and each one has to be declared. Debian and Ubuntu are covered.

- **A declared host sees what is sent to it.** A task can carry data out in what it asks a host you
  allowed.

## Glossary

| Term | In one sentence |
|---|---|
| Agent | The tool that does the work inside the container, installed as a package Porelo discovers rather than knows by name. |
| Bare repository | A git repository with no working tree: only its database of commits, branches and settings. |
| Broker | The process on your side that swaps a task's phantom token for the real credential on the way out. |
| Clearance | What happens when a task reaches something its rules do not allow: `prompt`, `allow`, `deny` or `off`. |
| Client | Software that talks to one or more nodes and decides nothing itself, such as the CLI. |
| Container | A sealed, rootless room for one task, built by podman. |
| `default` | The project every machine has without a file, `guarded` as it comes; a repository in it may change its own settings, each change allowed once per machine. |
| Egress | A task's outbound traffic: denied unless the project declared it. |
| Egress set | A named, reviewed group of hosts a project may reach, such as `maven`. |
| Gate | The one crossing where work leaves your machine, and where somebody reads it first. |
| Git mirror | The repository's copy on your machine, a bare repository, that a task clones from and pushes to. |
| Helper | A process on your side serving exactly one task, such as the broker or the gate. |
| Image | The recipe a task's container is built from: base Linux, agent, project tools. |
| Mode | How a person is involved in a task: `shell`, `agent` or `unattended`. |
| Node | A running `porelod` and everything it owns, one per user account, not one per machine. |
| Operator | The person who owns a node, the only one who can unlock its vault or approve at its gate. |
| Phantom token | The worthless stand-in a task gets instead of a credential, valid for that task only. |
| Project | A followed repository with a `project.yml`: one security class and one set of destinations. |
| Provider | Who serves the models; a credential belongs to the provider, not to the agent. |
| Repository | One git repository of a project; a task works on exactly one. |
| Security class | Whether work leaves at all and who reads it first: `offline`, `guarded` or `online`. |
| Task | One container doing one piece of work for one project, kept until removed. |
| Upstream | The real remote approved work is forwarded to. |
| Vault | The encrypted credential store, which answers with names, kinds and lengths, never a value. |
| Workspace | Where a task's work lives inside the container, a clone, never a mount of your checkout. |

### Terminology boundaries

**Words we do not use.** *Host* means a destination in an egress set, never a machine; the machine
is a **node**. *Box* is informal for a task's container. *Cluster* and *control plane* describe
nothing here: nodes never talk to, join or discover each other. A *peer* is only ever who a task's
messages are addressed to.
