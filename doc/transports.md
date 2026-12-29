# Writing a transport

A transport is a package on the host that carries signed messages between Porelo installations. Porelo
finds it, asks it to describe itself, and runs it as a command; it never runs inside a task. This technical contract is for transport implementers. User steps are in
[messages between tasks](messages.md#where-the-conversation-lives).

## Where it is installed

A transport is one directory, `adapters/<name>/adapter`, under `$XDG_DATA_HOME/porelo` for one account (which wins
over the packaged one of the same name; `porelo doctor` names both) or `/usr/libexec/porelo` for a package, whatever
other services the adapter offers. Porelo runs only `adapter` and reads nothing else in the directory, and the
directory's name must equal the `adapter` its describe gives, or the program is listed as refused by name. It serves
a `transport` service in its describe; one that does not is not a transport.

The file `adapter` must be a regular file its owner may execute, and neither it nor its directory may be writable by
others (writable by its group is taken: an account is not guarded from its own group): what another account can
rewrite is not run. A symbolic link is followed only while its target stays
under the `adapters` directory it lies in. An `adapter` that is none of this is listed as refused, with the reason,
and still hides a packaged adapter of the same name, so a broken copy of the account's is never replaced silently;
`porelo doctor` names it.


## What every transport answers

### Process environment

**Every verb starts from a chosen environment**, as the message filter does: the search path, the account, its home,
shell and temporary directory, its locale, time zone, XDG directories, user bus and telemetry settings, and nothing else
of the caller's. Where the account sets none of `LANG`, `LC_ALL` and `LC_CTYPE`, it gets `LANG=C.UTF-8`, so an argument
or a path holding non-ASCII characters reaches it whole; a locale the account sets, even `C`, passes unchanged.

**For telemetry it gets four variables more, each only where there is a value**: `OTEL_EXPORTER_OTLP_ENDPOINT` and
`OTEL_SDK_DISABLED` as the caller has them, or `OTEL_SDK_DISABLED=true` alone when the address has a user, a key or a
query, `OTEL_SERVICE_NAME`, `porelo-transport-<name>` by the adapter's directory
(`porelo-<name>` for the filter), and `TRACEPARENT`, the trace of the work that started the verb. A header setting of the
collector never passes, since it may hold a key. [Traces, measures and log lines](telemetry.md) says what is sent.

### Time limits

**Every verb is handed the limits line before it**: `adapters/<name>/adapter --limits <line> <verb> ...`, the
four time factors of the account that starts it, or of the host when `porelo-host` does, as
[time limits](limits.md) defines the line. A transport refuses a line it cannot read with exit code 64 before anything
is done.

### Describe

`describe` reads nothing and prints one JSON object. Its common members are the answer an
adapter gives to `Describe` in [porelo-contracts](https://github.com/porelo-ai/porelo-contracts): `adapter`, `services`, and optional `git` and forge facts (`ciPaths`, `apiAliases`, `revocationHints`, `keySettingsPage`, `accountKeysPage`, `deployKeysPage`, `pullRequestRef`, `gitUserName`, `displayName`, `knownHosts`), which a transport leaves out. A transport names one service,
`transport`, using contract `Transport` at version `"1.0"`. It runs as an executable with the verbs below; there is no
transport kit and no service to implement.

```json
{
  "adapter": "example",
  "services": [
    {
      "name": "transport",
      "contract": "Transport",
      "version": "1.0",
      "functions": ["send", "poll", "receipt", "read", "setup", "enroll", "retire", "close", "join", "part", "members", "clear", "settings", "admit", "dismiss"],
      "credentialKinds": ["token"]
    }
  ],
  "poll": true,
  "confirms": "read",
  "max_bytes": 1048576,
  "credentials": [],
  "hosts": [],
  "attests": [],
  "lifecycle": ["setup", "enroll", "retire", "close", "join", "part", "members", "clear", "settings", "admit", "dismiss"],
  "takes": ["login"],
  "secrets": "input"
}
```

- **`adapter`** is the program's name, the name of its directory, `adapters/<name>/adapter`, which is how it is found.
- **`sockets` and `keeps` are claims the transport makes about where it serves and how it is kept.** `sockets` is a
  list of `{"role": "<word>", "path": "/absolute/path"}` the transport serves on, at most 16, each role once (a
  lower-case word of at most 32 letters, digits and hyphens) and each path already in normal form; `keeps` is a map of
  `backup` and `restore` to the argument list that runs them, with the literal `<dir>` for the directory. Porelo
  refuses a `describe` whose shape is wrong. It runs neither `keeps` command; it reads `sockets` for one thing:
  `porelo service connect <name>` on a host connects to the socket of a role that exactly one installed transport
  reports, else, when `<name>` is a transport's own name, to its only socket; no role name is special.
- **`send` is mandatory.** Optional functions are `poll`, `receipt`, `read`, `setup`, `enroll`, `retire`, `close`,
  `join`, `part`, `members`, `clear`, `settings`, `admit` and `dismiss`, each naming the verb it supports. `describe` is the
  common handshake, not a function of `Transport`.
- **`credentialKinds` names the kinds of credential the transport takes, and at least one.** A description with none
  is refused; a credential of a kind it does not name is never lent to it.
- **`functions` is explicit.** It lists every supported function, mandatory and optional. A function left out is
  never called; the feature that needs it names the missing function and the program.
- **`credentialKinds`** lists the kinds of credentials the service takes. Credential names and how each reaches a
  verb are still given by `credentials` and `secrets` below; listing a kind grants no credential.
- **The service's major is exact; its minor is at most Porelo's.** An unknown contract or major is refused as
  `AdapterVersionUnknown`, a minor above Porelo's as `AdapterTooNew`, a missing
  mandatory function as `AdapterLacksFunction`, and an unknown function as `AdapterFunctionUnknown`. Each refusal
  names the program. A description naming no service is refused and grants nothing: no polling, attestations or
  credential lending.
- **Transport-specific members stay beside the common members.** `poll`, `confirms` and `lifecycle` agree with the
  functions listed: `poll: true` requires `poll`; `confirms: "receipt"` requires `receipt`; `confirms: "read"`
  requires `receipt` and `read`; and every lifecycle verb is a function. Delivery options such as `shown` and
  `mention` remain the fields described below.
- **A member of a wrong type refuses the document it stands in, naming the member and never its value**, in
  `describe` as in every answer below and in the file of a person's words. A member that may be left out may also be
  `null`; a member Porelo does not know, and a word it does not know where the member is a text, are passed over. A
  refused `describe` reads `The transport <path> gives a misshapen <member>`, and the transport is not used until it is
  repaired.

### Delivery verbs

- **`describe`** prints the common description above; `poll`; `confirms` (`handover`, `receipt`
  or `read`); `max_bytes`; `credentials` (for example `[{"name":"PORELO_CHAT_ACCESS_TOKEN","as":"env"}]`);
  `hosts`; `attests`; and, if it keeps a conversation, `lifecycle` (the verbs below it offers) and `takes`
  (`["login"]` to be told the person's login); and `"secrets": "input"` when it takes its secrets on its
  standard input (below). A transport whose description cannot be read is not polled and attests nothing. `porelo doctor` lists each installed transport in its `transports` check with its services as the describe names them (service, contract, version and functions), and names one whose description the reader refuses, with the refusal.

- **`send <file> <sig> --to <rest>`** hands one message over. `<rest>` is the peer's address after its first
  colon, never a path Porelo invented. It prints its receipt as one JSON object, `{"reference": "..."}`.

- **`poll --into <dir>`** writes what arrived into that directory, each message with its detached signature as
  `<message file name>.sig`, and prints nothing: Porelo reads its exit code and its words on standard error alone. A
  message without a signature gets no `.sig` and is held.

- **`read <reference>`**, for a transport that confirms `read`, marks a message read with the reading task's
  secrets, printing nothing; repeating the call still exits 0.

- **`receipt <reference> --by <address>`** prints `{"state": "read" | "delivered" | "unknown", "at": ...}`, exit
  0 for all three. An answer whose `state` or `at` is of a wrong type is told as a failure and not recorded as read;
  Porelo asks again at the next pass.

### Setup progress and errors

`describe` may give `waitsOn`: one line of at most 80 characters naming what `setup` waits on,
for example `"the room's homeserver"`. Porelo shows it before calling the transport, falling back to
`the <scheme> transport` when it is absent or empty. A transport's last nonempty line on standard
error is shown as the cause when `setup` or `enroll` fails, with terminal controls removed and cut
to 300 characters. That line must never hold a secret.

While a verb runs, each line it writes on standard error reaches a person at a terminal, or the step of a task's start,
as it comes. Porelo removes control characters and withholds the secrets it handed over, a line at a time. It cannot know
a secret the transport makes while it runs, or one written in two pieces, so never write those on standard error.

### Optional delivery features

`describe` may also announce options Porelo then passes, each as `true`; an option a transport does not
announce is never passed, since an unknown one is its 64:

| Announced | What Porelo then does |
|---|---|
| `"shown": true` | passes `--shown <file>` to `send`: a file beside the message, written by the host from the checked message, holding the line a person is shown for it, with the sending task's mark in front, as `[unverified] ...`, where it has one |
| `"mention": true` | passes `--mention <account>` to `send`: the account of the task or person the message is for, so the conversation shows whom it is meant for |
| `"persons": true` | passes `--persons` to `poll`: hand over what people say in the conversation as well |
| `"conversations": true` | starts tasks into conversations on it: the transport keeps the conversations of one project apart, each named by `--conversation`. Absent or `false`, a start that names a conversation is refused before anything is made |
| `"waits": true` | passes `--wait <seconds>` to `poll` (at most 30): the server may hold its answer open until something arrives |

### Input and file ownership

Nothing is read from standard input but what Porelo hands a transport: a lifecycle verb's settings, and its
secrets (below). Messages are files. A transport never
changes a message's bytes, never decides whether a message may be sent, never reads another transport's queue,
and never creates a directory: it delivers into the `tmp/` Porelo made and renames, and refuses or defers when
something is missing.

### Exit codes

**Exit codes:** 0 done; 64 usage; 65 not carriable; 75 temporary (the message is retried); 76 answer not
understood; 77 refused by the server; 78 configuration missing. Every code but 0 and 75 is a refusal, said once.

### Attestations

**`attests`** lists facts a transport proves about a message from something the host cannot see afterwards; it is
`[]` for a transport that only carries bytes. A transport that claims a fact and hands over a message without it
has the message held; one that claims nothing has such a file ignored.

## A transport that keeps a conversation

Such a transport offers a lifecycle. Every verb takes the project's settings (what this machine's host says for the
transport; a project file that declares settings under `mail.transports.<scheme>` is refused) and the secrets Porelo kept for it, never as arguments. It prints one JSON object and exits with the codes above. **A setting named `*_file` is a path, never a value.** A setting that carries its
value inline has another name, as a CA's text in `ca_certificate`. Any `secrets` it prints are kept in the account's vault and handed back; they are never
shown, logged or put into a task.

### Conversations of a project

**A conversation belongs to one project and is named by its tasks' starts** (`porelo task start --conversation N`). Its
name is `[a-z][a-z0-9-]{0,47}`, and the same name in two projects is two conversations. A project has no conversation of
its own: a task started without one is in none, and no verb runs for it. `--conversation N` stands right after
`--project P` on `setup`, `enroll`, `retire`, `close`, `join`, `part` and `members`; `poll`, `send`, `read` and `receipt` take
none, since the secrets they are handed say whose they are.

**Which transport keeps them:** the one the project names under `mail.transports` or in a peer's address, else the one
installed transport that says `"conversations": true`, which then gets `{}` as its settings. With none, or with several
and none named, the start is refused.

### Secret handoff

**How they are handed over.** A transport that says `"secrets": "input"` in `describe` gets on standard input one
object, `{"settings": {...}, "secrets": {...}}`, and nothing secret in its environment: `settings` for a lifecycle
verb (`{}` when the project names none), `secrets` wherever Porelo kept some - for `poll`, `read`, `receipt` and
`send` too - as the whole map the transport printed, key for key.
A name that starts with `OTEL_` or is `TRACEPARENT` or `TRACESTATE` is refused and nothing of that map is kept, since
Porelo alone sets those.

Standard input is closed once written. Once its
input holds `secrets`, the transport reads no secret from its environment. A transport that does not say so gets
the settings alone on standard input and its secrets as environment variables, where another process of the account
can read them in `/proc/<pid>/environ`; `porelo doctor` names it. Only transports that take secrets on standard input can borrow a person's credential.

### Borrowing a credential for one verb

**A secret of the person's, borrowed for one verb.** A credential in `describe` may name the verbs it is lent on, and
Porelo keeps no list of them:

    "credentials": [{"name": "PORELO_CHAT_REGISTRATION_TOKEN", "as": "env", "lent": ["setup", "enroll"]}]

On `setup` or `enroll` - no other verb is lent a registration token, whatever `lent` lists - the transport states a need and Porelo lends what answers it: the person's registration token, a
credential at the instance the transport names in its `settings` answer under `lent` (below), whose address is `https://<host>/`
or, for plain `http` on this machine's loopback, `http://<host>:<port>/`, of the transport as adapter, service `chat`,
function `register`, the person as holder and kind `token`. Only a credential that answers that need is lent, never
another entry or another function: a project's file names the server, so any other credential would go to
whatever server it chose. The person stores it with `porelo credentials declare` and the token on standard input,
and `porelo project show` names them in `lent`, for each transport the name it borrows and the instance as
`<transport>@<instance>`; a second registration token for the
same server is refused when it is stored. Porelo reads the record without the vault, and the vault only for its
secret.

What it finds goes into that verb's `secrets` under `name`, and is not kept: a value the verb prints back
under `secrets` or `account` is dropped, and it stays where the person put it.

- **Only a plain `https` homeserver or plain `http` on loopback names an instance:** an address with a user part, a
  query, a fragment or a backslash, or one over `http` anywhere else, lends nothing, since a client could read it as
  another host, and plain `http` crosses the wire in the clear.

- **A host's gate is lent nothing:** a Unix socket, or a name under `.localhost` such as `https://gate.host.localhost`,
  is where the transport registers without a token, and it drops one it is lent. `localhost` itself is no gate.

- **Loopback is `127.0.0.0/8` in dotted decimal, `localhost` or `[::1]`**, each spelled the one way: `http://127.1`,
  `[0:0:0:0:0:0:0:1]` or an octet with a leading zero lends nothing. Its instance keeps the port, `80` when the address
  names none, since another port on loopback is another listener, and is `http://`, so it is never the instance of an
  `https` server on the same host: a token stored for `https://127.0.0.1/` does not reach `http://127.0.0.1:8008/`, nor
  the other way round. Loopback proves nothing about who listens: store one only for a port your own homeserver holds.

- **An `https` instance leaves out the port:** two homeservers on one host share a record, so they are lent the same token.

- **Nothing found:** `secrets` goes without it, and the transport refuses as it would have (78).

- **A shut or unreadable vault, or two credentials answering the need equally:** 77, and the transport is not run.

- **An entry with no `lent` lends nothing**, and a `lent` that is no list of strings refuses the
  `describe`; nor is anything lent for a name other than a variable's (`[A-Z][A-Z0-9_]*`), or one that, after `PORELO_`, does not begin with the transport's scheme and `_` (in any case), so a transport
  cannot borrow the person's other credentials by naming them.

- **Only a transport that says `"secrets": "input"` is lent anything**: in its environment, another process of the
  account would read the person's credential too.

### Lifecycle verbs

| Verb | When Porelo runs it | Given | Prints |
|---|---|---|---|
| `setup --project P --conversation N` | before each task of the conversation starts | the account's secrets | `secrets` (the conversation's), `account` (the account's), `conversation`, `reaches`, and where a person lets the account in, `login`, `address`, `room`, `admitted` |
| `enroll --project P --conversation N --task T` | when a task starts, before its container exists; and by `porelod`, once a minute, for a running task that was started again while this verb or `setup` answered 75, until it is in; `T` is `porelo-<P>-<task>`, the task's own name, whatever its container is called, and `retire` gets the same | account and conversation secrets | `secrets` (the task's), `address`, and `leaves` (`true` when a stop of the task takes it out of its room, as `retire` does; kept with the task, absent or `false` means it does not) |
| `retire --project P --conversation N --task T` | when the task is removed; and when it is stopped with `task stop` or the daemon's `Stop`, on a transport whose `enroll` answered `"leaves": true` for the task (where the next start's `enroll` brings the account back), never in a bulk stop; on such a transport also by `porelod` for a task whose container ended without a stop (it exited, crashed, or the machine was off), at the daemon's start, once a minute and when the vault opens, while no start of it is unfinished | account, conversation and task secrets | `{}` |
| `close --project P --conversation N [--login L]` | when the last task of the conversation is removed, by `task remove` or by `prune`, after each task's `retire`, while no task of it holds a name in it and no other task of it is still recorded on this machine, a stopped one that left its room included; never for a start that failed before its container was made; `L`, for a transport that `takes` `login`, is the login whose `setup` made the conversation | the account's secrets alone | `{"closed":"<room>"}`, not kept; exit 0 also when it was closed before. It leaves the room read-only and takes no task out, so a room that still holds one is refused (78). After a 0 Porelo drops the conversation's relay secrets and records the name as closed in the project: `setup` and `enroll` refuse it from then on, a `setup` that ran while the close did included, and clearing the project leaves the record and drops the closes still to be tried. A 0 whose record cannot be finished refuses the name all the same and is finished at the next removal of a task of the project, without running `close` again. A 75 records nothing and is tried again at the next removal of a task of the project; any other refusal, or a transport that does not offer `close`, is said at the removal and records nothing |
| `join --project P --conversation N --person L` | on `porelo talk join` | account and conversation secrets | `where`, `user` (the account made, which Porelo lists for the person), `room` and `shown` (for the command line), answered once |
| `part --project P --conversation N --person L` | on `porelo talk remove`; `L`, as `join`'s, is always a login, `[a-z][a-z0-9-]{0,31}` | account and conversation secrets | `{"removed":"<account>"}`, or `{}` when nothing remains; any other answer is refused (76) and the person stays listed |
| `members --project P --conversation N` | on the daemon's `RoomMembers` | account and conversation secrets on stdin; requires `"secrets": "input"` | `{"room":"<room>","members":[{"id":"<account>","shown":"<name>","state":"join\|invite","kind":"task\|person\|helper\|other","task":"<container>"}]}`; `task` only for a task; `members: []` with no room before setup |
| `clear --project P` | when a project is cleared from the machine; when the account or its vault is cleared, once for each project this machine still keeps a conversation of, each handed every account this machine keeps for the transport, one at a time; with an account kept and no such project, refused and the account kept | the account's secrets | `removed`: what it ended. It removes no conversation: this login's relays and tasks leave their rooms and log out, and its poll positions are forgotten; the rooms stay, and a conversation ends only by `close` from the login that made it. An answer that cannot be read still counts as cleared, since the transport has acted: Porelo forgets what it kept, clears the other projects, and lists that the transport's `removed` cannot be read |
| `settings` | when a project file is checked, before a verb that is lent a credential, before `enroll`, and by `porelod` at each timed pass for each conversation it polls | nothing: no secrets, no network | `refused`, `warnings` (a value of a wrong type refuses the answer with 70), `lent` (each credential it borrows, by the name its `describe` gives, to the instance it is borrowed at: `https://<host>/` or plain `http` on loopback; a name it did not describe refuses the answer), `person` (the instance a person's access token is held at), `instance` (optional: a text of 1 to 128 characters, no control characters, naming the server the settings point at, equal for equal servers, such as `own`, `unix:/run/x/gate.sock` or `https://h.example:443/`; Porelo keeps the account `setup` made for each instance apart, so projects on two servers never share one, and refuses a verb whose answer gives another kind of value; without it the account is kept by `person`'s server, and without either, one for the transport), `feature` (optional, and only when the conversation needs a part of the installation that can be taken out alone: its feature name, `[a-z][a-z0-9-]{0,31}`, as [feature locks](feature-locks.md) name them, such as `matrix`; any other value refuses the answer, and no key means it needs none. `porelod` holds that feature for each conversation it polls, and `enroll` is refused with 75 while the feature is being taken out and with 69 while it is not installed). A transport that borrows and offers no `settings` is lent nothing |

