# How far a task can get

This technical reference bounds what a task can **reach**, **hold**, **spend** and **produce**.
It assumes an agent follows hostile instructions from something it read.

**Porelo does not detect that.** Any useful task reads text outsiders wrote: the repository, tickets,
release notes, build logs. Nothing reliably separates instructions from content. The bounds below describe what that agent can do.

Each guard is one of two kinds:

- a **control** holds even against an agent that tries to get round it;

- an **accident-catcher** stops the ordinary mistake and nothing more.

The numbers here are checked against the code by a test.

## Reach: what a task can connect to

| | Bound | What it is |
|---|---|---|
| A name the project did not declare | Does not resolve, and the task's proxy closes a connection that gives it, at a declared host's address too | control |
| A declared host | Reached by its name on ports 80 and 443 only, over plain HTTP and TLS; no other protocol gets out | control |
| The upstream | Never reached by a task, in any class: an online task's gate fetches from it and passes the task's own branch on, from the host; no port to it is open in a container | control |
| An empty `egress` section | Deny, never a default that widens with a release | control |
| A `project.yml` or an adapter's answer about a checkout | Opens nothing and chooses no package until a person says yes at a terminal to that text, read once; a start reads this machine's copy of it, and a change in the checkout asks again; an organization's project takes its signed file. A repository's `porelo.yml` is not part of that question | control |
| A reach for an address nobody allowed | Blocked, and raises a clearance prompt: the closest thing on the machine to a hijack alarm | control |
| The git gate, the credential broker, the package repository broker, the task's resolver, its proxy and the server for its builds' containers | One address and a port each on this machine, never "the machine", and none of another task | control |
| A declared `egress.host_services` name | Reaches the host's loopback on TCP 443 only, beside those ports, including offline | control |
| Another task | No path: separate containers, no shared workspace. Messages between tasks go through the filter and the peer table, both on the host | control |
| The host's files | Nothing outside what Porelo itself mounts or writes, and the one directory a person had mounted | control |
| A directory of the host mounted into a task | Only where the person named it at the task's start and accepted the reminder; never a task, a project's or a repository's file or an agent's definition. One directory, at `/porelo/exchange`: the task reads, changes and deletes everything in it that Porelo's entries in its access list open. Porelo's own files, the container storage, the SSH directory and whatever holds or lies in them stay closed. What a program the task leaves there does once a person runs it is not bounded | control |

