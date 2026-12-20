# Messages between tasks in detail

This page describes routing, transport membership, message checks and mailbox lifetime.
The [user page](messages.md#what-the-agent-is-told) reproduces the agent's instructions and message examples.

## Routing and peer names

| Sender and destination | Delivery |
|---|---|
| Task, `metadata.to` names a task here | Only the named task, after the delivery checks. Exact container and room display names also match on arrival. |
| Task, `people` or a name identifying no local task of the project | No task here receives it; no answer goes to the sender. People still see it in the room. |
| Person in the room | Every local task of the project; `@` and a task's name identifies the intended task. |
| Person in a direct chat | Only that task. |

An agent may send only the peer names its card lists in `metadata.to`. The host does not filter a person's
words; it filters an agent's outgoing messages. A task's own room message is never delivered back to it.
Only messages from people who joined the conversation are accepted. Their joined names are peers watched
under `mail.rules.room`.

Watching is set once per project by `mail.rules` in [The project file](project-file.md).
A person can hold a peer's messages; no other watching choice is made per task.

## Mailbox passes and agent wakeups

- The daemon processes every mailbox every 60 seconds (`PORELO_MESSAGE_SECONDS`) and when a message lands
  in a watched directory. `porelo talk pass TASK` processes one task immediately.
- A directory the kernel cannot watch, because inotify watches ran out or it cannot be read, gets the timed
  pass alone.

  The journal names the directory and reason as `message watch: not watching ...`.
- An agent resting at its prompt is woken by a message naming it, a direct message, or a person's room
  message naming nobody. Porelo types one fixed line into the terminal, never while the agent asks a person a question.
- Only agents declaring both a resting screen and a screen asking a person a question can be woken.

  Otherwise the agent checks its mailbox as its guide requires.
- A room message naming only the administrator or relay helper reaches and wakes no task. The relay answers
  the person once in the room.
- Ended unattended work has no terminal to wake. Messages wait for its next run. `inboxWaiting` counts waiting
  messages, including while the task is stopped.

## Files and standing instructions

| File | Contents |
|---|---|
| `/run/porelo/mail/README.md` | The same mailbox guide for every task of this Porelo version. |
| `/run/porelo/mail/agent-card.json` | Current peers and, under `you`, the short task name, room display names and container name that match the task in `metadata.to`. Room names are empty until set. |

Every task with a mailbox gets the guide. An agent declaring how it takes standing instructions receives
it at each start, after the `/porelo/files` section of its guide to Porelo.
See [what a task's agent is told](running.md#what-a-tasks-agent-is-told).

## Where the conversation lives

A conversation belongs to the tasks whose starts name it: `porelo task start --conversation NAME`, or `Start`'s
`conversation`. Its tasks and the people in it hear each other and nobody else; a task of another conversation of the
same project is no peer and receives nothing. A task whose start names none takes part in none. A project has no
conversation of its own. For Matrix, each conversation is one room.

The transport is the one named under `mail.transports` in the [project file](project-file.md). Where the file names
none, it is the one installed transport that keeps conversations; with none installed, or several, a start that names
a conversation is refused before anything is made.

### Organization names and retries

On a host following an organization, each admitted person's chosen name comes from their verified
organization card. The host pairs names only with the logins admitted after card locks, and passes
them as `settings.names` on `keep-room`'s JSON stdin beside the administrator credential. Names never
grant admission or change the login that owns an account. Person rows without names remain
readable; the host invents no name from a login.

The transport makes a named missing account with that name and names an existing account only if it
has no name. Any nonempty name the person sets in their Matrix client survives subsequent follows. A display name must contain 1 to 64 characters after trimming, without control or format characters,
`@` or `:`; commas, equals signs, quotes and backslashes are ordinary name characters.

The host
reports invalid names by login without printing their values and reconciles membership with the
remaining names. If the transport refuses names with exit 64, the host reports the refusal and
reconciles the same admitted logins without names. Later follows keep reconciling membership and
retry those names only after the supplied name map changes.

A transport configuration refusal
(exit 78) still leaves the room alone; a transient refusal (exit 75) is retried on the next follow.

### Homeservers and task accounts

[Matrix configuration example](messages.md#where-the-conversation-lives).

- **Without `homeserver`**, the conversation is on a homeserver of your own account, run as a user unit on a
  port the transport picks and keeps. It needs no root, and no other user on the machine shares it.
- **A task of an `offline` project takes part in no conversation**: the project's messages never leave this machine.
  A start that names one says so and goes on without it.

- Sending, polling and every other verb except `setup` run behind the
  [transport's network fence](security.md#a-transports-network), with only the saved loopback ports mapped.
- **On a shared homeserver every account is a person's**, named by their login, whatever machine they sit at: the
  transport is given this account's login and suffixes each account it makes with it, so two people's tasks of the
  same name never meet on one name.
- **Each task gets an account of its own** when it starts, and the account is deactivated when the task is
  removed.

  Its token stays in your vault; the task never holds it and has no route to the homeserver.
- **The room is the conversation.** The persons see every message there.

  A task's message is handed
  only to the task it names here; a person's words in the room reach every task of the conversation.
- **A person joins** with `porelo talk join --project PROJECT --conversation NAME PERSON`, which makes them an account, invites it into the
  room and prints the login once for their client; `--into-vault ID` keeps the person's access token in the vault
  as a credential of that id instead and prints no password but the room's id, which is how an agent joins; `--display NAME` is the name the room
  shows for them, which is how others address them.

  `porelo talk members --project PROJECT --conversation NAME` lists who joined and their
  accounts. `porelo talk remove --project PROJECT --conversation NAME PERSON` removes them through the transport and, only after it
  succeeds, from the members list; it says why if their account stays.

  Their room messages no longer reach
  tasks, and tasks can no longer address them by their joined name.
- **Being in the room is not enough to be delivered.** A task's message naming no task here reaches none, silently;
  the persons still see it in the room.

  A task's message naming a task here is checked before delivery: it must be
  signed by a task's key that one of the project's certifiers certified, valid when the message arrives. A message that fails those checks is held and you are told, with the key named.

A transport is a package on the host; [writing a transport](transports.md) says what one answers.

### Room membership over the daemon

The daemon's `RoomMembers(project, conversation)` reads the room's current membership through the transport. It returns the
room and each member's `id`, `shown` name, `state` (`join` or `invite`) and `kind` (`task`, `person`, `helper` or
`other`). Only a task carries `task`, the container name checked against this project's tasks on this machine;
on a shared server only this account's own task members are included. These are transport claims for display,
not permission to deliver a message. `MessageMembers` and `porelo talk members` read the host's admitted people.

| Answer | Meaning |
|---|---|
| Empty members list | The room exists and has no members. |
| `NoTransport` | No transport, or no `members` operation. |
| `NoRoom` | The conversation has no room here yet: no task started in it and nobody joined it. Also when no transport keeps the project's conversations. |
| `HomeserverUnreachable` | The server could not be reached; transport exit 75. |
| `ConversationRefused` | Missing settings or secrets (78), or malformed response (76), with a diagnostic. |

Reading never creates a room or joins anyone.

It requires a transport that takes secrets on stdin, and is unavailable as a task's MCP tool:
the server's display names are read for the operator's room dialog.

### Membership paging

A transport's answer may hold 16 MiB, a daemon reply one varlink message of 4 MiB. When the members do not fit,
the reply holds as many as fit and `paged`: the reading's name, how many members it holds and where the next page
starts. `RoomMembersPage(project, reading, from)` gives the rest of that same reading, page by page, each fitting
one message, with `next` until the last; together the pages give every member once, in order.

The daemon keeps a
reading ten minutes, the 16 newest and at most 64 MiB of them together; one no longer kept, or of another project,
is `RoomMembersReadingGone`, and the client asks `RoomMembers` again. `RoomMembersPage` is no task's MCP tool
either.

## What the host guarantees

### Message signatures and certificates

Every message is signed on the host by its task's own key, never in the task: a detached OpenSSH
signature in the `porelo-message` namespace over its exact bytes, made with the task's plain Ed25519 key, which
Porelo holds outside the container. It is not your login key.

The signature names only the key; the receiver
looks up the key's certificate by its fingerprint, as `porelo task certificate <fingerprint>` answers it - what
this machine kept when the task started, else what the host the task runs on keeps - and accepts the message
only when one of the receiving project's certifiers issued that certificate and it is valid at the moment the
message arrives, by the receiver's clock, whatever time the message claims.

The certificate must name exactly one
task, `task:<project>:<task>`, with names a project and a task can have. A task without a project accepts the
person who certified its own key when that key is certified for this very task, and while the vault holding that
is locked, what arrives for it waits; a task whose project file cannot be read accepts nobody.

A task's project
is the one its container is labelled with, else, once the container is gone, the one its start recorded, else
its name when it fits one project alone; so a removed task keeps its own project's certifiers. A task with no certified key sends nothing signed: its messages are held and it is told, all but a run's
submission to the review and its reply to a review thread, which go on unsigned through the filter.

At a push waiting at the gate its items
go into the push's threads at once, marked `unsigned`, and its reject is judged as a signed one's, since nothing leaves the machine
and the host stamps the mailbox each item came through; toward a pull request each item goes into the gate's
holds marked `unsigned` for the owner account's decision and never at once, and stays marked so once released;
while only the vault is locked they wait.

Anyone can check
a signature with OpenSSH, given the task's public key as the certificate names it:

```
echo "task <task key>" > allowed_signers
ssh-keygen -Y verify -f allowed_signers -I task -n porelo-message -s <message>.sig < <message>
```

### Peer trust and sender identity

Trust is a property of the peer. A message from a `vouched` peer is delivered once its key traces to a
certificate as above; the peer is the task's name for a task of the same project, and its whole principal,
`task:<project>:<task>`, for one of another project, which is also how `mail.peers` names it.

A message's
`metadata.from` may name its sender either way: by that peer name, or by the whole principal, which passes in
every project; one that is absent or `null` names nobody. A message whose `metadata.from` names anyone else is
held. No task is named `people`, `person` or `review`, the names the room's people, a person's own note and the
review go by.

One
from an `external` peer, or one the project does not list, is also put through the filter on the way in.

### Review replies and submissions

A task's message to `review` is a reply to a thread of the review of its own work, or a run's submission
of comments, replies and resolved threads on a pull request, never sent anywhere: after the filter has
passed it (and a person has released it, when the filter only reported a finding), the host hands it to the
review as the task whose mailbox it came through, whatever its `metadata.from` says.

Both are
`metadata.kind` `comment`. A reply names its thread in `metadata.thread` and has exactly one text part. A
submission has no `metadata.thread` and exactly one part, a data part holding one
[review profile 2](review-profile.md) document of kind `submission`; the review checks it against the run's pinned state and judges every item by the task's
recorded rights at its place before any goes on: a resolve needs `resolveThreads` and a thread at the run's
place.

At a waiting push at the gate each item goes into the push's threads at once, a resolve marking its
thread resolved by the task; at a pull request of a `guarded` project each is held for the owner account's
release; at one of an `online` project each goes to the forge at once; an `offline` project has no pull
request, and a submission for one is refused.

One of any other shape, or one the review refuses, comes
back to the task with the reason.

No peer is named `review`.

### Tasks reading other work

A task that reads another task's work writes to its review alone. Its recorded parts, read from its
state and then from its durable record, decide it: such a task is enrolled in no conversation of its
project, at its start, at a resume and at a start again, and a message it addresses to anyone but `review`
is refused before any hold, moderation or budget, by the rule `readsAnothersWork`.

The task is told so as
for any refused message, without a word of the message, and nothing of it is kept, so no release sends it
on; a message the filter refused is never delivered to a peer after all either. A task whose record does
not read is treated the same way.

Its review items, and everything delivered to it, stay as they are.

### Order and duplicate delivery

No order is promised, and nothing is delivered twice: a message whose id already reached a mailbox is
dropped and logged.

### Mailbox lifetime

The mailbox lives exactly as long as the task: a stop, a start or a reboot leave it as it was, and the
task reads its own sent messages back from `sent/`.

`porelo task remove` refuses while a message is unsent
or undelivered; `--rescue` hands it over first, `--force` removes regardless.

### Records and refused originals

What happened to each message is in a hash-chained record on this machine, never its text in the log;
`porelo talk verify` names the first entry that does not check out.

Refused originals are readable only by
your account and go when the task is removed; the record itself is kept, readable only by your account, in
`mail-archive/<container>-<time>` of the state directory, so the task's name is free for its next start.

### Person messages

A person's message is taken from outside what the task can see or write, which is what lets it count as a
person's; a task that writes a message claiming to be a person's has it held.