### Secret scope and setup concurrency

- **Every map of secrets is complete** for the verbs that use it: a conversation's are what `poll` reads and what
  `send` uses for Porelo's own helper answers, a task's are what its `send`, `read` and `receipt` read, and the
  account's go only to lifecycle verbs, including `join` and `part`, never to `poll` or `send`.

- **`setup` is run again and again** and keeps what exists. Porelo runs one `setup` of a transport's account at a
  time, reading the account's secrets inside, so starts at once give the transport the secret the first one kept. A server whose first account exists while Porelo holds
  no account secrets is refused (78), not guessed around.

- **What `setup` and `enroll` hand back is kept before the rest of the answer is read.** An answer with a member of a
  wrong type is refused (76) and the conversation is not remembered, or the task's start fails, but the `account` and
  `secrets` it made are in the vault, so the next `setup` is handed them and `retire` finds the task's. Of an offline
  project's `setup` `reaches` is judged first, and one that cannot be read is refused (77) with nothing kept.

### Network access

- **`reaches`** is every host the project's messages reach, in the transport's own word. Porelo shows it, in
  `porelo doctor` and in the conversation the daemon describes to an interface, and uses the saved reaches to fence
  every verb except `setup`. After every `setup` of an offline project, and again before a task enrolls, Porelo
  refuses a conversation whose `reaches` names anything but this machine: loopback, or a Unix socket by its plain
  absolute path.