**A port of a task opened with `porelo task port`** goes one way, into the task: only the person's
command opens it, it listens on this machine's `127.0.0.1` and `::1` and on no other address, it
carries only connections of the account that opened it, and its half in the task listens on no port,
so nothing in the task can open a connection through it. Each forward is journaled. What a page from it can reach is in [security](security.md#a-page-opened-from-a-task).

**The screen of a task with `view`** opens no port, on this machine or in the task. Only `porelo task view`, run as the
person's account, joins it, and nothing in the task can open the way out through it. Each view is recorded. What stays
open: the agent sees what a person types on it. More is in [security](security.md#the-screen-of-a-task).

**The containers a build starts** widen nothing a task can connect to: a network of theirs joins them to each other alone,
and they have no folder of the person's, so nothing gets out through one. Files a build copies into one or out of it pass Porelo's server and are never unpacked on this machine. The task reaches Porelo's server for them at `127.0.0.1:2375`, and their ports at its own
`127.0.0.1`. What stays open: the images are the project's choice, and any program in the task can start any container
the project allows. Each bound is in [security](security.md#the-containers-a-build-starts).

**Not bounded:**

- **The model provider.** Every task has a working route to its provider, with a request body of
  up to **2 GiB**, passed on as it arrives; a model request is read whole, up to **32 MiB**, since the
  usage counting reads it. Either is read for a token grant to its last byte before the request is let
  complete. Anything the agent knows can go into a prompt. **This is the largest open path, and it
  is open on purpose**: closing it closes the task. Porelo records request metadata but raises no alert.

- **Every declared host is a second such channel.** Data fits in a URL to a forge the work clones from.

- **Which host stands behind a declared name.** The proxy sees the server name a task gives and never opens TLS, so on a
  front shared by many names a task can ask for another one inside. See
  [the decision](decisions.md#the-proxy-knows-the-server-name-a-task-gives-not-the-host-asked-for-inside).

See [the firewall](security.md) and [DNS](security.md) for how this is enforced.

### Web search runs at the provider

**An agent can search the web although the task's network is blocked.** Where the search is a tool of the model
provider, the agent only asks for it in its model request. The provider's servers do the searching and send back what
they found, over the one route every task has. No connection leaves the task for the pages, so nothing is refused, no
clearance prompt appears, and an `offline` project is no exception.

What that means for protection:

- **What the agent asks for gets out.** The words of a search go to the provider, and from there to whatever it searches
  with. They can carry anything the agent knows.
- **What it reads comes in.** Text from the open web reaches the agent, with any instructions hidden in it, though the
  project declares no host for it.
- **The block still holds for the task's own connections.** A program in the task, such as `curl`, does not reach a page
  the search found unless its host is declared.

Porelo has no setting for this and does not filter it. Some agents can switch their search off, and
[what each agent can and cannot do](agents.md#web-search) names the setting. That is a soft bound: the route to the
provider stays open, and a program in the task can ask the provider for a search itself.

## Hold: what a task has in its hands

| | Bound | What it is |
|---|---|---|
| The host vault share | Kept by the daemon in locked native memory and in the account's kernel keyring until lock, clear or reboot; never mounted into a task. Host helpers request temporary copies over the account's owner-only socket | control |
| The provider credential | Never in the container. The vault holds it; the task gets a phantom token, worthless anywhere else, that dies with the task | control |
| A signed-in forge credential lent to a task | Asked for by a run with `--credential NAME=ADAPTER@ADDRESS` alone. The task gets a token of its own; the broker sends only `GET` and `HEAD`, and no request with a header that overrides the method. It reads whatever the sign-in may read at the forge, not one ticket alone | control |
| Credential headers from the task | `authorization`, `private-token`, `proxy-authorization` and `x-api-key` are dropped before anything is forwarded | control |
| A credential in the provider's answer | The first 8 KB of every answer are examined for `access_token`, `refresh_token` and `id_token` as JSON fields, before any of it is handed over; the rest is examined as it streams, and an answer that carries one later is cut off there. An answer with no type passes only as JSON or as events whose every line is a field and whose every `data:` is JSON, and is withheld or cut off otherwise; a withheld answer is a `400` naming the provider's status, which a client does not retry, or a `502` when the provider itself answered `5xx` or `429` | control |
| A request for a token of its own | A `refresh_token` or `client_credentials` grant is refused, in the query and in the whole body decoded - gzip, deflate or zstd - and a body coded otherwise, coded twice, beyond the limit, unpacking to more than a thousand times what it carries, not decoding or with bytes after its last whole member is refused rather than forwarded unread, as is a request that repeats a header framing or coding its body | control |
| An MCP server outside of Porelo | Only where the project names it under `mcp_servers`, at its declared address alone, in a session this task opened. The key stays on the host. Each list of tools and each call is in the task's journal, without arguments or results. A task lists and uses only what its start was granted of the server and the project file still releases, and nothing without a grant; the server's request for sampling reaches it only where granted | control |
| A package repository's credential | Never in the container: the task's repository broker adds it on the host to each request, and the task reads the repository at an address of this host that holds a token of the task's own, `http://host.containers.internal:<port>/<token>/<name>/`. The token is worth nothing outside this account and after the task's end | control |
| A request to a package repository | `GET` and `HEAD` only, under the prefix `tool_repositories` declares: a path with a `.` or `..` segment, plain or encoded, a path parameter, an encoded slash, backslash or percent, or an empty segment is refused before the repository, except the one encoded slash in a scoped npm package's name, a whole segment `@scope%2fname` whose two parts hold only ASCII letters, digits, `-`, `_`, `.` and `~` and do not begin with a dot; a range is never asked for; a redirect is followed while it stays under the prefix, at most 5 times, and answered `502` otherwise; every request is logged without its headers | control |
| A package repository's answer | Text, and whatever is typed JSON, YAML or XML, is examined as it streams for the credential, as stored and Base64-encoded, plain, JSON-escaped or percent-encoded, and cut off before it; text the repository compresses, or sends in a charset other than UTF-8, US-ASCII or ISO-8859-1, is withheld. Only the headers a build tool reads come back. A binary answer, such as a jar, passes unread: the prefix the person declares is the bound | control |
| A key for the upstream | Never in the container, nor a socket that answers with it, in any class: the host lends it to the gate | control |
| A guarded task's builds on a host | When the host names them for the project, the host reads its own forge and hands only build verdicts and failed-job logs into `/porelo/files`. The forge credential stays on the host; this opens no task egress | control |
| A file the task's own porelo-mcp fetched | Comes in through `HandInFetched` on the task's own socket, for that task alone, one at a time and within `limits.hand_in`. It never replaces a file a person or Porelo handed in, and its record names the address it came from, unverified | control |
| The workspace's `.git/hooks` and `.git/config` | Stay inside the container, where no host-side `git` runs them | control |
| Additional TLS trust | Only the host authority explicitly placed in the account's owner-only `task-ca-certificates.pem` is copied into a task, read-only; the host clients' `ca-certificates.pem` stays on the host. The system store and Node gain that trust; egress rules still bound the destinations | control |
| A task trying waiting work | Started with `--no-agent` at another task's waiting push: the push's head read only, the project's egress and host services, the repository broker with its token, and no agent, provider credential or phantom token for one, MCP endpoint, credential or right; no agent can be started in it later ([details](commands-details.md#trying-waiting-work-without-an-agent)) | control |
| Files a task is given | Only for a task started with `--given`: at most 16 files, each at most 1048576 bytes of UTF-8 text under a name with no directory part, and all of them as JSON under 4194304 bytes, checked before anything is made. The host writes them owner-only, outside every other task mount, and mounts the files alone read only at `/run/porelo/given/`; a task's own MCP start offers none. Forgotten when the task is removed or a new task of its name is made | control |

Through a declared MCP `Arrivals` method, a task can read its own project's published arrival ledger.
The daemon checks and bounds the snapshot as described under [host arrivals](hosts.md#reading-a-repositorys-arrivals).
The restriction to the task's own project is a control.

## Spend: what a task can use up

**Not bounded: a credential that cannot be read can still be spent.** The phantom token can do
whatever the real credential can at the provider: use tokens, spend money. The only bound is the
account's own limit at the provider, which Porelo does not set.

### Usage observation

The broker records provider-reported token usage for generation paths ending in `/chat/completions`,
`/responses`, `/v1/messages`, `:generateContent` and `:streamGenerateContent`, and asks for the streamed
Chat Completions usage chunk. Counting endpoints and model listings are excluded. Its owner-only
`usage/<container>.jsonl` record survives removal with a new name and holds counts, model, agent,
provider, credential and tool names, reported cost and end states. It contains no prompt, answer
text, tool arguments, credential values or header values.

Missing counts stay unknown. Parsing is
bounded to 1 MiB per body or event and runs off the relay; a failed reading cannot stop an answer.
This is observation, with no ceiling on what a task can spend. See [credentials](credentials.md#what-usage-the-proxy-records).

### Resource limits

| | Bound | What it is |
|---|---|---|
| A task's CPU | **4 CPUs** by default, replaced by `limits.cpus` or removed by `none`; the quota throttles CPU time. `OMP_NUM_THREADS` hints the limit to `nproc`, rounded down to at least one unless the image or project sets it. Image builds pass the same hint as a build argument to their `RUN` steps; `getconf` and `sysconf` still read the host's cores | control |
| The recording of its terminal session | At most 8 files of 1 MiB in the host's runtime directory, kept by the task's root, which the agent cannot reach: the oldest goes each second once there are more, so a session holds 8 MiB and what it writes in that second | control |
| Its gate on the host | 4 requests at once, `503` beyond; a push spooled to disk, never held; the gate and its `git` in a scope of 1 GiB memory, 256 tasks and half the default CPU weight | control |

## Produce: what a task can leave behind

| | Bound | What it is |
|---|---|---|
| Work, in `guarded` | Leaves only when a person approves it at the gate; nothing the agent can reach calls approve. On the host's forge that approval opens or reuses a pull request as the task's account. An amendment replaces only the gate's recorded last push for that task, with a lease on the live head | control |
| Work, in `offline` | No Git forwarding: stays in the host's Git mirror until a person exports a bundle or fetches it; model calls still reach the model provider through the broker, and declared `egress.host_services` reach the host on TCP 443 | control |
| What the agent installed | Counted with `podman diff` before removal, and dies with the container | control |
| What it reached for | Journaled per task, and kept after the task | control |
| A declaration of how work ended over MCP | Only the task bound to that socket may declare DONE or BLOCKED, never a child or another project's task. The endpoint must allow `Done`; the daemon keeps its outcome, time and a reason of at most 1024 UTF-8 bytes, one line with no control characters, in its private durable record outside every task mount. BLOCKED requires a non-blank reason. The reason reaches the task's reader, never another agent's prompt; task endpoints without Logs or Tail receive no `ended` in List or Watch. A later start clears the declaration | control |
| A report a task hands back over MCP | Only the task bound to that socket, for itself, never a child or another task. The endpoint must allow `Report`, and the project file's `limits.reports`, 0 by default and at most 100, read at each call, is how many it may hand back. A kind is one line of 1 to 64 characters with no format character, passed on unread, and the text at most 65536 characters with no control characters but line breaks and no line separators or bidi controls. The daemon numbers them in the task's own sequence and keeps them owner-only with the task's work records, outside every task mount, also after the task is removed. They reach only the person's socket, through `Reports`, which no task endpoint carries, at most 1 MiB in one answer, oldest first; a task's row in List and Watch carries only the number of its last report, and task endpoints without Logs or Tail receive `reports: 0`, never another agent's prompt | control |
| The file a task hands back | Only for a task started with `--result`, and only the one file of that name in `/run/porelo/result/`: moved out of the agent's reach before it is looked at, never through a link, and kept only when it is a regular file of at most 1048576 bytes of UTF-8 text. The host keeps it, owner-only and outside every task mount, until the next start of the task's name, and answers it only over the person's socket | control |
| A file a person takes out of a task | Only the person asks for it, with `porelo task take-out` or over the person's socket, never a task or its agent: one plain file by its path, of at most `limits.take_out`, 64 MiB by default, counted as it comes. Porelo reminds the person each time that it comes from an agent, never opens or unpacks it, and writes down who took it. The command makes a new file that cannot be run and replaces none. What the file does once it is opened is not bounded | control |
| `gate protect`'s hook | Fires on a first, an ordinary and a force push. Four things go round it: `--no-verify`, a `core.hooksPath` pointing elsewhere, a fresh clone, and a client built on a git library | **accident-catcher** |
| `gate check`'s author test | The author can be spoofed | **accident-catcher** |

**Not bounded: the work itself.** A plausible but harmful change on the branch the task may write is
stopped by nothing above, only by a person reading the patch. Commit signing does not help: it proves
origin, not intent.

### Review order

**The review is ranked.** `porelo gate review` shows first what the task was asked, then every file
that is dangerous by kind, however small the change: CI definitions, build scripts, dependency
manifests and lockfiles, what runs on checkout, files made executable, symbolic links. Then everything
else; reformatting and generated files last. This is not detection; it only sets what a person reads
first.

**The easy way round the gate is a person** fetching the agent's branch and pushing it. Use
`porelo gate checkout` instead: it is the safe way and just as easy.

## When a clearance prompt appears

The agent tried to reach something the project did not declare. Nothing can tell you which of two
things that is:

- an ordinary missing declaration;

- an agent acting on instructions from something it read.

Allow it only if you expected that host. A prompt is asked once per destination and task, and the
answer, or the silence, is journaled. Silence refuses: a prompt nobody answers within 60 seconds is a Deny, and the
destination stays blocked for the run unless a person allows it later from the interface while the task runs.

A withdrawal of a live name grant also covers its subdomains, except one granted on its own, which stays granted
with its addresses. An Allow that a withdrawal of its name overtakes,
granted or answered by a person, applies nothing and is never journaled or replayed: the interface sees its question
end as `withdrawn`, an answer from a client is told it applied nothing and why, and the destination is asked about
again when it comes back. A resumed task opens an address that followed a grant again only while a grant still
covers its name; a person's own Allow comes back as it was given. A later widening of the same name supersedes the
withdrawal.

### Host and link-local addresses

**This host, as the task reaches it, is never asked about**, nor is any other IPv4 link-local address, such as a
cloud's metadata service. The firewall opens only the ports of the task's gate, credential broker, package repository
broker, resolver, proxy and container server and, for a declared host service, TCP 443 there;
an Allow would open every other port the host listens on. A connection to one of them is a line in `events.jsonl`
and a Deny in the journal by `host`, and no answer from an interface allows it.
