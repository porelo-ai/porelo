# What a task may do

A task's start fixes what it sees and what it may do, and Porelo keeps its own rules whatever a start asks.

## The parts of a start

A start records five parts: workspace, landed work, equipment, rights, and what the task may call of a service.

- **Fixed for the task's life:** a task brought back keeps the parts it recorded; a start naming a different part is refused as `RightsChanged`.
- **Container shape:** the workspace, the landed work it reads, and the project's services shape the container at start.
- **Refusals when a right is missing:** an act whose right the task lacks is refused with `RightMissing: <right> (<act>)` — returned to the task in the refusal of what it handed to its mailbox, and recorded in its gate's log for a push. A method on the task's own endpoint that its rights lack is omitted for it.
- **Options and errors:** see [Commands](commands.md) for CLI options and [Running](running.md#the-parts-and-place-of-a-tasks-run) for the place and its errors.

### Workspaces

| Workspace | What the task sees |
|---|---|
| `own` | Its own branch and a gate that takes its pushes. |
| `foreign` | Another task's push or pull request, frozen at its head and read only; with `push` [at a pull request in `default`](#changing-code-at-a-pull-request-in-default), its own branch on top of that head. |
| `readOnly` | One repository, read only, no gate. |
| `allRepositories` | Every repository of the project, read only, no gate. |
| `none` | An empty directory, no gate. |

### Landed work and equipment

- **`readLanded`:** lists other tasks whose landed work this task also reads, read only. The task a start names in
  `fromLanded` is among them ([Starting on landed work](how-it-works-details.md#starting-on-landed-work)).
- **`projectServices`:** one switch granting the project's credentials, package repositories, host services, egress, and
  [the containers its builds may start](security.md#the-containers-a-build-starts).
- **`toolGrants`:** what the task may call of each service the project file lists under `signed` and each MCP
  server under `mcp_servers`: tools, resources and
  prompts by name or pattern, tools by access, and sampling, all within what the file releases
  ([Project file](project-file-details.md#what-a-task-may-call-of-a-service)). A start naming none takes all of it.

A task writes at every pull request as the forge instance's account, whoever opened the pull request; no start names
another account.

### Rights

| Right | What it allows |
|---|---|
| `push` | Pushes work to its gate. |
| `reply` | Answers in a thread at its place. |
| `openThreads` | Opens a thread at its place. |
| `resolveThreads` | Marks a thread at its place resolved. |
| `start` | Starts tasks of its project through its own endpoint. |
| `stop` | Stops the tasks it started. |
| `done` | Declares how its own work ended. |
| `report` | Reports back to whoever started it. |
| `reject` | The one judgment: discards the waiting push it reads. |

- **Place actions:** `push`, `reply`, `openThreads`, and `resolveThreads` act at the task's place.
- **Endpoint actions:** `start`, `stop`, `done`, and `report` run through the task's own endpoint, which exposes each method only where the project's `mcp` section names it and the task holds its right (see [Project file](project-file.md#a-tasks-mcp-endpoint)).

## The rules Porelo keeps itself

Each start rule is checked before anything is made and refused as `StartRuleBroken` with the rule and the part that breaks it. Every start — by hand or through a task's own endpoint — is held to these rules, except `exceedsParent`, which applies only to starts through a task's own endpoint.

| Rule | Named by |
|---|---|
| Own project only: a task's place is a push or pull request of a repository of its own project, and it starts tasks of its own project. | `PlaceUnreadable` (`NotInProject`, or `NoSuchPush` for a name nothing of its project waits under) and `ProjectNotItsOwn`, not `StartRuleBroken` |
| A task reading another task's work gets nothing that leads out: no project services, nothing of a signed service, no `push`, no added credentials, no clearance of `allow` or `off`. Two exceptions: `push` [at a pull request in `default`](#changing-code-at-a-pull-request-in-default), and a start with no agent and no right ([trying waiting work](commands-details.md#trying-waiting-work-without-an-agent)), which gets the project's services, still with no credential. | `foreignWorkLeadsOut` |
| Another task's work has no default rights: a start there names them. | `foreignWorkNamesNoRights` |
| A judgment only at another task's work: never over its own, nor in a workspace with no waiting push to discard (`readOnly`, `allRepositories`, `none`). | `rejectOverOwnWork` |
| Only a service the project file lists under `signed`, or a server under `mcp_servers`, can be granted. | `serverNotListed` |
| A grant lies within what the file releases of the service or server. | `toolNotReleased` |
| No judgment beside `push`. | `rejectWithPush` |
| `push` only from its own work, or at a pull request in `default`. | `pushWithoutOwnWork` |
| A task started through a task's endpoint holds at most what the task that starts it holds: its workspace, services, account, rights, landed work and what it may call of a service. | `exceedsParent` |

### Changing code at a pull request in `default`

In `default`, a pull request of the repository a start is for is always another's work to a new task, the person's own
pull request included, since nobody checked the code the agent reads there. A start may name `push` at it all the same:

- **What the task gets:** a branch `porelo/<task>` that starts at the pull request's head, and its own ref at the gate.
  Without `push` the gate takes nothing from it.
- **What stays closed:** every other limit of a task at another's work holds, as the rules above say, and it sees no
  other task.
- **Where a guarded task's commits go:** they wait at the gate like any work, compared with the head the task started
  from. Approved, they are in the checkout as `porelo/<task>`, also for a pull request from a fork. Nothing is pushed
  to the pull request; the approval names the branch it comes from, where the forge says it, and you push there.
- **Where an online task's commits go:** to the pull request's branch at once, on top of the head the task started from
  or of what its gate put there. Once somebody else pushed there, the next push is refused and their commit stays. A
  start with `push` is refused at a pull request from a fork, at one from the repository's default branch, at one whose
  branch the forge does not say and at one that is merged or closed.
- **What online means there:** nobody sees such a commit before it stands on the pull request's branch, while the agent
  has read code nobody checked. The start says so in one line. `porelo review --online` never gives `push`.
- **When the pull request moves on:** the next run reads the new head. A workspace that holds commits or changes of
  its own stays where it is, and the new head is there as `porelo/pinned` to be merged.
- **Everywhere else** `push` at another's work is refused as before.

### Message dispatch rule

A task that reads another task's work sends nothing except to its own review: a message addressed to anyone else is refused when dispatched or released by the rule `readsAnothersWork` (not a start rule).

On its own endpoint, such a task is answered by `List`, `Watch`, `Events`, `Arrivals`, `Prompts`, `Talk` and `Authorizations` only what concerns itself and the push or pull request that is its place: no other task's name, prompt, branch or commit id, and `Arrivals` only the entries of the commits it was pinned to. A record that cannot be read gives the same narrow answer.

### Defaults

- **No part named:** own work with `push` and `reply`, the project's services, and the account `author`.
- **No gate (`readOnly`, `allRepositories`, `none`):** the project's services and no rights.
- **Empty list of rights:** a start holding no rights, never the default set.

## The operator

The operator is the human who owns the account.

- **No task right binds the operator:** a right belongs to a task, and no caller of the daemon's interface can lack one.
- **Judgment stays with the operator:** a task's own endpoint carries none of the operator's judgment methods ([Project file](project-file.md#a-tasks-mcp-endpoint)). The operator approves a waiting push and releases or refuses a held item.
- **Rejection scope:** the operator can reject any waiting push; a task holding `reject` can discard only the push it reads.
- **Host accounts:** who has which account on a host is in [Hosts](hosts.md#a-persons-login-on-a-host).

| What bounds the operator | Where |
|---|---|
| The project's security class: an `offline` project refuses `approve`. | [Security classes](security.md) |
| The organization's roles, for what is changed in the organization. | [Roles](roles.md) |
| The operator's own MCP client's list of methods it may call. | [Running](running.md#porelo-in-your-own-mcp-client) |

## When comments wait

What a task hands to its review waits by its place, its project's class (in `default` the class the submitting task was started with), and whether a certified key signed it — never by anything the task says.

| Place | Signed | Unsigned |
|---|---|---|
| A waiting push at the gate | Goes into the push's threads at once. | The same: nothing is held there. |
| A pull request of a `guarded` project | Held until the owner account releases or refuses it. | Held, marked unsigned. |
| A pull request of an `online` project | Goes to the forge at once. | Held, marked unsigned. |
| A pull request of an `offline` project | Refused: an offline project has no pull request. | Refused alike. |

A task's reply to a thread counts as an item here. An unsigned item the owner account releases, a reply among them, stays marked `unsigned` in the hold journal.

An online start of `default` without an Ed25519 key in the person's SSH agent is refused before anything is made, so no online task's comment waits only because nobody could sign it. A guarded start needs no key.

The owner account may change the text of a held comment or reply before it releases it, with [`porelo gate edit`](commands-details.md#gate-edit), and no task can. The new text passes the same rules as the agent's, only the text changes, and a decision that names the digest from before the change is refused. The item stays marked `edited` in the hold journal.

An item that goes to the forge at once is never held for a decision: the hold journal keeps it in one entry that says the rule released it, so `porelo gate held` shows it only when it did not arrive, and the owner account then decides it. Before it is sent, its project's class is read again: once the project is `guarded` or `offline`, the item is not sent and is listed there, with the reason that the project's class no longer lets it go at once; a project file that cannot be read leaves it waiting to be sent, and the daemon's log names why. An item the owner account released is sent whatever the class says now. The journal says for every released item whether the rule or the owner account released it. An item written at once into a waiting push's threads gets no hold entry at all; the event log names it.

Regardless of place, two additional conditions hold a message addressed to the review until a person releases it:

- A finding of the message filter.
- An unsigned message to the review that is neither a submission nor a reply.

How review comments are read before a run sees them is set by the project's `reviews.comments`: `extended` by default, or `trusted` when explicitly chosen (see [the project file](project-file-details.md#git-and-review-instances)). Held messages are in [Messages](messages.md).

## The two borders outward

Where a task's `push` goes beyond its gate is set by its project's class (see [Security classes](security.md#the-three-security-classes)):

- **An `online` project, and a task of `default` started with `--online`:** the task branch goes on to the upstream at once, under the name described in [Running](running.md#being-told-what-the-build-of-a-push-did).
- **A task that goes on in a pull request:** its work goes to [that pull request's branch](how-it-works-details.md#going-on-in-a-pull-request) alone.
- **On a host:** the gate passes the task's branch to the host's forge as `porelo/<task>`, whatever the project's branch scheme says; how work goes on from there to the central forge is in [Hosts](hosts.md#a-push-judged-when-it-arrives).