- **Every verb except `setup` has a network fence.** Literal IPv4 and IPv6 addresses in `reaches` are allowed;
  host names are resolved before each launch and only their returned addresses are allowed for that run.
  A name with no addresses refuses the verb. Optional reach ports are stripped for the address allowance;
  loopback ports are mapped individually to the host's listeners.

  One address with its port is allowed beside the reaches: the collector `porelod` itself sends its telemetry to,
  so that a transport's own telemetry reaches the same place.
  [The telemetry collector](security.md#the-telemetry-collector) says when it is open.

  An offline project gets loopback alone, for the collector too.
  [The transport's network fence](security.md#a-transports-network) describes DNS access, neighbor discovery,
  failure handling and the accepted limits: unfenced `setup`, DNS as a side channel, and address rotation within
  a run. Every verb retains the account's files and user bus; the fence catches mistakes in a trusted transport.
### Login and membership rules

- **`--login LOGIN`** is added to `setup`, `enroll`, `retire`, `join`, `members` and `clear` for a transport that `takes`
  it, and to `close` as the login whose `setup` made the conversation. `LOGIN` is this account's
  login on the host, which is the person's, always, never the `login` a `setup` answered; Porelo refuses (78) before
  running the transport when it is not a lowercase letter followed by at most 31 lowercase letters, digits or `-`
  (`[a-z][a-z0-9-]{0,31}`), the rule of every other login of Porelo. No verb is given this machine's name.

- **`part` never receives `--login`**, even when the transport announces it. A successful part (exit 0)
  removes the person from Porelo's members list, also when nothing remains. A failure leaves the list unchanged: 75 temporary, 77 refused, 78 configuration
  missing, with the transport's own words. If `lifecycle` does not list `part`, removal is refused (69)
  naming the transport, without running a lifecycle verb.

- **`"admitted": false`** from `setup`, exiting 0 with its `account` secrets, means a person still has to let this
  machine in; Porelo starts no task of the project until it is true, and absent means true.
### Live member listing

- **`members` is a live read**, never setup, enrollment or an invitation. Exit 75 means the homeserver is
  unreachable; 78 means settings or secrets are missing. Its answer lists every member, however many, and is
  read whole up to the 16 MiB of standard output any command's run keeps whole; a longer one, which that run
  cuts to its end, is refused as cut (76), never read in part.

  Room and member ids are at most 1,024
  characters, shown names 256, container names 64 and logins 32. Required fields, known states and kinds,
  and control-free strings are checked; unknown fields are not returned. Duplicate member ids or task containers are refused. A task must be recorded on this machine
  as belonging to this project. A transport that takes `login` must include it on every task member;
  task members with another login are omitted.

  A supplied credential echoed in an answer is refused.
### Admitted persons

- **`--persons` takes no value**: it asks a conversation's `poll` to hand over what people say as well, and names
  nobody. `poll` is given it for a transport whose `takes` list names `persons` or that announces `"persons": true`.
  Which persons are admitted is never told to the transport; Porelo checks it itself on what `poll` hands over, as
  [messages from people](#messages-from-people) says. Porelo has no verb of its own to invite or remove a person.

- A verb a transport does not list is never run.

## Where a person's Matrix client signs in

On a local installation with the Matrix feature, `porelo-host` picks a port on this machine's loopback and records it
in `/etc/porelo-host/local.json` as `{"person":"<login>","matrix_port":<port>}`, root's alone to change. The person's
Matrix client signs in at `http://localhost:<port>`. The window learns the port from the daemon's `Node`, which reads
the file at each call and answers `matrixPort` only in the account `person` names; in any other account, or without the
file, it answers no port. A file that is not root's alone, is not JSON with exactly those two members or names no port
from 1024 to 65535 gives `matrixPortRefused` with the reason instead. A task cannot call `Node`.

## Polling and read receipts

Porelo polls each conversation once per pass with that conversation's secrets, hands what arrived to every task of that
conversation on this machine but the one that posted it, and to no other task of the project, drops what no task here is to read, runs `read` with a task's secrets once its agent has moved a
message into `inbox/cur`, and asks `receipt` about what a task sent, by the recipient's address.

## Messages from people

With `--persons`, a person's words arrive unsigned as `<time>--<scheme>-person-<id>.json`, holding `sender` (the
person's account), `body`, `to` (the accounts mentioned), and optionally `eventId` and `account`. A line that
holds `"direct": true`, or a `via` other than `room`, is refused: Porelo has no direct chat, and only Porelo writes the
host's route. So is a line with a member of a wrong type: the file is deleted and the refusal reads `dropped <file>: its <member> cannot be read`. The
message Porelo makes of them has the id `person-` followed by a UUID derived from `eventId`, or from the file name
without one, so a line read twice stays one message and an agent may repeat the id in its answer.

The
sender must be a person the project's members admit, whether they joined manually or the room's maker keeps them in it:
`account` names that person's host account, only for a sender who is a person's own account on the project's server,
and Porelo takes the words when it is a person neither locked nor revoked among its members who did not join under another account,
from a sender that is neither a task's account nor this machine's.

On a transport that keeps no member list of its own (no `members` verb), the holders of a current key in the host's
file for a project a host on this machine places are admitted by their host account, on every such transport of this
machine: transports are installed by the machine's administrator, so a transport there is trusted as the host is.

It then keeps the sender as that person's account,
apart from who joined, so a task can answer them while its members name them, and not a moment longer;
`porelo talk members` lists admitted persons with their known accounts. A manual join, a remembered account and a
read receipt count only while the members admit that login. A locked, revoked or unnamed login is
neither heard nor answered, and `talk join` refuses it before any transport call.

Its records
stay for a later unlock. An unreadable admission decision admits nobody. A project of this machine alone keeps its manual joins.
A room message with an empty `to` reaches every task.
## Messages to helper accounts

When the line names only the room's helper accounts, the transport instead includes `"helpers": true` and an
empty `to`: `true` means no task reads it, and `false` or no field keeps the ordinary delivery behavior.

Porelo answers such a line itself, once, through the transport's `send`, using the conversation's secrets. It signs a message from `porelo` to the person's account with a key made for that answer alone, which
no task accepts, and passes this line as `--shown`, mentioning the person with `--mention`, when the transport announces those
options: "This is Porelo's technical account; it passes your messages on to the tasks and does not answer
itself.

Mention a task to reach it." A failed answer is reported and never queued or retried; the person file
and the answer's files are removed either way. The transport's poll must omit its own relay's events so an
answer never returns to the tasks.
