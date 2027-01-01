# The project file in detail

This page describes project settings, how layers combine, and how Porelo checks them.
The [user page](project-file.md) holds the complete project, repository image and repository settings examples.

## Project scope and required fields

| Subject | Contract |
|---|---|
| Required fields | `project.name`, `project.security_class` and `image.from`; all other settings have defaults. |
| Local file | `$XDG_CONFIG_HOME/porelo/projects/NAME/project.yml`; `project.name` must equal `NAME`. A handwritten file needs no repository or organization, is not checked for authorship, and supports offline projects on a person's machine or an account on a host. |
| Repository file | A committed `project.yml` in the code repository or in a separate project repository that lists code under `repositories`. Porelo never writes this file. |
| Project with listed repositories | Tasks work only in those repositories. The project's own repository holds the file and the planning; no task starts there. There is no default repository. |
| Project without listed repositories | Tasks work in the project's own repository. |
| Listing | `porelo project list` shows projects and their repositories. |

A start without a project in a checkout uses `default`. A first start with an ecosystem adapter writes
`porelo.yml` after the person's yes; that yes allows its settings locally and keeps it in `default`.
A named project needs a project file. Every key must be known and in the right place; [an unknown key](#a-key-porelo-does-not-know) refuses
the whole file, with every fault and its line reported.

An organization's project is read at each `task start`, at the commit judged by that start, never from the
working tree. See [how it reaches a machine](#how-the-file-reaches-a-machine).

## A build tool's repositories

### Adapter settings

- `tool_repositories` selects build-tool repositories. Without it, the tool uses its defaults,
  which need their hosts allowed by egress.
- At a new task's start, each installed adapter receives its entries and its `extensions` block.
  For a repository a credential reads, the adapter is first asked with a stand-in address of the broker's form so an
  absent, refusing, failed or timed-out adapter still stops the start before anything is created; once the repository
  broker runs, the adapter is asked again with the final address for each served repository and with the repository's
  own URL for one the broker does not serve, and a refusal there stops the start and removes what it made. Porelo
  places the returned settings in the task user's home before the agent's files, preserving owner-only read
  permissions where required. A resumed task keeps its files.
- Two adapters writing one file also stop the start. The refusal names the adapter and the action needed,
  without repeating the adapter's own words.
- `name` and `url` determine access. A directly reached URL needs its host in egress; otherwise
  file validation names the line to add. `extensions` grants no access and is limited to
  16384 JSON bytes and 8 levels.

### Repository broker and credentials

A repository that wants a login is read with a credential recorded for it: a record at the address of the
repository's manager and the path below it, for the built-in adapter `packages` and its service `packages` with
the function `read` (GET and HEAD), held by the person. `porelo forge list` lists the adapter beside `git`.

| Credential kind | Declared with | Secret |
|---|---|---|
| `basic` | `porelo credentials declare --kind basic --account <login>` | The password alone, at least 12 characters because responses are scanned for it; the login belongs in the record's account, and a secret holding `login:password` is refused. |
| `bearer` | `--kind bearer` | The repository's bearer token. |
| `header` | `--kind header --parameter header=<name>` | The value of a header such as `X-JFrog-Art-Api`; a record naming no header is refused. |

Declare it with `--instance packages@<address and path>`, for example `packages@https://nexus.corp.example/`
for every repository under that manager or `packages@https://nexus.corp.example/repository/maven-releases`
for one. The need is answered by the order of the credentials guide: a credential without a path answers
every repository below its address, a longer path wins, and a second credential for the same address and path
is refused when it is stored, whatever its login or kind.

An entry's `credential` is optional: the id of a credential, `[a-z][a-z0-9-]{0,62}`, set only where a person
settled which credential reads the repository when more than one could. It must fit the need and is refused
when it does not. Without it, the credential that answers the need is found when the task starts; a
repository none answers is reached through the egress, as one with no credential always was.

An entry's `url` is an HTTPS prefix without a query, fragment, `.` or `..` path component. A repository a
credential reads is reached through the task's repository broker. An entry that names its `credential` needs
no egress line for its host; one that does not still needs it, since the machine, not the file, decides
whether a credential reads it.

- A task reaches each served repository at `http://host.containers.internal:<port>/<token>/<name>/`: one loopback port
  on this host held per task with its other ports, and one task-scoped token kept in an owner-only file and in the
  vault for a resume so a resumed task has the same address. Once the broker runs, the adapter receives that final
  address (and a repository the broker does not serve gets its own URL); the task environment exposes each served
  address as `PORELO_REPOSITORY_<NAME>_URL`. The start prints the repository's name and variable, never the address.
- The broker listens on `127.0.0.1` of this host, looks up each connection's account and closes one of another account
  unread. The token keeps the person's other tasks out. A request without the right token is answered `403` and never
  sent on, and its path is not logged; one that carries the token a second time in its path or query is answered
  `400`. Nothing sent to the repository's server carries the token: the leading token segment is removed and any
  header carrying it is dropped.
- The broker is started with each repository's credential id and prefix, never an entry name or a secret. It
  reads the record, refuses one that does not answer the repository's address and path, so a credential is
  never sent beyond the address and path it was recorded for, and reads the secret by that id. A credential
  answers a repository only at the same origin, port included (a default port is as good as none), so one
  recorded for a host never reads it on another port.
- A credential that cannot read a repository (a basic login with a `:`, a password under 12 characters, a header
  that is none a request can carry or one its framing uses) is said when it is stored and, should one be there
  anyway, at the start: that repository alone is left out, receives its own URL and its builds meet the repository's
  own refusal.
- A start that cannot read this machine's credential records stops with exit 69 and "nothing was created": for a
  project that declares tool repositories since which repositories a credential reads cannot be settled, and for
  any project since the model's credential is found among them.
- The broker permits only GET and HEAD under that prefix. It drops credential headers from the task,
  adds the credential, and logs each request without the token or headers. See [reach](reach.md).
- The task holds no repository credential and never reaches a served repository directly; it holds only the task's
  token in the broker address. The token stands in no line Porelo writes (the start, all helpers' logs, the event
  log, error texts, recorded command lines). What a program in the task prints stays as it prints it, in the run's
  log and in `porelo task logs` (for example, Maven prints the address of each download): such a line can hold the
  address with its token, which is worth nothing outside this account and nothing after the task ends.
- A build tool that writes the address it downloaded from into a lock file (such as npm's `resolved`) writes this
  address. Committed, it goes to the real remote with the push, and the next task has another port and token, so an
  install from that lock file fails there.

### First-start discovery

An adapter's `repository.<name>` becomes a repository entry with its host in `egress`.
An `extension.<key>` setting goes under `extensions.<adapter>`. A first start writes both sections.
A container image a build starts goes under `containers.images`
([what a first start shows](running-details.md#what-a-first-start-proposes)).

## Starting branch

| Start context | Starting branch |
|---|---|
| `porelo task start --from develop` | The named branch. |
| `fromLanded` of the daemon's `Start` | [What another task landed](how-it-works-details.md#starting-on-landed-work). |
| `goesOnIn` of the daemon's `Start` | [The pull request's head](how-it-works-details.md#going-on-in-a-pull-request). |
| Matching checkout | The checkout's branch. |
| No matching checkout, root-level `base_branch: develop` | That configured branch. |
| Otherwise | The repository's default branch. |

- A detached checkout requires `--from`.
- A branch absent from the mirror refuses the start before container creation. Publish it to the
  repository's source and fetch, or choose an available branch.
- The start prints the branch and its source. Review compares against the recorded branch after restarts too.
- Approval targets the task's forge branch unless a branch is named, with or without a `branch` scheme.
  An `online` task also forwards to its own forge branch.
- Trusted image settings still come from `porelo.yml` on the mirror's default branch.

## branch

A forge commonly allows branches only under its own paths, one per kind of work, with rules attached to each. The
`branch` block makes a task's work arrive there, as `bugfix/porelo/login-fix` instead of `porelo/login-fix`:

### Branch naming at creation

The name is settled at the start from `template` - or from `--branch NAME`, for a name no template makes - and
must match `pattern` and be a name git takes. A name the pattern refuses, or a placeholder no value fills, is
refused before anything is made; the start shows the branch, and `porelo task status` keeps showing it as `forge`.
A resumed task, and a task after the file changed, keeps its branch.

### Online branches

An `online` task's push arrives under it at the upstream. A start whose branch the upstream holds already, or
whose pattern matches the upstream's default branch, is refused, since that branch is not the task's own. Two
tasks of one repository never share a branch.

A task of `default` started with `--online` has no project file, and goes on on a branch that is there: the one named
with `--branch`, else the feature branch its checkout stands on. Started with `--from` from any other branch, its
work goes to `porelo/<task>`.

### Approval destination

A `guarded` task's approval goes to it: `porelo gate approve --commit FULL_ID` with no branch approves onto the task's own branch,
and a branch a person names must match `pattern`, so work reaches only branches the forge's rules cover. A project
without the block approves onto the task's branch too, `porelo/<task>` unless its start named another, on the
host's own forge and on any other upstream; an explicit branch still wins, and `--branch main` reaches the
starting branch.

Host approval opens or reuses a pull request to the default branch. The full commit ID comes from the review;
a later push needs a new review and approval, including when approval is signed.

### Hidden branches

The pattern also keeps those branches from every task: the gate drops every branch it matches from the mirror
an agent fetches from, as it drops `porelo/*` without one, so no task sees another task's work at the forge. A
template without a pattern is refused for that reason.

## builds

An `online` project's `builds` section names where the forge builds what a task pushes:

| Key | Meaning |
|---|---|
| `adapter` | The build reader, by the name `porelo forge list` shows; required. |
| `address` | The forge instance's `https://host[:port]/` address, ending in `/`; `http://` only on this machine's loopback, with no user information, path, query or fragment; required. A token goes over plain http only to the host's own forge, so name it as `http://127.0.0.1:<port>/`. |
| `api` | The forge API's address, over `https://`, or `http://127.0.0.1:<port>/` for the host's own forge; another plain http address is refused when a build is asked. Unset is the forge's own public one. An `api` at another host than the `address` is refused, whatever the `credential`, when a build is asked (the token that reads the builds is the instance's own and is sent to no other host), except for an API host that an installed adapter declares for exactly that address's host (its `apiAliases`); name the API at the address's host. |
| `logs` | `failure` (default), each failed job's log, or `all`. |
| `credential` | The id of a credential, `[a-z][a-z0-9-]{0,62}`, as `porelo credentials list` shows it, set only where a person settled which token reads the builds. Unset, the person's credential at the `address`'s instance that answers the need `build: read-status` and `build: read-log` reads them, a credential for a part of the instance, such as one organization's, only for a repository in that part; an organization that reads builds with a token of its own stores it as a person-held exception for the service `build`, which is chosen over the person's other credentials. A named credential must fit that need and is refused when it does not. |

A file that still names `builds.forge` is refused by name: "'builds.forge' is now 'builds.adapter' and
'builds.address'". A host that follows a project writes `adapter` and `address` into the copy it keeps and no
credential: on a host the person's token at the host's own forge is a credential held by the person at that instance.

## Git and review instances

`git` and `reviews` each name the adapter and exact instance address for that service.

| Key | Meaning |
|---|---|
| `adapter` | An installed adapter, as `porelo forge list` describes it; required. |
| `address` | `https://host[:port]/`, or `http://` on loopback; no user, repository path, query or fragment; required. |
| `reviews.credential` | A credential id chosen ahead by the person. The credential must fit the service, operation, holder, account and path of the need. |
| `reviews.comments` | `extended` (default), screening inbound comments, or `trusted`, checking their format and size. |
| `reviews.ci_paths` | A list of repository paths of CI definitions that the review ranks as dangerous, beyond those the forge's adapter declares: a directory ends in `/` and is read from the repository's root, any other entry is a file name matched in every directory; relative, no `.` or `..` segment, at most 64. Porelo holds no CI name of its own, so a project whose CI the adapter does not declare lists it here. |

A pull request uses the matching project's `reviews` instance first, then an instance named by credential
metadata at its exact origin, then an installed adapter whose git addresses cover it and which serves review.
Equally applicable instances are refused by name. An inferred instance reads comments as `extended`.
Project settings are read again for each operation, including sending an item released after a restart.

A project with no explicit instance uses the installed adapter whose git addresses cover its upstream; two
adapters covering it equally are refused. Each credential use keeps the instance's scheme, host, port and path,
its service and function, the holder, and any required account. No separate forge registry is read.

An adapter named under `reviews` that does not serve that service is refused by name when the service is used,
not when the file is read or listed: its describe is read when Porelo starts it for that service.

## Limits

### Task and build resources

| Resource | Default or behavior |
|---|---|
| Memory | 8 GB; `limits.memory: none` removes the image build's memory flag. |
| Processes | 2048 processes. |
| CPUs | 4; `limits.cpus: none` removes the CPU quota and default thread hint. |
| `OMP_NUM_THREADS` | CPU limit rounded down, at least 1. A nonempty image value or explicit project value wins. |
| `nproc` | Uses the thread hint, as do tools relying on it. |
| `getconf` and `sysconf` | Still report the host's cores; CPU quota throttles actual work. |

When a task reaches `limits.memory`, the kernel ends one of its processes, mostly the agent, and `porelo task status`
says so: [A task ended for memory](running-details.md#a-task-ended-for-memory).

The [containers a build starts](security.md#the-containers-a-build-starts) take from the same limits.

Image builds use the project's memory limit and CPU quota. They pass `OMP_NUM_THREADS` to `RUN` steps
as a build argument, rounded down to at least 1, so `RUN nproc` sees the bound. It is declared after the
packages layer and before `run` lines and agent layers, and never becomes an image environment variable.
`limits.cpus: none` omits these resource flags and this argument. Open-file limits remain the runtime's.

### Subagent count and enforcement

- `limits.subagents` bounds simultaneous subagents, not a task's total: 0 means none; 1 or more allows that
  many at once. `porelo task start --subagents N` takes priority.
- The count stays with the task, including across stops and reboots. A resumed start accepts `--subagents`
  with that count; another count returns exit code 64.
- Negative or nonwhole counts are refused. The adapter maps the count to the agent's own switch.
- A request exceeding the definition's enforcement ability is refused before creation with exit code 64,
  naming the agent and what it can enforce. An agent that can only disable subagents cannot accept a positive
  count. `CanStart` returns `SUBAGENTS_REFUSED` with the same wording.

### Startup files and forge token

| Mode or step | Behavior |
|---|---|
| Attended agent | Learns the count only from adapter files. If those cannot be written, the task does not start. |
| Shell or unattended run | Starts with a diagnostic if files cannot be written; a shell starts no agent, and an unattended request carries the count itself. |
| Container startup | Writes files before the gate and workspace. A task that cannot start is stopped, whether kept or not. |
| Workspace file | Writes after checkout and refuses to overwrite a repository-tracked file. |
| Host forge token | Takes it last, after keeping the task key, so `porelo task remove` can end it. A key that cannot be kept refuses the start with exit code 65 and takes no token. |

### Reports

- `limits.reports` permits 0 reports by default, at most 100 per task. The [MCP endpoint](#a-tasks-mcp-endpoint)
  must also list `Report` in `mcp.methods`.
- Each report has a one-line kind requested by the caller's brief and plain text. Porelo numbers reports in
  the task name's sequence and keeps them with its work records after removal.
- `Reports` and `porelo task reports` return them; see [running tasks](running.md).
- The bound counts this task's reports, excluding an earlier task with the same name. It is read for every
  report, so lowering it affects the next report.
- A zero or exhausted bound returns `NotAllowed`, naming the bound. A negative, nonwhole or greater-than-100
  value refuses the file.

### Shown pictures

- `limits.shown` permits 0 pictures by default, at most 100 kept per task name; past it the oldest is pushed
  out. The [MCP endpoint](#a-tasks-mcp-endpoint) must also list `Show` in `mcp.methods`.
- `limits.shown_bytes` is the largest picture a task may show, 8m by default, at most 32m.
- Both are read at each `Show`, so lowering one holds for the next. A value out of range refuses the file.
- `Shown`, `ShownContent` and `porelo task shown` return them; see [running tasks](running.md).

## The default model

A task runs on the model its start names (`--model`, or `model` over the daemon), else on the one the repository's own
`porelo.yml` names under `providers.<provider>.model` for the provider the start settled, else on the project file's,
else on its agent's own default. The row of every task says which model it runs on, its label and where it came from
(`start`, `repository`, `project` or `agent`); `ProviderModels` answers the same before a start, one entry per
provider this machine knows.

### Model syntax

A model is one word. One with a space, a line break or another control character, or one starting with `-`, is
refused when the file is read, and so is such a `--model`: the model goes on the agent's command line, where it
would be read as more than a model. A label is one line.

### Provider validation

A provider this machine does not know is refused at the start, by `CanStart` (`UNKNOWN_PROVIDER`) and by
`CheckProjectFile`, rather than leaving every task on the agent's own default without a word. `porelo providers`
lists those it knows.

### Agent model support

An agent that takes no model is refused before anything is made when a model is settled for it, by the start
and by `CanStart` (`MODEL_REFUSED`), whichever file named the model.

### Repository model trust

A repository's model is a setting like its others: in `default` it is allowed once per machine, in an
organization's project it counts only signed. Until it is allowed, `ProviderModels` and `CanStart` go by the
project's file alone, and a start is refused as for any setting not allowed. It takes no label from the project's
file, a label it sets without its model is refused, and `~` for the provider takes the project's entry away whole.

### Recorded models and MCP starts

A task keeps the model it was made with. A stopped task started again runs on its recorded model, not on what
the files say now. A start through a task's [MCP endpoint](#a-tasks-mcp-endpoint) is judged against `mcp.agents`
on the model it settles, whichever file named it; one naming no model for an agent with a list is still refused
with `AgentNotAllowed`, since the endpoint judges it before any file is read.

## Signed services

`signed`, a top-level list of service names and empty unless the file says otherwise, names each service a task's
porelo-mcp may have its requests signed for. It stands on its own: a file with `signed` and no `mcp` section is valid,
and its task's socket carries `SignFor`, `ToolsGranted` and `HandInFetched` alone, with no `List`, `Start` or other method; `mcp` is not needed for signing.
A service not listed gets no signature. A name is `[a-z][a-z0-9-]*`, at most 32 characters, and appears once; another
shape or a repeat is refused when the file is read, naming the entry. With a service listed, the task's own socket
carries `SignFor(service, bytes)`, which `porelod` answers with an SSH signature over the request porelo-mcp builds,
made with the task's key in the namespace `porelo-service-<service>` and naming the task's certificate. The request
must begin with the label `porelo-service-<service>-task-request-1` and a zero byte. Porelo checks only that the
service is in the list: `ServiceNotSigned` answers one that is not, `InvalidParameter` names a service of another
shape, and the service itself decides what it does with the signature. The service checks it with `porelod`'s
`VerifySignature`, on the person's own socket alone, which also answers whether the task may make that call
([What a task may call of a service](#what-a-task-may-call-of-a-service)). Where the project's file is on that machine it judges a service
only when the project lists it (`ServiceNotSigned` otherwise), and a file that is found but cannot be read answers
`CheckImpossible`. Where there is no file the list is not consulted, since the namespace already binds the service and
`SignFor` signs only for a listed one, and the signature is judged as always: by the project's keys in the
organization, or, for a project of no organization whose file is on that machine, by the key of the person's own
[identity card](commands-details.md#task-signing-keys-and-certificates). Any other name, and such a project without a
card that holds, is refused as `SignatureRefused` with `projectNotListed`, and `InvalidParameter` is for a malformed name
alone. It so knows which task of which project wrote; where the check cannot run it answers `CheckImpossible`, never a
task.
`SignFor` and `ToolsGranted` are marked `x-mcp: false`: they are porelo-mcp's own calls, never tools the agent sees, and
`methods` cannot name them. So is `HandInFetched`, which every task's socket has without a key of the file: it only
[brings a fetched file into the task](running-details.md#handing-a-file-to-a-running-task). Without a listed service the
socket has neither `SignFor` nor `ToolsGranted` and answers `MethodNotFound`, and a task without a
certificate is refused with `TaskUncertified`. A `signed` key inside the `mcp` section, or any former key of it that signed, is refused as an unknown
key, naming it; `mcp.methods` and `mcp.agents` stay required, but only inside an `mcp` section.

## What a task may call of a service

`tools`, a top-level map, says for each service under `signed`, and for each MCP server outside of Porelo under
`mcp_servers`, what a task may be granted of it. One without an entry grants nothing, and an entry for a name neither
lists is refused when the file is read, naming it.

| Key | What it releases |
|---|---|
| `tools` | Tools by their exact names. |
| `patterns` | Tools whose whole name matches a regular expression: `set.*` releases `setTitle`, never `resetTitle`. |
| `access` | `read`: every tool the service itself says only reads. `write`: every tool it gives a class. Refused under a name of `mcp_servers`: such a server's own word on what only reads is no ground for a grant. |
| `resources` | Resources, by `names` and `patterns`. |
| `prompts` | Prompts, by `names` and `patterns`. |
| `sampling` | `true` lets the service ask the task's agent for text; `false` when it is left out. |

- **A start takes all of it or names less.** `porelo task start` narrows it with `--grant-tool`, `--grant-pattern` and
  `--grant-access`, the daemon's `Start` with `toolGrants`
  ([Commands](commands-details.md#what-a-task-may-call-of-a-service)). What a start took is recorded, and a file that
  releases more later never widens a task.
- **Porelo does not know a service's tools.** Nothing here is compared with a list of them, so a pattern also covers a
  tool the service adds later, and a misspelled name is found only when a call is refused.
- **A grant by name needs that name in the file**, listed or matched by a pattern: under `access: read` alone, a start
  can ask for `--grant-access ledger=read` and not for a single tool, since Porelo cannot tell which class it has. To
  release single writing tools, list them by name beside `access: read`.
- **A pattern in a start must be one of the file's own**, letter for letter; whether one expression lies within another
  is not decided.
- A name longer than 2,048 characters is granted by nothing, and a pattern that takes too many steps on a name does not
  match it.
- The service still decides which of its tools a task may reach at all; the file can only take from that.

**A grant of an outside MCP server is judged by the gateway**, at every message, by the rule of a service: the task's start was
granted it, and the file releases it as it reads now. A file that releases less takes effect at the next call, one that
releases more gives a running task nothing, and one that cannot be read refuses every call. The server hears of nothing
that was refused. A pattern never covers a name with a segment `.` or `..`, plain or percent-encoded; only the exact
name does. See [An MCP server outside of Porelo](credentials-details.md#an-mcp-server-outside-of-porelo).

**A grant of a service is judged at every call, by the service.** The service sends `porelod` the signed request with the `kind` it
is (`tool` when it says none, `resource`, `prompt`, `sampling`) and the `operation` it names, and for a tool the class
it gives it itself (`access`). `VerifySignature` judges the signature first, then answers `ToolNotGranted` unless what
the task's start recorded and what the file releases now both allow the call: a file that releases less takes effect at
the next call of a running task. A request that is no operation, such as asking for the list of tools, goes with `kind`
`none` and proves only who signed.

- **An unknown grant is neither yes nor no.** Where the project's file or the task's record is not on the machine,
  cannot be read, or the vault that holds the task's key is shut, the answer is `CheckImpossible` with
  `listingUnreadable`, its `detail` saying which, and the service refuses the call. A service asks the `porelod` of the
  machine the task runs on.
- **The key decides, not the name.** The request must be signed with the key this machine holds for the task, so an
  earlier task of the same name, or one on another machine, uses nobody's grant.
- **A task's porelo-mcp shows the agent only what it may call.** `ToolsGranted(service, operations)` on the task's own
  socket answers which of the operations it names are granted now, or `CheckImpossible` where the file or the task's
  record cannot be read. It decides nothing: the service's check does.

An empty entry, an empty list, a name given twice, an unknown key and a pattern that is no regular expression are
refused when the file is read, naming the key.

## A task's MCP endpoint

The `mcp` section lets a task of the project reach Porelo itself, through an MCP endpoint `porelod` serves it: the
task starts tasks, lists them, reads their state and stops the ones it started, without a person's word, within the
limits written here. A file without the section gives no task an endpoint.

It is signed with the file, so a change is
an administrator's commit like every other setting, and a repository's own `porelo.yml` cannot set it. A change takes
effect at the task's next start or resume: its endpoint then carries the methods and limits the file names, and goes
when the section is gone; a running task keeps what it was started with.

### Methods and task rights

- `methods` is required. Name daemon methods without the interface, such as `Start`.
  The endpoint and its interface description expose only those methods.
- Only methods marked `x-mcp: true` are allowed. `CheckProjectFile` and the daemon refuse unknown names,
  methods marked `x-mcp: false` (with the marker's reason), and those `McpMethods` lists under `never`.
  These include stopping every task, irreversible removal and handing out secrets.
- The list is an upper bound. `Start`, `Stop`, `Done` and `Report` also require the task's recorded
  `start`, `stop`, `done` and `report` rights. Without a right, the method is omitted from the description
  and returns `MethodNotFound`.
- An unreadable rights record grants none of these methods.

### Allowed agents and models

`agents` names the agents a started task may use, each to the models it may be asked for. An agent with
nothing under it takes any model; one with a list must be started naming one of them, since its own default is not
something the file can see. A start must name its agent. **Required**: Porelo names no agent itself, so no default
stands in. The [user page's example](project-file.md) allows `agent-a` with `model-a` or `model-b`, `agent-b` and
`agy`.

### Child task limit

`tasks`, 6 unless the file says otherwise, is the most tasks one task may have running through its endpoint
at once; a start past it is refused with `ChildLimitReached`.

### Run duration

`minutes`, 240 unless the file says otherwise, is the longest run a task's own start through the endpoint may give;
`minutes` above it, or a default of 30 above it, is refused with `RunTooLong`, below 1 with `RunTooShort`, and an
agent or model not allowed with `AgentNotAllowed`.

### What binds a person's start

The `mcp` values bind a task's own starts only, which guards the person from agents. A person's start, through
`porelo task start` or the person's own socket, is never refused by one of them, and its own value wins: it may give
any number of minutes above or below `mcp.minutes`, and name an agent `mcp.agents` does not list. Where a person's
start gives no minutes and the file names `mcp.minutes` itself, that is its run length; otherwise it is 30, as in the
default project and in a project without an `mcp` section. `mcp.agents` offers no default and `mcp.tasks` counts only
the starts running through one task, so neither is read for a person's start. A program that starts through the
person's socket is held by what the person certified for it, never by an `mcp` value.

### Start parameters

A start through the endpoint runs a prompt unattended, in the task's own project: one without a prompt is refused
with `PromptRequired`, another mode with `UnattendedOnly`, and another project with `ProjectNotItsOwn`.

It may set
the task's name, repository, branch, starting branch (`from`), prompt, agent, model, minutes, mode, turn limit
(`maxTurns`), the file's declared `parameters`, `dryRun`, `steps` and the task's parts (`rights`, `readLanded`,
`projectServices`); any other parameter, such as `place`, `fromLanded`, `goesOnIn`, `clearance`, `noGate`,
`credentials`, `upstream`, `tokenHours`, `subagents`, `provider` or `rm`, is refused with
`ParameterNotAllowed`. A start of a task another start is making now is refused with `AlreadyStarting`, and each
start counts toward `tasks` until it returns.

### Parent limits and recorded parts

A task started through the endpoint gets at most the workspace, equipment and rights of the task that starts it,
with every default resolved first: a workspace that shows no more than the parent's, the project's services only
where the parent has them, and rights, landed work read and what it may call of a service each a part of the
parent's. A start that names no `toolGrants` takes the parent's, not all the file releases, without what the file has
stopped releasing since.

A
start asking more is refused with `StartRuleBroken`, the rule `exceedsParent`, naming the part that exceeds, such as
`rights push`, `workspace own` or `toolGrants ledger tools setEntry`; a task that reads another task's work therefore
starts no task at its own work. A start bringing a task back is held to the parts that task recorded, which must still be within its parent's, and
one naming other parts is refused with `RightsChanged`.

Porelo's own start rules hold for the started task as for
any other. Such a start names no place, so its task works at its own gate push; a `writeAs`, which no start takes,
is refused as `ParameterNotAllowed`.

### Parent identity, stops and resumes

A task started through the endpoint records the task that started it as its parent, beside its branch and prompt, and
the event log records a `started` event naming the parent. A stop through the endpoint stops only the task's own:
one whose recorded parent is another task, or that records none, is refused with `NotItsOwn`.

A start bringing a task
back, even one whose runtime directory a reboot emptied, is held the same way, and takes only the agent and model the
task was made with (`MadeWithAnother` otherwise), which the file must still allow. Any other method naming a `task`
acts only on the caller itself or its own; naming none, or another, is refused with `NotItsOwn`.

Any method naming a
`project`, a read such as `Pending` or `Review` among them, answers only for the task's own
project; naming none, or another, is refused with `ProjectNotItsOwn`, and `List` and `Watch` show only its project's
tasks, and no start under way. Stopping every task stays a person's act.

### Read scope

A reading method answers the task for its own project alone. One naming a `project` is refused another with
`ProjectNotItsOwn`. `Pending`, `Review` and `ReviewPage` answer a task only for the gate push that is its place: the
pushing task's own, or the one a task that reads another's work reads, at the commit it is pinned to.

Every other
waiting push of the project is absent from `Pending` and refused by the other two as `NoSuchPush`, which names no
other push; a task at a pull request, or without a place, sees none. Their `against` names no ref under
`refs/porelo/` and only a commit in the history of the one read, else it is refused as `InvalidParameter`.

`List` and `Watch` show the project's tasks, `Projects` and `WatchProjects` its own row, and a
watch sends nothing when only another project changed. `Events` keeps the rows of the project. The rest answer
whole, being the account's or the machine's by nature: the machine's egress sets (`Sets`), the project file's schema,
the methods never offered (`McpMethods`), and the account's time factors and settings (`Limits`, `AccountSettings`).

A method that reads the person's vault, devices, keys, agents or sign-ins, the machine's paths and probes, or what
other projects keep or claim is not meant for agents, so no section names it.

## Services on this host

`egress.host_services` names services on the task's own host, such as its forge and registry. Each name uses the
same lower-case host-name syntax as `egress.domains`; a name in both keys is refused when the file is read. Like all
of `egress`, they are the project's, for a task on any of its repositories. `egress.refused` still wins for a
service's name or a parent of it.

The task's resolver answers each declared name with this host's address, `169.254.1.2`. A connection to it goes there
directly, not through the task's proxy. The firewall opens that address on **TCP 443 only**, beside the ports of the
task's gate, credential broker, package repository broker, resolver, proxy and container server, in every security class
**including offline**. No host-service declaration opens no additional host port.

This reaches the host's loopback. TLS still uses the declared name; trust in its certificate must already be present in the task. Whatever listens on the host's loopback 443 is reachable
by every task of a project that declares a host service: see [the accepted exposure](decisions.md#declaring-a-host-service-opens-the-hosts-loopback-443).

## A repository's own image

A repository's checked-in top-level `porelo.yml` declares its image under `image:`.
The image fields are `from`, `run` or `run_file`, and `env`, as in the project file's `image`.
It may inherit `from` from the project. The trust rules below determine whether settings beyond the image are allowed.

[Example on the user page](project-file.md#a-repositorys-own-image).

### Repository fields and image instructions

- An entry under `repositories` cannot set an image, egress, limits, `build.package_sources`, the class
  or other task rules. Those rules belong to the project; unsupported keys are refused before image building.
- A repository's own file can add settings when signed in an organization's project or allowed in `default`.
  See [its own settings](#a-repositorys-own-settings-in-default).

| Image instruction | Validation |
|---|---|
| `RUN`, `ARG`, `ENV` | Allowed in `run`, in both project and repository files. |
| `COPY --from=<image>@sha256:<digest>` | Allowed only with the required digest; copies from the pinned image, never from the repository. |
| Other `COPY`, including an image tag or stage | Refused at its line. |
| `FROM`, `ADD`, `USER`, `ENTRYPOINT` | Refused at its line. |

Porelo's task variables cannot be overridden: `PATH` (`/usr/local/bin:/usr/bin:/bin`, then the task account's
local `bin` folder last), `HOME` (`/home/agent`), `LANG` (`C.UTF-8`) and per-task `PORELO_*` variables.
The refusal names the value and asks for the line to be removed.

### Signatures and local allowance

| Project source | Repository-file trust |
|---|---|
| Organization | Every change to `porelo.yml` since the last accepted change must have a project admin or developer signature valid on that commit's day. On first use, judge the newest change. Accept image and settings without local questions. |
| Handwritten local project | Read only the image and `view`. Ask locally about the image's base, each line (including `run_file` text) and each variable, and about the view, through terminal `porelo task start` or daemon `CanStart` and `AllowSettings`, as for [its own settings in default](#a-repositorys-own-settings-in-default). |

An unsigned change or another signer's change refuses the start, naming file and commit.
So does a merge that puts back another file than the accepted one, unless one of them signed the merge.
Rewriting history beneath the accepted change also refuses it. Local allowance cannot override a signature refusal.

A project admin or developer can sign the current file:

1. Read [what changed since it was last signed](commands-details.md#what-is-shown-before-signing) with
   `porelo project sign-repository-file PROJECT REPOSITORY`, or the whole file with `--full`.
2. Sign that revision with `--yes --base REVISION`; `--id ID` makes retries safe.

This pushes an empty signed commit with `Porelo-Signs-Anew: porelo.yml` to `central` from the judged project file,
on the default branch. With organization, project and repository checkouts, use
`porelo project sign-repository-file -C PATH --yes --base REVISION` to sign the checkout's `main` instead, while it
stands at the revision read.
The signature accepts the current file, including preceding unsigned changes. Another signer has no effect,
and signing does not repair rewritten history.

- The signature is judged, and the file and its `run_file` are read, at one commit of the default branch: a push
  arriving in between waits for the next read.
- Settings are settled from the mirror before fetching. If fetching brings different settings, the start says
  so and the next start uses them.
- For local image allowance, changed upstream values ask again, including after fetching, before anything builds.
  First use after an upgrade asks once. `--no-input` or no terminal refuses until a person allows them.
- Allowance is stored in `$XDG_STATE_HOME/porelo/<project>/allowed/<repository>.json`.

### Build context

The image sees nothing of the repository: the `run` lines run in Porelo's own build directory. What a
repository ships for its tasks is installed at run time, or fetched by a `run` line against a hash written into it.

### Source branch and fetching

Read from reviewed work only: the repository's mirror at its default branch, never a branch a task pushed
(`porelo/*`), and a `run_file` only as a plain file of the repository, never a link or a path that leaves it.

On a
start that fetches, the mirror's file is read again after the gate's fetch, and a refusal from the mirror waits for
the fetched file to decide; a start that does not fetch (`--dry-run`, `--no-gate`) refuses on the mirror's file as of
its last fetch and says so.

When the mirror's `HEAD` names a default branch that does not exist, `task start` refuses
after the fetch, naming the branch, the mirror's branches and the fix, rather than starting with the project's image;
Each gate refresh updates the mirror's `HEAD` from the
upstream's symbolic `HEAD` once the mirror holds that branch.

### Image location

The project file names no image for a repository: an entry under `repositories` holding `image` is refused,
naming the repository's own `porelo.yml` as the place for it.

### Local overrides

A local override lies in `$XDG_CONFIG_HOME/porelo/projects/<project>/<repository>/.porelo.yml`, in the same format,
never checked in. In `default` it is where a repository added by its address, which has no checkout, keeps its tools
draft; its image reads that file first, before the `.porelo.yml` and `porelo.yml` of a checkout it was added from.

In every other project it may hold `image`, `view` or both, and nothing else; another key refuses the start by its name.
Its `view` is merged last, over the project's and the repository's, `view: null` takes one away, and nobody is asked for
it: it is the person's own file and reaches that person's tasks alone.

### Image layering

Each adds to the project's image: the project's `image` first, then the repository's `porelo.yml`, then the
local override. A value a later one sets, such as `from`, wins; its `run` lines come after the earlier ones; its
`env` variables join theirs, the later value winning for one name.

In the built-in project `default`, a task started
from a checkout reads `porelo.yml` there, then `.porelo.yml`, on the default image; approved work lands on
`porelo/<task>`, never on the checked-out branch, so a task cannot change either file under the person. Removing
project image entries with `null` or a quoted `"!entry"` is unsupported; the file is refused by its key.

### Source diagnostics and image names

The start and its dry run name each key's source (`base image ... (from ...)`, `image lines from ...`,
`image env NAME from ...`, and `snippet ... lines from ...`). A view that a repository's own file makes another than
the project's, or takes away, and one the local override sets or takes away, is named the same way at every start, as
`view browser: true (from ...)` or `view none (from ...)`. An image a repository's own sources shape is built as
`porelo/<project>_<repository>` in its own build directory, so two repositories' images never replace or block each
other; one shaped by the project's `image` alone keeps `porelo/<project>`.

### Project-wide resource and network rules

A repository's entry in the project file names no egress or limits either: what a task may reach or consume is
the project's alone, so a repository that needs other rules is another project.

### Review ranking

The review ranks a change to `porelo.yml` or `.porelo.yml` as dangerous: `porelo.yml` chooses the image a task is
built from, as root and outside the task's firewall (ranked wherever it lies, though only the top-level one is read),
and `.porelo.yml` is a local override, never to be checked in.

## A repository's own settings in default

In the built-in project `default`, a repository's `porelo.yml`, and the person's `.porelo.yml` beside it in the
checkout, may hold the project file's form, less `project.name` and `repositories`, which make a project the one it
is, `mcp`, which is signed with the project's file alone, and `project.security_class`, whatever it says: only a start
chooses the class, with `--online`, for its one task. `project.central` may stand there and is where an online task's
work goes. Each adds to the project's file, the checked-in file first, then the person's:

[Example on the user page](project-file.md#a-repositorys-own-settings-in-default).

Taking a proposal's tools (`TakeProposal` with `TOOLS` or `TOOLS_AND_DRAFT`) writes the image lines, variables,
container images and the `view` the ecosystem adapters found as the checkout's `.porelo.yml`, each with the file it was
read from as a comment, the base image left to the project. The draft is read back before it is written, and refused if
it would give other tools or another view.

`/.porelo.yml` is added once to the checkout's `.git/info/exclude` (the shared one, for a
worktree), so no tracked file changes and `git status` stays clean. A `.porelo.yml` that is there is never written
over, and a draft with no tools writes nothing. A start asks for each of its lines as for any other. `porelo task
start` at a terminal offers the same once for a repository of `default` nobody was asked about, and records the
answer either way.

A first start's draft holds the image lines and hosts the ecosystem adapters found. A yes writes `porelo.yml`,
adds this checkout to `default`, and allows what the file asks on this machine. A `.porelo.yml` already in the
checkout is allowed by the same yes, so the question shows each of its lines, and the hash a yes names covers it:
changed before the yes, it is refused as moved on. A checkout already holding `porelo.yml` needs no first-start
draft; its settings still need the allowance described below.

### Merge and removal rules

Mappings merge key by key; a list takes the project's entries, then the file's; a single value the file sets
wins. `null` removes a key, a quoted `"!entry"` removes that entry from a list, and `"!*"` every entry the
earlier files gave it. An unquoted `!` is refused at its line, naming the quotes, and so is a removal that matches
nothing, a key written twice, an alias, or `null` in a list. What the files make is judged as a project file is,
so a value refused there is refused here too.

### Machine allowance

What they ask is allowed once per machine. A setting that differs from the project's is shown, and a start
runs under it only once a person on this machine allowed it: `porelo task start` asks in a terminal (`[y/N]`,
never taken by `--yes`), refuses without one, naming each setting (`+` new, `~` changed, `-` removed), and the
daemon's `CanStart` answers `SETTINGS_NOT_ALLOWED` with the same list and a hash that `AllowSettings` takes.

### Image allowance

The image is asked like the rest. Its lines run as root while the image is built, with the host's network,
so the files' image is shown as it reaches the build: `image.from` when it is another base image than the
project's, each line they add as `image.run[1]`, `image.run[2]`, numbered among their lines, and each variable
they set or take out as `image.env.NAME`.

A No, `--no-input` or a start with nobody at a terminal builds
nothing from them: the start is refused, as for any other setting not allowed. `porelo task prepare` builds only
what was allowed too, and a line written after the question is refused, not built. A file that is a link is not read.

### Changed settings

A later change asks only for what is new, changed or removed since; a file that asks for less asks nothing.
What was allowed is kept in `$XDG_STATE_HOME/porelo/default/allowed/<repository>.json`.

### Setting source diagnostics

The start and its dry run name each setting's source (`setting  + egress.domains[build.example.org] = ...
(from porelo.yml of shop)`); a dry run shows what a start would ask and allows nothing.

## How the file reaches a machine

### Start-time verification

A project of an organization is read at each start, and between starts [as below](#between-starts). `porelo task start` asks the
organization for the project's repository and for the keys of the people in it, fetches that repository, and judges
the newest change to `project.yml`: its commit must be signed by the key of a person with the project's admin role,
valid at that commit's date. A file it names is not judged, as [the decision](decisions.md#a-projects-own-file-is-judged-by-its-newest-change-alone)
says.

A file naming another project than the one asked for is refused. What passes is placed on this machine, at the commit judged, never at the tip, and a
push between the judging and the fetch changes nothing. The settings of a task that runs stay what its start took; a
gate, a listing and every question about the project read the file placed last.

### Between starts

A file changed and signed is taken without a start, judged exactly as at one:

| When | What is taken |
|---|---|
| `porelo project sign PROJECT --yes` | the file just signed, at once, on the machine it was signed on |
| `porelo project show PROJECT` | a file it read that is newer than the one placed here |
| the daemon's `CanStart` | a project last taken more than 30 seconds ago, or 5 minutes on a host; within that time the last answer counts, since a dialog asks at every key typed |
| the daemon's pass every 15 minutes | every project placed here; `PORELO_UPSTREAM_MINUTES` sets the minutes, `0` turns the pass off |

On a host each reading takes the person's other forge tokens back, hence the longer time there. A project
never placed on this machine is taken by its first question or start.

A file that is not signed as it must be, or cannot be fetched, is not taken. `CanStart` then answers no, as a start would,
and its words, like those of the two commands, name the revision Porelo still judges by; the pass says it once in the daemon's log. The start has the last word.

### Daemon credentials

A start through the daemon reads with the daemon's environment, which holds no agent of the person's. A project in an
organization read by ssh with a key only in the person's own agent answers 69 `cannot-say` there, and goes from the command
line. A token, or a key in the vault or a file, works for both.

| A start | Exit | `reason` | Because |
|---|---|---|---|
| goes no further | 69 | `cannot-say` | the forge, the repository or a current reading of the organization is out of reach; a reading kept from before decides nothing, even with the project's repository in reach |
| goes no further | 65 | `refused-state` | what was read is refused: `words` names the commit and why |
| goes no further | 66 | `not-opened` | the organization files no repository for the project yet |

### Organization forge addresses

A project's repository on the organization's own forge is reached as the organization is. When `organization.yml`
names the organization over ssh, as `git@<forge>:...` or `ssh://git@<forge>[:port]/...`, a project repository filed as
`https://<forge>/<path>` on the same host is read and written over ssh in that form, so a start, `project show`,
`project sign`, `project sign-repository-file` and `project create-repository` need no forge token where the
organization needs none. A repository on another host, an https address with a port of its own, and every address of
an organization named over https are used as filed.

### Missing homeserver

A start never needs a homeserver unless it names a conversation. Where it names one and this host does not say where
its homeserver is, the conversation is kept on this machine's own homeserver, so only people and tasks of this machine
reach it. A project file names no homeserver: one that declares settings under `mail.transports` is refused.

### Certifier refresh

A key revoked in the organization counts until the project is next taken, by a start or [between
starts](#between-starts). It stays a believed certifier of the project's messages on a machine until then. On a host, the host's file
answers at once, because root keeps it current.

### Host placement files and fetch tokens

A host answers for the organization. A root-owned file for each project, under
`/etc/porelo-host/organization/projects`, gives the project's keys, its address and where to fetch from, and a start
reads it instead of asking. A person root has locked cannot read it, and is answered as on any other machine.

Where
that file's `fetch_from` is the host's own gate, `http://127.0.0.1:<port>/`, the fetch uses a forge token made for this
person by the host's helper, `porelo-host forge lend-token`, for that fetch alone, kept in memory and given to Git in
its environment; no other address asks for it. A locked or revoked person is 65 `refused-state`, and anything else
from the helper is 69 `cannot-say`.

The lent token stands beside the person's own, which stays valid, and the helper
deletes lends a day old; a fetch that still fails is tried once more with a new token. The homeserver and the room in that file count only when
`project.yml` names none.

### Central changes on a host

A change at the central forge waits on a host with a forge of its own. There, a start fetches from the host's
forge, so a commit at the central address reaches it only after `porelo host pull` and a merged task. A deploy
key can stay listed at the central forge after a project goes: porelo-host's documentation has the detail.

### Project name collisions

A name both the organization and this machine use is the organization's. `porelo project list` shows that one row,
with its `source`. A person the organization does not list under that name gets no row for it.

### Local project removal

A project of this machine alone is this machine's business. Write its file by hand, or start a task in a checkout
holding one: nothing judges it, and the person who wrote it runs it. `porelo project remove` takes it away again. A
project the organization named goes when the organization no longer names it, the next time it is taken.

## A key Porelo does not know

**Every key Porelo does not know is refused, and the file with it.** Ignored, a key would be no setting at all while
the file looked applied. The refusal names every fault at once, each with the file, its line and the key. Where a key
belongs elsewhere, it says where, and for a key within two letters of one it knows, the key meant:

    project.yml:3: 'project.securty_class' is not a setting; did you mean 'security_class'?
    project.yml:7: 'mail.upstream' is not a setting; it belongs under 'project:'
    project.yml:9: 'image.base_image' is not a setting; write 'from' instead
    project.yml:14: 'repositories.backend.image' is not a setting; a repository's image is in its own porelo.yml, and the project's is 'image' at the top level

**A file written for a later Porelo is refused by an earlier one**, saying the key is not one this Porelo knows and
that it may be older than the file: every person who starts a task of the project updates before their next start.

### Unsupported keys and replacements

| Refused key | Write instead |
|---|---|
| `base_image` | `from` |
| `snippet` | `run` |
| `snippet_file` | `run_file` |
| `image.package_sources` | `build.package_sources` |
| `image`, `egress` or `limits` in a `repositories` entry | Put the image in the repository's own file and task rules in the project. |

The refusal names each key's line and replacement. Rewrite the file using the supported form.

A name under `credentials` is lower-case letters, digits, `_` and `-`, a letter or digit first, at most 31, and its
destination lower-case letters, digits and `-`; two names that become one variable in a task (`a-b` and `a_b`) are
refused, both named. A transport under `mail.transports.<scheme>` takes no settings from the project file: one that
declares any is refused when a conversation is kept or a person admitted.

## Reaching a private repository

Git reaches a repository with the person's own credential, found by what the use needs: the instance the
repository belongs to, `git` with the function `fetch` or `push`, and the person as holder. An `ssh` address
takes an ssh key, an `https` address a token or a login, declared with `porelo credentials declare`. See
[credentials](credentials.md) for declaring credentials and how a need is answered.

The credential needs read access to the project's own repository, which the machine reads for its
configuration, and write access to work repositories, where it pushes approved work. A token for git
needs no forge administration right. The forge's API uses a token for its own operations, separately
from git.

## What is not in here

### Providers

Providers. They are chosen per run: `porelo task start --provider openrouter`. An agent is named per
repository (`repositories.<repository>.agent`), and `--agent` chooses another for one run.

### Secrets

Secrets. Everyone who can read the repository reads this file. Credentials live in the vault;
`credentials:` only names vault entries. See [authentication](credentials.md).

### Paths

Paths. Where the workspace, state and gate mirror live is Porelo's choice; `porelo doctor` shows it.

