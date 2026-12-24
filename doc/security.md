# Security classes, firewall and names

A project's security class controls task access and how work reaches the upstream.
Every class uses a per-task packet filter and DNS resolver.

- [How far a task can get](reach.md) describes remaining access, including what the model provider sees.

- [What a task may do](rights.md#the-rules-porelo-keeps-itself) describes task rights and who decides them.

## The three security classes

The diagrams use the same actors and positions; each class changes the path work takes.

| | offline | guarded (default) | online |
|---|---|---|---|
| **In** | cloned from the mirror, seeded once on the host and never fetched again | cloned from the mirror, which the host fetches into from the upstream at the task's start | as guarded, and the gate fetches again before each fetch of the agent |
| **Out** | into the mirror; off the machine only by hand | `porelo gate approve --commit FULL_ID` | the gate passes the task's own branch on at once |
| **Credential in the container** | none | none | none |
| **Review** | by hand, out of the mirror | at the gate, before the upstream | none, unless somebody does it on the forge afterwards |

### offline

*No route for the code: in and out as a file, carried by hand. The agent's model calls still reach its provider through the host.*

No external host resolves and no Git work leaves on its own; model calls reach the model provider
through the broker, declared `egress.host_services` reach the host on TCP 443, and work leaves only
when a person exports a bundle or fetches from the Git mirror. The agent works against the Git
mirror on this machine. There is no route to an external `upstream`, not for the agent and not for a
person inside the container either.

![offline: the agent clones from the local mirror and pushes back to it; the repository comes in as one file a person carries to the machine and the work leaves the same way; only the agent's model calls reach its AI provider, through the host](images/security-classes-offline.svg)

The Git mirror is a bare repository on the host:

```
$XDG_DATA_HOME/porelo/mirrors/<project>.git     # $XDG_DATA_HOME/porelo/mirrors/<project>.git by default
```

Any further repository of the project has its own beside it, at
`mirrors/<project>/<repository>.git`. There is one per repository and per OS user. The agent clones
from it and pushes back into it, so both questions, how history gets in and how work gets out, are
answered on the host, by a person.

#### Seeding an offline mirror

**Getting a history in.** Nothing of Git connects out here, not even on the host: an offline project names no
`upstream`, a start of its task takes no `--upstream`, and a file written on this machine is never fetched. A project
the organization names is the one exception to nothing connecting: its start reads the organization and the project's
repository, as every start does, before the file's class is known, so a machine with no route has its project written
here. The mirror is seeded from one of these:

1. `porelo gate restore`, from a bundle carried here by whatever means a disconnected machine has;

2. the project's own repository, from the clone a start judged, and the task's start says so
   (`seed ... (the judged clone)`);

3. the checkout you are standing in. Committed history only, since a bare clone has no working tree.
   Porelo prints that it seeds from there rather than doing it silently, because the seed decides what
   the agent believes the project is.

A mirror that already exists is never re-seeded.

#### Exporting offline work

**Getting changed work out.** The agent's push lands in the mirror, so the work is on the host the
moment the task ends. From there:

- `porelo gate checkout <name> --project <project>` opens waiting work as a copy you can read;

- `porelo gate backup <file> --project <project>` writes the whole mirror, pending pushes included,
  as one bundle, a single file to carry to a machine that has a route;

- or fetch from the mirror into your own checkout, since it is an ordinary git repository:
  `git fetch $XDG_DATA_HOME/porelo/mirrors/<project>.git`.

#### Offline use cases

**What the class is for.** A project whose upstream must not be reachable from a task, because the
code is sensitive, the agent is not trusted with a route, or the machine has none. Also a project
with no upstream at all, where the mirror is the origin. A person must move any work off the machine.

### guarded

*Review on the host.*

The default, and the one the gate was built for. The agent clones from a gate on this machine and
pushes to it; it never reaches the upstream itself. The gate, on the host, brings the mirror up to the
upstream's branches when a task starts and on `porelo task refresh`, where the mirror was cloned from
that upstream; one seeded from a checkout stays as it was seeded.

The work waits under
`refs/porelo/incoming/<task>` until somebody reads and approves it, and the approve is what forwards
it. Approval names the full commit ID captured by the review. If the task pushes again before approval,
the earlier review cannot authorize that new commit; this also holds for signed approval and stopped tasks.
Omitting the ID refuses with exit 70 at a terminal, in scripts, or with `--no-input`.

Work rescued from a task waits under `refs/porelo/rescued/<task>`, apart from every task's ref, so no task reaches
it, whatever it is named; you review it as `<task>-rescued`. Nobody judged its signatures, so only a person decides
it, and no task takes it for its own checked work.

#### Approval authority

Approval is a separate authenticated operation. SARIF verdicts, suppressions, baselines and empty findings
grant no forwarding authority. Commit-specific review decisions use the full commit ID as their key; a
decision for a different commit cannot authorize this approval.

![guarded: the agent clones from and pushes to the local gate, which alone fetches from the upstream; the operator reviews and approves, and only the approve reaches the upstream — while a dashed path shows work leaving past the approval](images/security-classes-guarded.svg)

#### Manual forwarding and checkout

The dashed path is not a hole in the container. It is a person with their own key, fetching the
agent's branch into their own checkout and pushing it. Nothing stops that, so `porelo gate checkout`
makes the safe way the convenient one: it opens the waiting work as a copy whose only remote is the
gate and in which no hook runs. Two things to know about the shortcut:

- **The gate marks it, where it can see it.** `approve` pushes and deletes the incoming ref, and the
  delete is what empties the queue. A push made by hand leaves the ref. Once the upstream's default
  branch has that work, `gate pending` marks it "already upstream", and `reject` discards it only with
  `--force`, so the record never says thrown away what is live upstream. Work pushed by hand to
  another branch is not found and still reads as waiting.

- **The agent's own working copy cannot be offered instead.** It stays inside the container on
  purpose. A bind-mounted one would let the agent write `.git/hooks/`, which then run with the
  privileges of whoever next runs git in that directory.

- **An editor attached to the container is not made to work.** It would need the editor vendor's hosts or an
  editor server copied in. `porelo gate checkout` is the way to look at the work, and the pre-push guard of
  `porelo gate protect` catches the hand push.

### online

*Review on the forge.*

The agent works against the gate on this machine, as in `guarded`: it clones from it and pushes to
it, and its container holds no key, no socket of one, and no route to the upstream. What differs is
what the gate does with a push. It passes the task's own branch on to the upstream at once, as
`porelo/<task>` or the name the project's [`branch` block](project-file.md#branch) makes, with the key the host
lends for it, and the agent's push succeeds only when the
upstream took it; a refusal by the forge fails the agent's push with the forge's words.

A forge that does not answer
within `limits.pass_on` of the [project file](project-file.md), two minutes unless it says otherwise, fails it too,
saying the forge did not answer, so the agent's push never waits without end and holds none of the gate's slots for
long - unless the forge, asked after for at most 30 seconds more, holds the push, which it may have set before it
stalled.

A wait for another push
of the same task counts toward that limit, and a push that failed puts the gate's ref back only while it still holds
what that push wrote.

Pushes of one task are taken one after another; one that waits more than five minutes for
another to be judged and passed on is refused, so it can be pushed again.

The gate
refuses a push to any other branch, a tag, a deletion and any other repository, and a push
with a commit that lacks a trailer the project asks for ([Running](running.md#a-task-with-commit-trailers)); a push with force
to the task's own branch goes through, since an agent that rebases needs it, as long as the branch holds at the
upstream what this gate put there. A commit anybody else put there is never replaced: the push is refused.

That branch is settled at the start: a
start whose branch the upstream holds already, or whose project's pattern matches the upstream's default branch, is
refused before anything is made, so no task builds on a branch that is not its own.

In every mode, a gate takes only commits: a push of an annotated tag, a tree or a blob to the task's own ref or its
rescue is refused, and every ref the push wrote goes back to what it held before. The objects it brought stay in the
mirror, under no ref.

A task that [goes on in a pull request](how-it-works-details.md#going-on-in-a-pull-request) pushes to that pull
request's branch instead. There the gate replaces only the head the task started from and what it put there itself; any
other push is refused and its work waits for you.

Where the task has a certificate, every commit it pushes must carry the task's own signature. Left out is what the
mirror's branches and tags hold already. The landed work it starts on or reads is left out only where the gate
[accepted that very commit](how-it-works-details.md#starting-on-landed-work) or the main branch holds it. For a task that
goes on in a pull request, the head it started from is left out too, for that task alone. A push the
gate cannot judge, for whatever reason, is refused and its ref put back.

While the gate judges a push, the task's ref still holds what was judged before: the push waits on a ref of its own,
hidden from every task, and the task's ref moves only once the push is judged and, where it goes on, taken. A gate that
ends meanwhile leaves nothing unjudged on the task's ref, so neither a review, an approval nor another task takes it
for checked work, and the task's next push brings it again to be judged.

The gate fetches from
the upstream when the task starts, as in `guarded`, and again before each fetch of the agent - at most
once every few seconds, so an agent fetching in a loop cannot make the host flood the forge with your
key.

#### Online review

Nothing is reviewed before it lands. That is what the class is for, and why a project has to
choose it; a task cannot ask for it. The forge builds the branch at once, and the task is told
what its builds did ([Running](running.md)).

![online: the agent clones from and pushes to the gate on this machine and never reaches the upstream; the gate fetches from the upstream at the task's start and before each fetch of the agent, and passes the task's own branch on at once, with the host's key; any review happens afterwards on the forge](images/security-classes-online.svg)

### What the pictures do not show

Every arrow above runs through the same firewall: declared names resolve, everything else is
NXDOMAIN, and only ports 80 and 443 are open to the addresses those names answer with. The gate's
own endpoint is the exception, and it binds loopback. The rest of this page is those two layers.

### What a task can make its gate take

Every task has a gate of its own on the host, which only its container reaches and only with its
token - and the agent holds that token. What it can make the gate do is bounded:

- **A few requests at once.** A gate serves four at a time; the next is answered at once with
  `503` and `Retry-After`, never queued without end.

- **A push is spooled, not held.** A request goes to a file beside the mirror as it arrives, within
  the size limit, and `git` reads it from there; a fetch's pack is written to the agent as `git`
  writes it. Neither is ever in memory whole.

- **A scope of its own.** The gate and every `git` it starts run in a systemd scope with
  `MemoryMax=1G`, `TasksMax=256` and half the default CPU weight, after a resume as at the first start.
  Exceeding one ends what exceeded it, never `porelod` or another task.

- **Arguments byte for byte.** Every program Porelo or porelo-host starts through `systemd-run`
  gets its arguments unchanged: `systemd-run` is told not to replace `$NAME` and `$$` in them, and
  one too old to know that starts nothing.

An agent that sends requests in a loop or pushes as much as it can slows down its own gate and
nothing else.

### What a program on the host can take

Every program below works on content somebody else made, so each has a bound of memory. One that meets it
ends alone, and the daemon, the other tasks and the next command go on.

| Program | Bound | Set by |
|---|---|---|
| Each `git` that reads what a task pushed | 2 GB for one process | `prlimit --data` |
| Every other `git` | 3 GB for one process, and at most half of what the host lets the person use | `prlimit --data` |
| Each `ssh`, `ssh-add`, `ssh-keygen` and `ssh-keyscan` | 1 GiB for one process | `prlimit --data` |
| Each adapter of an agent, an ecosystem, a forge or a provider, the message filter on one message or on the files given to a start, and each verb of a transport | 1 GiB for one process | `prlimit --data` |
| The message filter on all that waits in a task's mailbox | 2 GiB for one process | `prlimit --data` |
| Each helper of a task: its gate, credential broker, clearance watcher, MCP endpoint, relays, and the ones for builds and sources | 1 GiB and 256 processes and threads together | its systemd scope |

- **A refusal says so.** The command, or the daemon's answer, names the program and that it `reached its
  memory bound of 3 GB`. A project whose upstream cannot be measured for it is recorded with that reason, and
  the others are measured.
- **What the message filter could not judge is not passed on.** A message stays where it is or is held, a
  forge's comment and a file given to a start are not taken, each with the filter's bound as the reason.
- **Only the process that took too much ends.** A helper's scope and `porelod.service` have
  `OOMPolicy=continue`; by default systemd ends the whole scope or service with it.
- **`prlimit` is required.** Without `/usr/bin/prlimit`, from util-linux, none of these programs starts.
- **What `prlimit` sets counts for one process.** Several at once can take more together.
- **Without a systemd user manager** a task's helpers run without a scope, and so without its bounds.
- **`podman` is not held**, since a container would inherit the bound: the project's `limits.memory` holds a
  task and an image build.

### What a shown SVG can hold

A task can show its person a picture with `Show` (see [running tasks](running-details.md#shown-pictures)).
An SVG is a document a viewer runs, so Porelo never hands on the agent's bytes: it parses the SVG on the
host and writes it anew from what it allows, and keeps, numbers and hands on only that cleaned SVG. Its
`size` and `sha256` are those of the cleaned bytes.

- **Refused whole** with `NotAPicture` naming `svg`: XML other than 1.0, a DOCTYPE, an entity of its own,
  a processing instruction other than the XML declaration, a character XML 1.0 does not allow, more than
  10,000 elements, a depth over 64, a root that is no SVG `svg`, and anything that is no well-formed XML.
  The parser reads no DTD and fetches nothing.
- **Refused as too costly to draw**: `use` elements whose `#id` references, followed through the drawing,
  add more than 10,000 instances or lead back to themselves; a root `width`, `height` or `viewBox` side over
  16,384 pixels; `numOctaves` or a convolution's `order` over 10; a blur's `stdDeviation` or a morphology's
  `radius` over 1,000.
- **Bounded while written**: the cleaned SVG is written into a buffer of at most `limits.shown_bytes` and
  answers `PictureTooLarge` the moment it passes it.
- **Kept**: SVG's structural, shape, text, gradient, pattern, clip, mask, marker and filter elements, an
  `image`, and their geometry, presentation and accessibility attributes, written as UTF-8 with no DOCTYPE.
  Its size in pixels is read from the root's `width` and `height`, else from its `viewBox`.
- **Removed**, an element with its whole subtree: `script`, `foreignObject`, `style`, `a`, every animation
  element (`set`, `animate` and the others), `feImage`, every element of another namespace, and every
  attribute not allowed, the event handlers (`onload`, `onclick`, ...) among them.
- **References**: an `href` or `xlink:href` stays on an `image` only as a `data:` URI of a PNG, JPEG, WebP
  or GIF whose bytes are that kind, and on every other element only as a local `#id`. A value calls only color, transform and filter functions, and `url()`
  only as `url(#id)`; a value with a CSS escape, comment or at-rule is removed. A `style` attribute stays only
  when each of its declarations sets a presentation property by the same rule.

Nothing in a kept SVG runs, and nothing in it reaches outside the file. A shown SVG is displayed as an
image, or in a sandbox of its own, and never inlined into a page's DOM, where its ids and classes would
meet the page's own.

## The firewall

- Each task container has its own packet filter.

- Porelo does not change the host's firewall.

- Tasks and OS accounts never share a rule.

A machine-wide filter would combine every task's allowances and lose the per-project boundary.

### Where the firewall sits

The rules live inside the container's network namespace. They are put there from outside, and
nothing inside can reach them. The guarantee is all three facts together:

1. **Generated on the host, before the container exists.** Porelo renders the complete nftables
   ruleset from the project's security class and its declared egress, and writes it to a file. The
   component that loads it makes no policy decision of its own, so an operator can read the ruleset
   before anything runs.

2. **Loaded by an OCI hook** at the `createRuntime` stage, after the runtime has created the
   namespaces and before it pivots into the container's filesystem. The hook runs
   `nsenter --target <pid> --net nft --file -`, with the ruleset on standard input and both programs
   taken from the system's root-owned directories rather than `PATH`.

3. **Unreachable from inside.** The container runs with `--cap-drop ALL`, `--cap-add SETUID,SETGID`
   and `--security-opt no-new-privileges` ([the container's flags](#the-containers-user-and-capabilities)).
   Changing the rules needs `CAP_NET_ADMIN` in that namespace, and the agent has no capabilities at
   all. It can be stopped by the rules; it cannot read them away or widen them.

The container's network namespace enforces the rules; only the host has authority to write them.

### Fail-closed

**If the ruleset cannot be loaded, the container does not start.**
The filter is active before the agent runs.

### Compared with what was prepared

**A start and every resume compare the rules loaded in the task's network namespace with the ones
Porelo prepared, once the container runs and before anything else enters it, any helper that
serves the agent starts or a session is handed out.** The task's authority, the account's tmux
settings and its screen writer go in only after the comparison. A start compares with the rules it
just wrote; a resume, which writes none, with the `ruleset.nft` its start recorded in the task's
state on the host, which no task mounts. Only what a start decides is compared, the output chain and
the ports an allowed address is opened on: the addresses the resolver, a grant or a clearance answer
add while the task runs are no difference. A rule missing or added, a task not found running, a
record that is missing, empty or holds no table of Porelo's, a process that changed while its rules
were listed, and a container runtime that could not answer for the task each refuse with exit 70
(`egress_rules_differ`), one line per difference, the same lines in the task's `hooks.log`, and a
pointer to `porelo doctor`. The task is stopped with its helpers as any failed start or resume stops
it, and kept with its workspace; a new task that only reads is removed, as every failed start of one
is. On a start, its gate, MCP endpoint and clearance watcher are never started.

### Shown from inside before a session

**A start, a resume and an agent's session made anew in a running task go on only once a probe
from inside the task shows the block holding.** The probe runs as the agent's user, with a clean
environment and tools named by their full paths, under a deadline the host enforces:

- a listener of Porelo's own on the host, on a port no rule opens, must not be reached; the task's
  git gate, reached first, shows the way to the host works at all, and where the gate binds every
  interface, the listener binds only the address the task reaches. A task without a gate has no
  way to the host's address, so this part is left out and the refusal says so;
- where the host has a global IPv6 address, a listener there must not be reached from the task
  over IPv6; a host without one gives the task's IPv6 no way out through it;
- a name the task may not resolve must answer NXDOMAIN, and from the task's own resolver;
- the host's upstream resolvers, asked directly over UDP and TCP, must not answer within the one
  second the probe waits for each; a resolver slower than that counts as held. A task for which
  neither the host nor its ruleset names an upstream resolver is refused, since nothing past its
  own resolver could be tried.

What it reached refuses with exit 69 and a line naming it; a probe that shows nothing readable
refuses the same way and says why, a host that resolves none of the names the probe tries
(`example.com`, `example.net`, `example.org`, `iana.org`, less those the task may resolve) among
them, as an offline host does. A new task is removed; one brought back is stopped with its helpers
and keeps its workspace and records. A task that was running already, where a session may be at
work, is stopped only when something was reached: a probe that showed nothing readable refuses
the new session alone. The probe's own refused connections raise no clearance question while it
runs. The image carries `dig` for it.

### What the rules say

- **The output chain drops by default.** Everything else in the ruleset widens that and nothing
  narrows it. A bug that loses a rule fails towards no connectivity, not towards an open container.

- **A permitted name opens web ports, not the host.** Addresses reach the allow sets in two ways,
  both naming a host and never a port: the resolver adds each answer as it gives it, and an operator
  approves one address at a time. Accepting every port would grant far more, notably git over ssh,
  which would let an agent push straight past the gate. So only 80 and 443 are matched.

- **An allowed address is allowed for every name it serves.** The filter matches addresses, not
  names. If a declared host sits behind a shared CDN address, every other site at that address is
  reachable on 80 and 443 as well.

- **DNS reaches the upstream resolvers only from Porelo's own resolver.** Port 53 to an upstream is
  opened for the resolver's sockets alone; the agent's own query to an upstream is dropped and logged
  like any other. See [a resolver of the agent's own](#a-resolver-of-the-agents-own) below.

- **Drops are logged.** Every dropped packet is recorded through NFLOG with Porelo's own prefix. That
  turns a block into an audit trail and into the clearance question an operator can answer.

### Who may change it

Only the operator, from the host. A clearance approval adds one element to an existing set
(`nft add element inet porelo allowed_v4 …`) rather than reloading the ruleset; a reload would drop
conntrack state and kill every connection the task already had. It goes in the same way:
`podman unshare nsenter --target <pid> --net nft …`. The `podman unshare` is needed because a
rootless container's namespaces belong to the operator's user namespace.

#### Opening something while a task runs

Opening a name at runtime is two operations. The name is added to the resolver (see
[widening a running task by name](#widening-a-running-task-by-name)), and the addresses it answers
with reach the firewall through the clearance watcher.

## Names and the resolver

Every task container has its own DNS resolver, and it is the layer that blocks first.

### Where the resolver sits

A dnsmasq of Porelo's own runs inside the container's network namespace, on `127.0.0.1:53`, and the
container's `resolv.conf` points at it.

- **Its configuration is generated on the host** from the security class and the declared domains,
  before the container exists, like the ruleset.

- **An OCI hook starts it** at `createRuntime`, in the container's namespace. It is reaped when the
  container is gone.

- **It answers only the container**, on loopback (`listen-address=127.0.0.1`, `bind-interfaces`).

- **It ignores the host's `resolv.conf`** (`no-resolv`, `no-hosts`). Porelo chooses which upstream
  resolvers allowed queries go to.

### What resolves

**The default answer is NXDOMAIN, for every name.** A name resolves only if the project declares it:
deny by default, widen deliberately, the same shape as the packet filter. For an `offline` project
no external name resolves; only names declared under `egress.host_services` resolve locally to the gate's host address.

Blocking undeclared names avoids confirming that a host exists and raising a clearance question for
every lookup. An undeclared name appears as:

```
Could not resolve host: repo.maven.apache.org
```

- **Every query is logged** (`log-queries=extra`), so a refused name shows up in the audit trail. Each line carries
  its query's serial, so an address is named by the query it answered.

- **Nothing is cached** (`cache-size=0`). A cached answer would keep resolving after the operator
  revoked the name.

#### Resolver and firewall agreement

**Resolving and being allowed to reach are one decision.** Every address the resolver answers for a
declared name is added to the firewall's allow set as it is answered, through dnsmasq's `nftset=`
option, for IPv4 and IPv6. Addresses are not pinned at task start, because large hosts rotate them;
what the container was told and what it may reach cannot drift apart. Without this, a declared host
would resolve and then be dropped, and the operator would get a clearance prompt for something the
project already declared.

dnsmasq must be built with `--nftset`. One built without it fails silently: names resolve and every
declared host is then dropped. `porelo doctor` checks for it.

### A resolver of the agent's own

**An address learned any other way opens nothing.** Only the resolver's answers and the operator's
approvals fill the allow sets. A program that asks a public resolver directly, uses DNS over HTTPS,
or has an address compiled in still has its connection dropped, logged and raised as a clearance
prompt for a bare address.

**Nor can it ask past the resolver.** The resolver's own upstream queries pass the same firewall, so
the ruleset opens port 53 to the upstream resolvers - for the resolver's own sockets only. It runs in
the task's namespace as that namespace's root; the agent runs as its own user, and its packets to the
upstream on port 53 are dropped like any other. So a name the agent wants answered goes through
Porelo's resolver, which answers only what the project declared, and logs what it was asked.

#### Resolver executable

**The resolver is the system's `dnsmasq`, by its fixed path.** The hook that starts it, `porelo shield dns`
and `porelo doctor` take `dnsmasq` from the system's root-owned directories (`/usr/sbin`, `/usr/bin`, `/sbin`,
`/bin`), never from `PATH`, as the hooks take `nsenter` and `nft`: a `dnsmasq` placed earlier there would decide what a
task's names resolve to and which addresses its firewall opens.

A `dnsmasq` only elsewhere, such as under
`/usr/local/sbin`, is not used; the task then starts without a resolver, its hook log says why, and `porelo doctor`
says so. `podman` is still taken from `PATH`: Porelo runs every task through the same `podman`, with the
person's own rights.

#### Resolver trust and declared domains

What this rests on: nothing the agent runs is the namespace's root. A command an operator runs in the
container as root (`podman exec --user root`) could ask the upstream directly. What remains, by
design: a name under a **declared** domain is forwarded upstream, so a declared domain whose
authoritative server the agent controls can still carry data in the names asked - the resolver logs
those queries.

### Widening a running task by name

The names that may resolve live in a file of their own, the only part dnsmasq re-reads on `SIGHUP`.
Appending a line and signaling the process makes the name resolve at once, with no restart and no
window in which nothing resolves. The `nftset=` lines cannot go in that file, which is why the
firewall half goes through the clearance watcher.

The watcher maps a dropped address back to the name the task asked for, also when the answer came
through a CNAME: the chain is followed within one query, by the serial the resolver writes on each
line, so an address never takes a grant from a name it did not answer. The first connection to a
name granted live is still dropped, and the agent's retry goes through. A live grant settles a
verdict nobody gave - a question that ran out, one past the limit, or one still on screen - and
gives way to a person's answer.

Withdrawing a live grant takes the recorded addresses of that name and its subdomains out of the
firewall and removes those address records; established connections run to their end. A subdomain
granted on its own stays granted with its addresses, and an address also recorded under a name
another grant covers stays open. Widening,
withdrawing and every allow of the watcher share one lock per task, so an allow lands wholly before
a withdrawal, which then takes it out, or wholly after it. An allow after the withdrawal - one that
follows the grant, or a person's answer to a question raised before the withdrawal - applies
nothing: no Allow is decided or journaled, a resume never replays it, the interface sees the
question end as `withdrawn`, and the destination is asked about again. The journal keeps the name
an allow that followed a grant was made for, and a resume opens its address again only while a
grant still covers that name. A person's own Allow is replayed on resume as it was given, without
a check against the grants. The order is a counter kept in the task's state, never the clock.
Widening the same name again supersedes its withdrawal. The lock is never held while a person is
asked.

### What happens when it cannot be started

- **The container starts anyway, degraded.** The packet filter still drops by default.

- The agent cannot resolve names, and the hook records the failure.

A missing resolver does not open a network path, so it does not prevent the container from starting.

## The container's user and capabilities

A task's container is created with these flags, whatever its image says:

- `--cap-drop ALL`, then `--cap-add SETUID,SETGID`. The two are added back for one purpose: Porelo's
  tmux server runs as the container's root and drops each window of the task's session to the agent
  with `setpriv`, which needs them.

- `--security-opt no-new-privileges`, so nothing the agent runs gains a capability or a user, whatever
  file it executes.

- `--user root`: the container's own user is root, and **every exec names its user**. Porelo's own
  execs (the session's tmux server, the screen it reads, the files it hands in) run as `--user root`.
  Everything of the agent's (its run, an attached shell, a question Porelo asks it) runs as
  `--user agent`. One method in the runtime spells an exec, and a test fails the build on any other.

### Capability inheritance

Why the container's user is root: measured with podman 5.7, a container whose user is not root gets
every added capability in the ambient set of every exec. An agent holding `SETUID` could make itself
root. Created as root, an exec with `--user agent` holds none, and `setpriv --reuid=0` fails for it.

### Session isolation

What the two capabilities do not give the agent:

- A window of the session leaves root through the root-owned `/etc/porelo/as-agent`. After it,
  `CapPrm`, `CapEff` and `CapAmb` are 0 and `NoNewPrivs` is 1. The same holds for every exec of the
  agent's.

- The server's socket is `/run/porelo-tmux/tmux`, in a directory only root reaches. The agent cannot
  connect, type into the session or set what the next server starts with.

- What the server reads and runs (`/etc/porelo/tmux.conf`, the files it sources and `as-agent`) is
  root's alone. Each start checks every one of them, and every directory above them, for an owner
  other than root, a group or other write bit, or a link. It refuses to start if one fails. A
  person's own tmux file reaches the container as a root-owned copy.

- A start that finds no session ends the server first, so nothing set on it reaches the next one.

### Terminal and tmux limits

What remains: a window's terminal device belongs to root, so a program that reopens it by its
`/dev/pts` name is refused. Its open descriptors and `/dev/tty` work. A person's own tmux file runs
in a root server, so a `run-shell` line in it runs as the container's root. That is the person's own
file, never the agent's.

## The event log

The account records each security-relevant event in `$XDG_STATE_HOME/porelo/events.jsonl`:

- Approval or rejection of work.

- A connection allowed or denied, or a task's clearance mode changed.

- A file handed into a task or taken back.

- Credentials added beyond the agent's own: names and destinations, never values.

- A project file applied or all tasks stopped at once.

- A task comment or reply sent without a hold: `unheld`, with task and place, never text.

- A task made, stopped or removed, and each of its runs begun and ended, with
  [the run's numbers](#a-tasks-life-in-the-log).

`porelo events` shows the log; the daemon's `Events` answers it.

- **A decision names who made it** in the line's `by` field: an approval, a rejection, a clearance mode changed, a
  client's answer to a clearance question, a push arriving at a task's gate, and a task's comment or reply sent
  without a hold. The account's owner is named by its login, a task as `task <project>/<container>`, and an owner
  whose login cannot be read as `unknown`. An answer at the desktop notification is the owner's; a question nobody
  answered and one settled without asking name nobody. A client's answer reaches the task's watcher through the
  daemon, which names the caller its own socket established; the watcher records that name as it comes, since only
  the account reaches the watcher's owner-only socket. The hash
  covers the field, so taking it out of a line, or adding one, breaks the chain there; a line written without one
  keeps its hash. `porelo events` and `Events` do not show it: it is read in the file.

- **A held message's release or refusal names who decided it** in its line of the task's message record, the
  same way: `porelo talk release`, `--refuse` included, and the daemon's `Release` name the account's owner. A
  release is recorded, in either direction, before any pass can deliver the message, and a refusal before the
  message moves: one still in `hold/` after an interruption is refused all the same, and the next refusal finishes
  it, with the sender's answer if none was written and no second line. A refusal is matched by the message's file
  name and id together, so a later message under a refused one's name is held, not refused. When moving a
  released or delivered message fails, a `failed` line follows its decision and the message stays where it was.
  Such a line carries `"schema": 2` and its hash covers every field by name, so moving the name into another field
  breaks the chain; lines written before carry no schema and keep their hash, and a schema this version does not
  know breaks it. `porelo talk verify` checks both.

- **Where a caller is told apart is held by source scans**: a socket's peer credentials are read only in the
  HTTP library's server, the core's peer reader and two named host services; no daemon or command class reads a peer to
  compare its account; and no daemon call is served without naming the callers it answers.

- **Each line has a `number`**, one more than the line before it, so a reader goes on behind the last line it read. A
  line written without one counts as one more than the line before it. The hash covers the number, and a line's `run`
  and `values` where it has them.

- **Each line carries the hash of the one before**, so a line changed in place breaks the chain from there on.

- **Each line's hash also goes to the user's systemd journal**, with the log's path, through `logger --journald`.
  The account can append to its journal and read it, never rewrite it. So rewriting the file and recomputing every
  hash still leaves the original hashes in the journal: `porelo events --verify` names each hash the journal holds
  that the log has lost, each line the journal does not hold, and the first line whose chain breaks.

  Only a line
  ahead of the first one the journal holds, and older than the oldest hash it still holds of the log, may lack its
  own, since the journal drops its oldest entries first; a line added after an anchored one is named whatever date it
  claims, and a log with lines and nothing in the journal does not hold.

- **What it does not prove:** that an event happened when nothing wrote it - a person with the account's rights can
  act without Porelo. Lines older than the journal keeps are vouched for by the chain alone. The account can add
  hashes of its own to the journal, never take one out: an entry it adds makes the log fail to verify, never pass. A whole copy sent off the machine, which would
  survive the machine itself, is not built yet; only [task records](#task-records-sent-off-the-machine) can be sent.

- **It outlives `porelo clear`** of the account: it is the account's history, not a project's, and the clearing
  says so.

### A task's life in the log

A task has at most one open run. It begins when the task starts to work: at its start, when it is brought back, or when
an unattended run begins. The first end closes it. Each line names its run in `run`, 32 hex digits, and holds what it
says in `values`:

| Kind | Written when | `values` |
|---|---|---|
| `task-created` | the task was started | none |
| `run-started` | a run began | none |
| `run-ended` | a run ended | `began`, `outcome`, and `exitCode` where there is one |
| `run-numbers` | after the line that ends a run | `outcome`, `durationMillis`, `requests`, the tokens `input`, `cacheRead`, `cacheWrite`, `output` and `reasoning`, and `toolCalls` |
| `task-stopped` | the task was stopped | `began` and `outcome` when the stop ended the run, else none |
| `task-removed` | the task was removed | `began` and `outcome` when the removal ended the run, else none |

- **The outcome is `done`, `failed`, `stopped` or `removed`.** A run that ends while a stop or a removal ends its
  container has that outcome, whichever process saw its end.

- **The numbers are the run's own.** What the task used while no run was open is counted with its next run; after its
  last run no line counts it. `durationMillis` reaches to when the end was recorded. Another line can stand between
  the one that ends a run and its numbers; `run` ties the two together.

- **A number that is not known is left out, never written as 0.** A stop and a removal do not know the tool
  calls. A run settled later, by `porelod` or a command that found it ended, knows neither them nor its duration;
  a stop or a removal that found the container down already does not know the duration either.

- **These lines never hold a parameter, a command line, a prompt, an output or a credential**: only fixed words,
  numbers, the project, the task and the run.

- **A line that cannot be written is said on standard error and fails nothing**: the task starts, stops and is
  removed all the same.

### Task records sent off the machine

These lines, and no other kind, go to a collector only where a person named it with `porelo telemetry export add`:

- **Off by default and chosen in the command line alone**, for each collector, each kind and each project. No call of
  `porelod` and no MCP tool of a task can add, change or read it.
- **A closed list leaves**: the kind, the number, the project, the task, the run, the outcome, the exit code and the run's
  numbers. The line's own text never does, and an outcome or a run id of another shape is left out. A run's span holds
  the same of its line but the kind and the numbers, with the run's start and end. A metric holds the project, the outcome
  and the kind of token, never a task or a run.
- **Both files are owner-only and replaced whole**: the choice in `$XDG_CONFIG_HOME/porelo/telemetry-export.json` and how
  far each collector is in `$XDG_STATE_HOME/porelo/telemetry-export-positions.json`. One that cannot be read stops the
  export.
- **Over plain `http` whoever is on the way can read the records**, and on a machine several people share another account
  can listen on a port nobody uses.
- **What a collector got stays there** when it is removed here.

What is sent and when is in [sending task records](telemetry.md#sending-task-records-to-a-collector).

## A transport's network

Every transport verb except `setup` runs in a user and network namespace created by `pasta --config-net`.
Before the verb starts, nftables loads an output policy that drops traffic outside namespace loopback, the
addresses in the saved conversation's `reaches` and [the telemetry collector](#the-telemetry-collector). A reach
may be a literal IPv4 or IPv6 address or a host name, with an optional port, or the plain absolute path of a Unix
socket, which is reached through the file system and adds no address and no port.

Porelo looks up each name through the host's resolver at each verb's start and allows only
the returned addresses for that run. A failed lookup or an empty answer refuses the verb before it runs.
The verb runs as root of pasta's user namespace, where it would hold `CAP_NET_ADMIN` and could flush that ruleset:
`setpriv` empties its bounding, inheritable and ambient capability sets and sets no-new-privileges first, so the
verb holds no capability and no exec gives it one back.

Missing pasta, nftables or `setpriv` and a failed ruleset
load also refuse the verb; there is no unfenced fallback. No reach, and no address a name resolves to, may be an
unspecified, multicast, broadcast or link-local address, and a name may not resolve to loopback: a loopback port is
mapped only for a literal loopback reach or `localhost`.

### Loopback and IPv6

Only the loopback TCP ports named in the saved `reaches`, and the port of a telemetry collector on this machine, are
mapped to the host's listeners. Automatic forwarding
and host-address translations are disabled. An IPv6 destination also permits neighbor discovery, limited to
ICMPv6 types 133–136 with a link-local source or destination and hop limit 255. An offline project's verbs keep
their saved loopback port mappings but get no external address allowance and no DNS forwarding.

### The telemetry collector

A verb may also reach one address with its port: that of the collector `porelod` itself uses, which
`OTEL_EXPORTER_OTLP_ENDPOINT` names, else `127.0.0.1:4318`. A transport cannot choose it: a secret it hands back to keep
is refused when its name starts with `OTEL_` or is `TRACEPARENT` or `TRACESTATE`. A collector on this machine is named by
a literal address or `localhost` and has its one port mapped; any other gets an address allowance for that TCP port
alone. No other port of that host and no other host is opened by it. The mapping goes by the port's number, so whatever
listens at that port on any loopback address of this machine (`127.0.0.1`, `127.0.0.2`, `::1`) is reachable, also when no
collector runs there. A collector at another address of this same machine is not reached.

Of a name with several addresses only the first is allowed. The first lookup of a name is waited for at most one second,
times the account's factor for services; past that the verb runs without telemetry, which is said once. No later verb
waits: it takes what the last lookup found, and a lookup older than a minute is made again beside it.

Nothing is opened when `OTEL_SDK_DISABLED` is `true`, for `describe` and `settings`, which send no telemetry, for an
offline project whose collector is not on this machine, for which no name is looked up, or for a collector that cannot
be used: an address the fence opens to no reach, a name that does not resolve or answers loopback, or a setting that is
not a plain `http` or `https` address. None of these refuses the verb. A collector given by name adds no DNS access, so
a verb whose `reaches` hold no name can look it up only in the machine's hosts file.

### DNS for transport verbs

An online verb with a host name in `reaches` also needs DNS inside its namespace. Porelo reads the host's
`/etc/resolv.conf`. If every nameserver is on loopback, pasta maps UDP and TCP port 53 to the host; the existing
loopback rule permits those queries. If any nameserver is off loopback, the ruleset instead permits UDP and TCP
port 53 only to the listed non-loopback nameserver addresses, with no DNS port mapping. No other DNS destination
is added. A missing, unreadable or unusable resolver configuration refuses a verb that needs DNS. Literal-only
and offline verbs need no resolver configuration.

### Transport trust and accepted limits

The fence catches a transport's mistakes. Every verb still has the account's files, Unix sockets and user bus,
so installing a transport trusts it as a program of that account. These limits are accepted:

- **`setup` is the one unfenced exception.** It uses the account's network because, before its first run,
  Porelo does not know the account's homeserver port: the transport picks that port inside `setup`. Every other
  verb goes through the namespace and nftables fence.

- **DNS is a side channel.** A verb with DNS access may ask its resolver about any name. An answer for a name
  outside `reaches` adds no address to the ruleset, but data can leave in the query itself.

- **Addresses are pinned for one run.** Unlike a task's running resolver, a transport's lookups do not update
  its ruleset while it runs. An address that rotates after the initial lookup is refused for that run; the next
  verb makes another lookup through the host's resolver, subject to that resolver's caching.

## Who may stand in for Porelo's sockets

A task's agent reaches the vault proxy through one unix socket, `/run/porelo-vault/vault.sock`. Porelo's relay binds
it inside the task's own mount namespace, through the container's root, in a directory only the task's root writes;
it is not mounted from the host. The agent can connect to it and cannot remove or replace it, and a process of the
account on the host has to join the task to put another socket in its place.

The relay forwards to the broker's
socket in the account's runtime directory, which is owner-only, so only the account itself can put a socket there. A
process of the same account could still bind one in the place of Porelo's and collect what a task sends. A second
lock against that holds on SELinux machines only:

### SELinux socket labels

**SELinux machines:** the policy module lets a task connect only to a socket labelled `porelo_socket_t`. The module
  still lets any process of the operator's set that label, so this lock does not restrict connections to Porelo's binaries.
### AppArmor socket rules

**AppArmor machines:** the lock requires a machine-wide install whose binaries wear plain `porelo` by path
attachment, loaded profiles and a kernel that mediates unix sockets. For abstract sockets in the task's network
namespace, `porelo-task` permits a connect only to a peer in `porelo` or `porelo-task`; a task cannot leave its
profile. A path socket is judged by file rules instead, so the peer rule gives it no second lock.

The vault
socket is a path socket because its shipped client does not accept an abstract address. The task's own
mount namespace protects the socket file. On AppArmor, the peer rule protects no shipped agent's vault socket.
`porelo doctor`'s `apparmor profile` line starts its detail with `installed` where this process wears plain
`porelo` and the lock holds. An account install or a developer's build has the `0700` directory, not this lock:
where unprivileged self-entry stacks profiles, it would produce `porelo//&unconfined`, which a task refuses as a
peer.

Porelo skips self-entry there and leaves tasks outside `porelo-task`; doctor says the lock is not held and
names the stack or the absence of a profile. Where stacking is disabled, self-entry remains for the label it gives.
The machine-wide lock stops a process outside Porelo's binary. Since `porelo` is flagged `unconfined`, an account
process can still run `/usr/bin/porelod` with `LD_PRELOAD`, or trace one it started, and bind in its name.

A
host-side client outside Porelo's code is not held by the task's profile.
### Other machines

No second lock holds.

**The bound:** where no second lock holds, the `0700` directory is the only one, and any process of the account can
stand in for Porelo's sockets
([decision](decisions.md#under-apparmor-a-task-is-held-to-porelos-sockets-on-the-connecting-side)).

## A credential carried to a host

A vault entry copied from a person's machine to their vault on a host, as [Hosts](hosts.md#a-credential-carried-to-a-host)
says, crosses the window that talks to both daemons as ciphertext only. The host's daemon makes an X25519 key pair
for one copy and hands out the public half. The person's daemon makes a key pair of its own for that seal, agrees a
secret with the host's half, derives an AES-256-GCM key from it with HKDF-SHA256, and encrypts the entry's value and
settings, its name and kind bound as associated data, each length-prefixed.

Only the host's daemon holds the private
half, in memory, until one entry opens with it or five minutes have passed; an ended key opens nothing and is dropped
at the daemon's next carrying call. Neither daemon logs the value or the sealed form. That the window keeps nothing is
the window's promise, not something the daemons can check.

### What the window sees

So the window, its memory and anything that reads the calls between it and the daemons see an entry's name, kind
and ciphertext, never its value. What is trusted is that the key comes from the person's own host: the window
reaches it over the pinned connection it trusts for everything else on that host.

## What is accepted rather than solved

### Socket replacement race

**A unix socket can be taken from a live process, in a window.** Before binding, Porelo connects to
the path and refuses to continue if something answers, so a socket another process is already
serving is not removed. The check and the unlink are still two steps, and another process of the
same user can bind in between. The sequence is not race-free. Closing it needs a per-run directory
and an atomic rename, which is deliberately not built. The risk is availability, a process left
unreachable; no credential travels this path.

### A page opened from a task

**A page opened from a task's forwarded port runs the agent's code in the person's browser, with the
person's network and past the task's egress policy.** `porelo task port` makes a server in a task
answer on this machine's `127.0.0.1` and `::1`, and on no other address, so nothing of the task is
reachable from another machine. The forward goes one way: its half in the task listens on no port,
on a socket file in an owner-only directory the task cannot see, so nothing in the task opens a
connection through it. Only the person's command opens it, the command says what a page can do
before it prints the address, and each forward opened and closed is journaled in `ports.log`.

What the forward cannot bound is the page. Once a browser loads it, its scripts run as any page does:
they can fetch from every host the browser reaches, including the machine's other loopback services
and the person's network, and they can send what they read to wherever the agent chose. The task's
firewall and resolver govern the container, not the browser. Open a forwarded port only to look at
unreviewed work you chose to look at, preferably in a browser profile without your sessions.

**Only the account that opened the forward reaches the port.** A listener on loopback is reached by
every account of the machine, so the forward looks up who opened each connection in the kernel's
socket tables (`/proc/net/tcp` and `/proc/net/tcp6`) and carries it only when that is its own
account. A connection of another account, of a container on the host's network that runs as one, or
of anything whose owner cannot be told is closed before a byte reaches the task, and journaled in
`ports.log` as `refused` with the peer's uid, or `unknown`, and nothing it sent. A client that has
already closed its end, whose socket the tables keep without an owner, counts as `unknown`, so a
client that sends and closes at once may be refused. When the tables cannot be read, or too many
connections wait to be looked up at once, the connection is refused. A forward does not open as
root or as the overflow uid, the two uids the tables also write for sockets that are not that
account's.

`ports.log` is not rotated. A forward writes at most 16 `refused` lines a minute, one per peer, and
counts the refusals it leaves out in its next line or in its `closed` line.

Every program the person runs as that account still reaches the port, as the browser does. The check
cannot tell those programs from what acts for them under their uid: pasta carries a task's traffic to
the host's loopback as the person's account. What keeps a task's agent off the forward is still the
task's egress firewall, which lets it reach the host only on the gate's port and on TCP 443, while a
forward takes no port below 1024.

A page served there also shares the browser's cookies of every other site on `127.0.0.1` and
`localhost`, because a browser does not scope cookies by port: its scripts can read and set the
cookies of another local service the person uses. And since the relay carries bytes without reading
a `Host` header, a page on another site can reach the forwarded server through DNS rebinding, a name
of its own that resolves to `127.0.0.1`, and read what it answers.

### Image build trust

**What an image is built from is the person's own risk.** The lines of `image.run`, and of the file `image.run_file`
names, run while the image is built, with the account's network, outside the project's `egress`. A change to that file
needs no admin's signature. Podman runs rootless, so a `RUN` is root only in the build's user namespace, and it is given
none of the account's files or environment.

Whatever it fetched stays in the image, which the task then holds behind its
firewall. Porelo does not limit the build: a person may bring their own base image at any time, which Porelo does not
see anyway ([decision](decisions.md#a-projects-own-file-is-judged-by-its-newest-change-alone)).

### Mailbox ownership

**A message counts only when the account delivered it, and root in the container is the account.** A task's inbox is
writable from inside, since the agent moves what it read from `new` to `cur`; so a file counts as Porelo's only when it
is a regular file, not followed, whose owner is the mailbox root's: the account running Porelo, root seen from inside.
The host reads such a file through a link it makes where the agent cannot write, names any other file in the task's
status, and the agent's guide says the same ([Messages](messages.md#receiving)). Accepted:

- A process that is root in the container is the account under rootless podman, so it could plant a file that counts.
  The agent cannot become root (no new privileges, every capability dropped); only Porelo enters as root, and an
  image's own root daemon is the person's choice of image.

- The agent can rename a delivered message to another arrived name, or back into `new`: that marks another read or
  wakes it once more, and reaches no one beyond the task's own conversation.

- The message record names at most 100 planted files for good; `task status` still shows each one that is there now.

- An account whose podman maps it to the agent's user (`userns=keep-id` in its own `containers.conf`) makes every file
  the account's, and the check passes everything. Porelo sets no user namespace; that mapping is the person's choice.

The DNS gap above is the other open item on this page. What the credential proxy accepts is on
[Credentials](credentials.md#what-the-proxy-withholds).

## Scanner report imports

Raw scanner SARIF is parsed only by the Porelo binary's hidden `_sarif-import-worker` process. The parent streams
stdin and accepts bounded profile 3 documents on stdout. The importer runs on a caller-owned background thread,
serializes its work with a lock, and cancels its child when closed. No daemon request path invokes it.

The worker is started without a shell, from the chosen helper environment alone, in a required
`/usr/bin/systemd-run --user --scope` (never one found through `PATH`) with a 256 MiB `MemoryMax` and
zero `MemorySwapMax`, through `prlimit --cpu=5:5 --core=0:0`, so a worker the CPU limit ends writes no core
file of the report it held. It verifies effective cgroup memory/swap limits and the kernel
CPU limit before parsing. Missing enforcement fails closed; existing optional-scope callers retain their behavior.
A separate parent deadline of 15 seconds covers sleeping processes and stalled pipes. The CPU budget covers the
worker's threads; the worker starts no child commands. Cancellation and failure terminate and reap the process.

During reading, the parser limits the entire input to 16 MiB, 16 runs, and 10,000 results across all runs. Ignored,
suppressed, and pass results count too. The parent counts the same 16 MiB while it streams, and a refused or
failed read of the report kills the worker before its input closes, so a cut report never reaches it as a whole
one. It projects an allowlist without constructing a raw JSON tree. Strict
UTF-8/JSON, duplicate-key detection, and scalar/nesting bounds apply even around ignored structures. Report
commands and environments never run; contents, snippets, attachments, graphs, flows, fixes, and arbitrary
properties are stripped. External references are never fetched; needed external evidence leaves the import partial.

Only a root associated with the host's recorded pin may map absolute paths. The parent verifies its canonical
working-tree root and head before launch and publication. Relative paths and local absolute/file URIs are mapped
by path components, with strict decoding and no traversal, authority, or alternate scheme. The worker does not
open report-selected paths or follow their links. An unmappable location retains an unanchored diagnostic and
partial status; later content access still requires the existing pinned-tree checks.

Each owner-only import directory stages pages and publishes them only through an atomic terminal manifest.
Each page crosses the existing reader/checker/translator boundary; missing, duplicate, inconsistent, truncated,
or excessive output fails the whole import. Output is bounded to 116 pages (the result-page bound plus one tail per run), each at most 1 MiB,
plus one NDJSON separator per page. A failed or interrupted import cannot publish a valid prefix, remove earlier evidence, apply an
imported suppression, resolve a thread, or approve work.

The parent validates each page and drops its translated result. Publication rereads and validates staged bytes
before hashing the same bytes and publishing the terminal manifest; a close before the manifest moves withholds
it. When a storage step fails after the move, the import is recorded as failed. Finished import directories are
limited to the newest three per scanner/repository pair and 16 globally, plus one active import. The newest
complete or partial import of each pair is kept beyond both limits, so failed imports never remove it. Archived
file retention is separate from authoritative findings and never applies a resolution or suppression. One
journal owns the state root at a time, through a lock on a file there, and a second one fails to open it.

The hidden dispatch follows `AppArmorEntry.enter`. The packaged binary attaches to `porelo`, whose repository
policy in `apparmor/porelo` uses `flags=(unconfined)` and permits the procfs and cgroup reads used for limit
verification. A local binary may enter that profile when self-entry is available; if entry is skipped or refused,
it retains its inherited label. The actual loaded profile, local administrator additions (`local/porelo`), and
runtime access cannot be determined from the repository alone. Limit verification fails closed if access is denied.
The worker requires a resolved local executable path; a bare `porelo` from PATH is refused. Error-level tool
notifications leave evidence partial; explicit `executionSuccessful: false` fails the import.
