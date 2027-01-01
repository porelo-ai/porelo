# Credentials in detail

The host vault serves these credentials:

- **Provider:** the model API an agent talks to.
- **Upstream:** the git remote work is pushed to, reached with an SSH key or token.
- **Additional services:** destinations declared by a project or task.

The real credentials stay on the host. No credential value crosses the daemon's socket.
For commands and examples, see [Credentials](credentials.md).

## What a container gets instead

![the container holds a phantom token and presents it to a proxy on a port of the host held for the task; the proxy reads the real credential from the vault, drops every credential header the agent sent, adds the real one and reissues the request over TLS; a dashed path shows a direct attempt denied by the ruleset](images/auth-broker.svg)

- The agent gets a **phantom token**: random, scoped to its one task, and accepted for a bounded time
  (`--token-hours`, eight by default). It presents that to a proxy on this host, at
  `http://host.containers.internal:<port>`, an address of the task's own.
- Per request, the proxy reads the real credential, drops every credential header the agent sent
  (`authorization`, `x-api-key`, `private-token`, `proxy-authorization`), adds the right one, and sends the
  request upstream over TLS. A leaked phantom token stops working when the task ends.
- The task's `traceparent`, `tracestate` and `baggage` are dropped as well, whether telemetry is on or off, on every
  route: a model provider, a forge, an MCP server and a package repository. With telemetry on, the request carries the
  gateway's own `traceparent` instead.
- The proxy also finds the token in the header the provider or destination declares (`auth_header`), so a key
  the service wants in a header of its own, such as `x-goog-api-key`, is recognized as this task's rather
  than refused.

- **A port of this host's loopback, held for the task.** The proxy looks up which account each connection comes from
  and closes another account's before it reads a byte; the task's firewall opens this port to this task alone. The
  phantom token is asked for on every request. [Who may stand in for it](security.md#who-may-stand-in-for-porelos-sockets)
  says what remains.
- **64 requests at once.** The next one waits until one of them has ended, so a task that fills them holds up itself
  and no other.
- **The address and the token stay the same for the container's life.** A task brought back finds its proxy on the port
  it had and with the token it holds. Where another program or another running task has the port, the task is not
  brought back and the port is named. A token file that is missing is put back from the vault; one the vault does not
  keep is named, and the task is not brought back.
- **The provider's host stays reachable.** Agents ask whether it is up. One with a compiled-in base URL ignores the
  address and sends the phantom token straight to the provider, where it is worth nothing.
- **An API key and a subscription token are not interchangeable.** They go in different headers.
  Sending one as the other fails like a wrong key. Each provider declares this once in
  the provider's file (`auth_header`, `auth_prefix`, with an `oauth:` entry beside `_default:`).

- A key for git is never in a container either, nor a socket that answers with it, in any security class.
- The host lends it to the gate, which fetches from the upstream and, for an `online` task, passes the task's
  own branch on; a `guarded` task's work goes on only when a person approves it. `porelo vault agent --for URL`
  runs an ssh-agent that signs with the one key git needs for that repository, for the command it serves.
- There is no `vault keygen`: `vault agent --ephemeral` makes a throwaway key for one run, and a durable key
  is made elsewhere and declared with `porelo credentials declare --kind ssh-key`.

### What the proxy withholds

- The proxy scans every provider answer for the JSON members `access_token`, `refresh_token` and `id_token`,
  spelled plainly or with `\uXXXX` escapes, split across reads, or with any amount of whitespace before the
  colon.
- The first 8 KB are held until they are examined, and an answer carrying one there is withheld; the rest is
  examined as it streams, and an answer carrying one later is cut off at that point, so the agent sees a
  truncated answer and never the credential.
- A withheld answer reaches the agent as `400`, naming the provider's status, because the same request is
  withheld again and a client retries a `5xx` or a `403`; when the provider itself answered `5xx` or `429`,
  it stays `502`, so the client backs off as from any outage.

- **What it refuses to guess about, it refuses.** An answer in any content coding but `identity`,
  or of a media type other than `application/json` or `text/event-stream`, is withheld.
- **Missing media type.** An answer that
  declares no type passes only in the framing a typed one has: JSON, or server-sent events in which every
  line is empty, a comment or a field and every `data:` value is JSON.
- **Line validation.** Its opening says nothing about the
  rest, so a line that is none of these cuts it off, as does a comment or a field other than `data:` that
  names one of the three in any spelling: a form value, a YAML or INI key never reaches the JSON scan. Such a
  line is held until it is judged, so nothing of it reaches the agent first. The
  proxy asks the provider for `identity` itself, replacing the agent's `Accept-Encoding`.
- **The accepted gap:** this is filtering on known field names. A provider that names its credential
  differently is not covered. A full parser per response format risks misframing an ordinary answer and breaking every task. The decision holds only while the three names and
  two media types are kept in line with what the supported providers emit.

### What usage the proxy records

- For the requests the task's agent declares, the broker appends one owner-only JSON line to
  `$XDG_STATE_HOME/porelo/usage/<container>.jsonl`. It holds the UTC time, agent, provider and credential
  names, the format's name as the agent's adapter gives it, requested and answering model names, token counts, tool names and call counts, reported cost
  in the provider's unit, finish reason, HTTP status and whether the answer completed, was aborted or failed.
  An aborted stream names which end closed it and keeps counts already reported.
- The record contains no prompt, answer text, tool arguments, credential values or header values. Removing a
  task renames its usage record; it survives the task, and a reused task name starts fresh.

#### Requests counted

Porelo reads no provider's format. The task's agent declares in its definition (`usage:`) the path suffixes
of the requests the broker observes, and its adapter reads each observed answer through its optional
function `read-usage`. A POST to a path no declared suffix ends, a counting or listing call among them,
produces no usage record, and an agent that declares none has no request observed. WebSocket answers are
not observed. An adapter that is absent, does not serve `read-usage`, answers too late or answers out of
its shape leaves that answer's usage unknown, with one warning line naming the adapter; the relay is never
touched.

#### Counts and cost

- The adapter answers the counts in Porelo's own record: input not read from a cache, cache read, cache
  write, output and reasoning, each `null` when the answer does not carry it or the reader cannot trust it,
  and the kinds the format carries (`reported`). A kind a format never reports is unknown, never missing; a
  kind it reports that an answer left out is missing, and the sums say how many requests missed it.
- The adapter also answers the model asked and answered, the tool names with their call counts, a reported
  cost by its name as decimal text, the finish reason, whether the format's own end mark was seen and
  whether the answer holds an error. Porelo adds the time, agent, provider, credential, the status, who
  closed an answer that was cut and the scrub of a credential echoed in a name.
- The count stays measured on the wire: the broker frames the answer (a stream's event blocks, or the whole
  body) and hands the adapter the request's path and query, its body as sent upstream and those blocks.

#### Stream usage requests

- The agent's definition may declare rewrites (`usage.rewrite`): for a path suffix, optionally only when the
  body says `"stream": true`, JSON members to set by dot-separated key path. The broker sets them in a POST
  request's JSON object body before it goes upstream, creating a missing object on the path, even when the agent
  set a member differently; a request that already holds every value goes as it came, and so does one whose body
  is no JSON object, is over the bound or crosses a value that is no object. Other members survive. A changed
  compressed request is sent as plain JSON with its length recalculated. A request left as it came is read for
  the adapter up to 1 MiB; one that may be rewritten, up to the broker's request bound.

#### Observation limits

- Usage observation never waits for a full answer or event before relaying bytes. Parsing runs outside the
  relay through a bounded queue; each JSON body or SSE event is limited to 1 MiB and a stream's events to 16 MiB
  in all, counted in bytes. A call to the adapter carries at most 3.75 MiB encoded, the interface's message limit
  less a margin: past it the request goes as an empty string, and events that pass it alone call nothing. An
  oversized or lost reading calls nothing, a failed call of the adapter is bounded by its call limit and is followed
  by one over a new connection, and either records unknown counts. A malformed or oversized reading, or an observer that falls behind, records unknown counts and
  leaves the relay alone. A record that cannot be written does not fail the request.
- The credential scan and its refusals still apply. These counts do not enforce a token or spending ceiling.

## Model providers

A **provider** is who serves the models: where it is and how to speak to it. It is a data file, not a
program, found by scanning two directories, the first winning for a name both declare:

```
$XDG_DATA_HOME/porelo/providers/<name>.yaml     your own, and it wins
/usr/share/porelo/providers/<name>.yaml         what a package installed
```

```yaml
name: openrouter
label: OpenRouter
upstream: https://openrouter.ai
dialects:                  # the wire formats it serves, and the path each is under
  openai: "/api/v1"
  anthropic-messages: "/api"
auth_header:
  _default: Authorization  # an 'oauth:' entry beside it for a subscription token
auth_prefix:
  _default: "Bearer "
token_env:
  _default: OPENROUTER_API_KEY   # the variable a task's stand-in token is given in
```

An agent says which dialect it speaks, and an agent and a provider fit when the provider serves that
dialect; nothing pairs them by name. So adding a provider needs no change to Porelo and no rebuild of any
agent, and an agent can drive a provider nobody wrote down for it. `porelo agents --verbose` shows the
pairs, with each agent's default, and `porelo task start --provider <name>` chooses one for a run.

- An agent that knows providers itself speaks `native`, the first dialect the provider lists. It is told only
  the provider's name and the broker's address, so it can drive only a provider it recognizes by that name.
- Its definition lists them under `provider.knows`, and it is paired with those alone: a start with any other
  provider is refused before anything is made, naming the agent, the provider and the providers it knows. A
  `native` agent whose definition lists none is paired with every provider.

**The vault is keyed by provider**, not by agent: one entry under `anthropic` serves every agent that
reaches Anthropic. An entry stored under the agent's own name answers no provider's need and is never looked
for there; `porelo vault put <provider>` stores it where it belongs.

**A provider's credential is a record found by what a call needs.** A provider is an instance, the provider at
its upstream, and its file plays the adapter for the service `model` and its function `call`. A key
(`api-key`), a subscription's sign-in that is renewed (`oauth`) and a subscription's token that is not
(`access-token`) of one provider are records of three kinds, kept side by side, and a call is answered by the
kind its start settled. A start that names a kind (`--credential-type`) takes it; one record of the provider
answers a start that names none, and two kinds with no `--credential-type` are refused naming both. A record's renewal client (the
token address and the client id) lies in its `parameters`, the refresh token and the client secret are named
parts of its secret, and a call's fields, such as an account id sent as a header, are `carried` values. A
renewal rewrites the secret's parts in the vault and then `expires` in the record, under the records' lock; the binding
leaves `expires` out, so it holds, while a changed renewal client withholds the secret.

**Every writer stores through that record, and every reader finds it by need.** `vault put`, `vault login`,
`vault import` and `vault authorize` of a provider's name keep a record of the kind they were given (`authorize`
keeps a grant that never ends as an `access-token` and a renewable one as an `oauth` sign-in whose renewal client
is the one it was granted to); a second kind of the same provider is a second record, never a replacement.
`vault remove <provider>` forgets all of its records and the secrets they bind. A task's start, the broker
(`vault serve --credential`), `agents` and `providers` read the record the start's kind settles, a `--credential-type`
on the start naming it; a provider with two kinds and no kind named is refused at the start, naming both and the
`vault put <provider> --type <kind>` that keeps one. Every broker renews a record under the records' lock in one vault
update, so whichever broker comes first buys the new token and the rotated refresh token and the others take what it
wrote. An API key carried to another host by name travels as the record's secret and settings; a sign-in is not carried, and
the kind is not yet a parameter of the carry, so a provider that holds two kinds is not carried. The listings (`providers`, `agents`)
show one kind of a provider, the first in the order `oauth`, `access-token`, `api-key`.

### The providers installed with the agent side

Porelo ships no provider file: they ship with the agent side, in the package `porelo-providers`, which Porelo's
packages depend on, and are installed into the directory above. Each is reached through the broker, with the credential on the host and a stand-in token in the task;
`porelo task status` names the provider a task was brokered to.

| Provider | Upstream | Reached by | Credential |
|---|---|---|---|
| `anthropic` | `https://api.anthropic.com` | its own agent, and any agent speaking `anthropic-messages` | an API key, sent as `x-api-key`, or a subscription token, sent as `Authorization: Bearer`; stored with `porelo vault put anthropic` or `vault login`, a key also with `vault import` |
| `openai` | `https://api.openai.com` | its own agent, and any agent speaking `openai`, served under `/v1` | an API key, sent as `Authorization: Bearer`; stored with `porelo vault put openai`. A ChatGPT sign-in is refused before the start: it belongs to `chatgpt` |
| `chatgpt` | `https://chatgpt.com`, the subscription's own backend | any agent speaking `openai`, served under `/backend-api/codex` | a ChatGPT sign-in, stored with `porelo vault login`, sent as `Authorization: Bearer` with its account as `ChatGPT-Account-Id`, and renewed on the host. An API key is refused before the start: it belongs to `openai`. An accepted risk, see [the decision](decisions.md#a-subscriptions-own-backend-is-served-as-a-provider) |
| `google` | `https://generativelanguage.googleapis.com` | its own agent, and any agent speaking `google-generative-ai`, served under `/v1beta` | an API key, sent as `x-goog-api-key`; stored with `porelo vault put google`. A Google sign-in is refused before the start: it belongs to `google-sign-in` |
| `google-sign-in` | `https://daily-cloudcode-pa.googleapis.com`, the sign-in's own backend | any agent speaking `cloud-code` | a Google sign-in, stored with `porelo vault login`, sent as `Authorization: Bearer`, and renewed on the host with the client's own secret, kept hidden in the vault. Its CLI holds several OAuth clients, so right after the sign-in the host asks the service with each id and secret once and keeps the pair it answers. An API key is refused before the start: it belongs to `google`. An accepted risk, see [the decision](decisions.md#a-google-sign-in-is-served-from-the-sign-ins-own-backend) |
| `openrouter` | `https://openrouter.ai` | any agent speaking `openai`, served under `/api/v1`, or `anthropic-messages`, served under `/api` | an API key, sent as `Authorization: Bearer`; stored with `porelo vault put openrouter` |
| `github-copilot` | `https://api.githubcopilot.com`, every path at its root | any agent speaking `openai` | a GitHub token granted once through the device flow, sent as `Authorization: Bearer`; see [a subscription granted once](#a-subscription-granted-once-github-copilot) |

- **A provider may want more than the token on each request.** `credential_headers` names a header and the setting
  of the stored sign-in its value comes from (`ChatGPT-Account-Id: account_id`). A sign-in keeps that setting when it
  is stored, the broker sets the header and drops the container's own value of it, and a sign-in without it is
  refused before the start.
- **A provider may say where it lists its models.** `models` names the `path` on its upstream and the `format` of
  the answer, `last-id-pages` (paged by `has_more` and `last_id`, as `anthropic` answers) or `data` (one `data` list
  with each model's `name` and `reasoning.supported_efforts`, as `openai` and `openrouter` answer), and the `headers`
  sent beside the credential, by its kind as `auth_header` is. The daemon's `Models` asks it there with the vault's
  credential. With `agent`, it uses that agent's declared list for this provider where the provider gives no list
  or its ask fails, including with a shut vault; a provider list wins.
- **Manual model names.** Without either list, a window takes the model
  as text when `from` is `none`; a failed ask stays `ModelsFailed`. See [providers](commands.md#providers).
- **OpenRouter's path depends on the dialect.** A base URL that misses it answers "model not found"
  rather than 404, which reads as a bad model name.
- **Google's terms call it a breach to reach Antigravity with its own sign-in through third-party software**, and
  say such use may suspend the account. Porelo runs Antigravity CLI unchanged and only keeps its token out of the
  container; whether that is such use is the person's to judge before signing in. A Gemini API key is not covered
  by that clause.

## Getting a credential in

![three ways a credential reaches the vault: an operator types an API key on standard input, vault login runs an agent's own login in a throwaway container and stores the sign-in it makes, and an operator stores an ssh key seed the same way](images/auth-entry.svg)

### Opening the vault

All of these happen on the host. When a passphrase vault is shut, Porelo asks for its passphrase at the terminal and
carries on; a script, which has no terminal, runs `porelo vault unlock` first. A host vault never asks for a
passphrase: commands name `porelo host unlock <host>` as the action that needs the person's key.

### Passphrase input over SSH

**For automation only, a program on another machine** that holds the passphrase in its own memory hands it over on
standard input. An interface never feeds it from a form of its own: a person types the passphrase at a terminal, `ssh -t
HOST porelo vault unlock`. The program runs `ssh HOST porelo vault unlock --passphrase-stdin`, with the passphrase
written as one line into the ssh channel, and `porelo vault init --passphrase-stdin` for a new vault.

Nothing on either
side holds it in a file, and it is in no process's arguments. `--passphrase-command` cannot serve there, since its
command reads a pipe of Porelo's own, not the ssh channel. `--passphrase-stdin` is the only source when given, takes one
line of at most 1024 bytes, and is refused at a terminal, where the passphrase would echo.

### Host share storage

- **A host vault with only SSH share slots** is made with `porelo vault init --share-stdin` and opened with
  `porelo vault unlock --share-stdin`. A caller supplies exactly 32 binary bytes followed by end of input; no
  newline, text encoding or base64 is added. Both commands refuse a terminal and any passphrase source beside
  the share. The share is supplied from outside Porelo; these two commands neither contact an SSH agent nor
  derive it.
- The daemon verifies the entire vault before retaining the share. It keeps it in native memory protected by
  `mlock` and, on Linux, `MADV_DONTDUMP`, and erases that allocation before releasing it. There is no lifetime
  option for a host share: omit `--for`.
- The daemon also keeps the share in the account's kernel keyring, under a name of its own, with the vault's
  resolved path and the opening slot's digest. At its start it takes the share back through the checks of an
  unlock; one that no longer fits the vault is erased. So a restart, an update or a crash of `porelod` leaves the
  vault open, until lock, clear or reboot, or until the account's last session ends where lingering is off.
  Stopping `porelod` does not shut the vault; `porelo vault lock` does.
- An orderly end of the daemon erases its own copy alone. A lock, a clear, a replaced vault, a rekey and a refused
  unlock erase both copies. When the keyring does not say whether the share is gone, the command fails.
- Where the kernel refuses the keyring, the share is in the daemon's memory alone, and the unlock says that a
  restart of `porelod` will shut the vault.
- The daemon must be running; failure to reach it or to protect the allocation is an error, and nothing falls
  back to a file. The daemon owns the vault it was configured with; a command naming
  another `PORELO_VAULT` cannot open or release that owner's share. Requests compare resolved vault paths.
- The held share also records the opening slot's wrapped-key digest, so a replacement vault at the same path
  is locked, releases the old share and invalidates cached entries as soon as it is noticed. Moving the
  original file back cannot reopen it. A failed unlock also releases any previously held share. A lock or
  forget that arrives during verification prevents that unlock from keeping a share afterwards.

### Socket identity checks

- Every process of the account can read the held share, locally and over SSH, including through
  `porelo daemon connect`, just as it can ask the local agent for a signature. Agent confirmation with
  `ssh-add -c` is the person's way to narrow that access. All daemon methods require the connection's
  `SO_PEERCRED` uid to match the daemon's uid; its socket is bound inside a directory with mode `0700`.
- The connecting command checks the server's kernel uid before sending a share. Socket directory ownership is
  checked numerically without following a symlink, and a symlinked parent is refused. Not held by a test, as
  each needs a root-owned directory, a second account or a race: the allowance for root's group, a link of
  another account, and a directory swapped for a link while it is judged.

### Locking, forgetting, and clearing

- The daemon's background watches use its owner directly. Lock, forget and clear drop its decrypted
  conversation cache immediately. Clearing asks the owner to forget before deleting the encrypted vault, and
  refuses if that request fails. Lock still attempts to erase the local keyring's passphrase, device share and
  host share when the daemon does not answer, then reports the failure with a nonzero exit status.
- Local keyring erasure precedes the owner request; that request times out after five seconds. Lock and clear
  forget by vault location even when the file is missing, moved or replaced. Replacing a held share closes
  the previous locked allocation before allocating the next one. An absent socket is reported explicitly.
- Lock and clear treat an unreachable owner as holding nothing only when the process inventory establishes
  that no porelod is running for this uid; otherwise they refuse and name the expected socket path. Lock
  never reads the encrypted file after forgetting.

### Unlocking a host from a client

- On the person's machine, `porelo host unlock example.org --host-key SHA256:... --login alice` derives this
  share using the local agent at `SSH_AUTH_SOCK`. Supply the host's verified Ed25519 fingerprint in place of
  `SHA256:...`. With several Ed25519 identities, select the person's key with `--key SHA256:...`. Porelo
  verifies the offered host key against that fingerprint and pins it for a fresh SSH connection. The host
  name or IPv4 address, fingerprint and login are explicit inputs; a host card is not read.
- A changed host key or login derives another share.

- The agent signs `host=<fingerprint> account=<login>` in the `porelo-vault` namespace; HKDF-SHA256 derives
  the 32-byte share from that SSHSIG blob; [How a host share is derived](#how-a-host-share-is-derived) writes
  the rule out with a test vector. Only the share travels over SSH's standard input, with no terminal or
  agent forwarding; the signature stays local. The remote command is `porelo` by default;
  `--remote-porelo <path>` selects an account installation.
- The remote unlock answers exit 66 with `{"vault":"absent"}` when there is no vault, so `host unlock` sends
  the share to `vault init --share-stdin` instead. An existing vault takes `vault unlock --share-stdin`.
  Neither share nor signature appears in the command line.

### Changing a host key

- A host vault keeps only `ssh-agent` slots. Device enrollment is refused. With the old key still available,
  run `porelo host unlock HOST --host-key SHA256:... --login ACCOUNT --key NEW_FP --previous-key OLD_FP`. It
  derives both shares locally and sends the old 32 bytes followed by the new 32 bytes, with nothing else, to
  `porelo vault rekey --share-stdin --json`. The host verifies the old share, wraps the opening key with the
  new share before replacing the previous slot, and keeps every entry.
- The replacement is atomic; the daemon then holds the new share. A previous key that does not open the vault
  exits 77 without changing the file, even with `--yes` on the person's command. Revocation never removes the
  last SSH share slot.

### Temporary share copies

- The daemon's long-lived share is locked; temporary copies used by SSH, the daemon's calls and Java cryptography are
  not. Porelo clears the share and signature arrays it explicitly manages after use, including agent reply
  frames and parsed signature copies. Bouncy Castle's HKDF parameters and signing and verification state can
  retain library-owned copies. Armored signatures and their parsing use immutable Java strings.
- In particular, base64 shares in a call's JSON require immutable Java strings that cannot be zeroed; these
  copies can outlive lock. The locked allocation is not a claim that every transient copy is protected or
  erased. Host helpers ask the owner again when opening the vault; renewal keeps no independent share. Lock
  prevents later renewals, while a running broker can use the credential it already read until it ends.

### Host vault status and reset

- A share that opens no slot in a host vault exits 77; with `--json`, unlock prints `{"vault":"other-key"}`.
  A vault containing passphrase or other slots, including device-only and mixed vaults, exits 65 with
  `{"vault":"not-a-host-vault"}` and a diagnostic naming those slots. It is never reset by `host unlock`,
  with or without `--yes`. An unreadable or malformed file, or content that fails authentication after a slot
  opens, exits 70 instead.
- A damaged wrapped key can be indistinguishable from another share, so exit 77 alone never authorizes
  clearing a vault. `host unlock` asks for a yes on the terminal before clearing and recreating it with the
  new key. Scripts must explicitly pass `--yes`; without consent it leaves the vault intact and exits 77.
  After a reset every sign-in must be made once more. `vault unlock` itself removes nothing. Successful JSON
  unlock prints `{"vault":"open"}`.
- Share initialization also supports `--json` and answers `{"vault":"open"}` after the owner has accepted it.
  The person's command accepts only one JSON status line whose exit agrees: `open` /0, `absent` /66,
  `other-key` /77 or `not-a-host-vault` /65. Unexpected stdout or an inconsistent exit answers 70, displays
  the remote stderr with control characters removed, and sends no more shares or commands. Without local
  `--json`, it prints words.
- Before recreating a vault, it also verifies the remote clear command's JSON result and successful exit. An
  SSH share cannot open a mixed vault through the device-share API or enter the device keyring.

### Kernel keyring access

**Where the kernel refuses the keyring**, as a container's default seccomp profile does, a passphrase cannot be cached:
a passphrase vault command asks for it, and `porelo doctor` says the kernel refuses it rather than that a package is
missing. Porelo asks the kernel once per command, for a key nobody made, so it knows before it tries to store one.

### Entry commands

| Command | What it does |
|---|---|
| `porelo vault put <name>` | stores a value you type or pipe in, such as an API key or an ssh key |
| `porelo vault import` | copies the API key an agent already installed on this machine holds |
| `porelo vault login` | runs the agent's own login and stores what it produces |
| `porelo vault authorize <name>` | runs a grant Porelo asks for itself: a device code, or a redirect to a loopback port |

### Pasted and file input

- **`vault put` never takes the value as an argument**, because an argument list is world-readable. At a
  terminal it asks without echoing, so a pasted key does not land in the scrollback: echo stays off from the
  prompt to the key's `-----END` line, and comes back after it, on a refusal and on Ctrl-C too.
- A paste that stops short leaves the prompt waiting, since the terminal is still open; Ctrl-D then refuses
  it as incomplete, with nothing stored, and Ctrl-C quits. The prompt says so. A piped value is read from
  standard input. An ssh key goes in as the file you were given (`porelo vault put github-work <
  <your-key-file>`); the vault converts it to the 32-byte signing seed.
- A key with a passphrase, or of an algorithm Porelo does not sign with, is refused by name. `--from-file`
  reads a value as standard input would: stripped, so the newline an editor ends a file with is not part of
  it, and a private key whole.
- A value the entry already holds, with the same kind and settings, is not written again: `vault put` says
  `unchanged NAME` and exits 0, and `--json` answers `{"name", "stored"}` for a program.

### Entry usage reports

**Every command that stores an entry says what reads it**: `vault put`, `vault import`, `vault login`,
`vault authorize` and `host stop-secrets` answer `used for` and the declarations and
projects that ask for the entry, the credential that reads a project's builds or its `credentials:` among them. A name
nothing asks for yet is `unused`, with what may ask for it; an agent's name stored where a provider's belongs is a
warning, since no task finds it there.

### Importing API keys

- **`vault import`** saves retyping, and with it the commonest mistake, storing the guide's placeholder
  instead of the key. An agent can hold keys for several providers: `--provider NAME` imports that one
  and stores it under that name, and an answer for another provider, or an agent that cannot say which it
  answered, stores nothing.
- **A sign-in that ends is never copied**, of whatever kind it is but `api-key`: nothing is stored, the exit code is
  69, and the one line says how to sign in for Porelo - `vault authorize` where the provider grants one, else
  `vault login` of the agent, else of an installed agent whose default provider it is, else that no installed agent
  signs in to it. See [the decision](decisions.md#a-subscription-sign-in-is-never-copied). A sign-in copied before
  stays in the vault until it ends or is removed.
- Without `--provider`, the first credential the agent can hand over is taken, and a key is stored under the provider it names, or else under
  the agent's default.

### Login container and cancellation

- **`vault login`** is for a machine where the agent was never installed by hand. It runs the login in a
  throwaway container from the task image, which has none of a task's hooks and ordinary network access for
  the seconds the login takes.
- An agent whose own program holds an API key here is not signed in: the login names `vault import`, and `--force`
  goes on. A subscription sign-in that program holds does not stop the login. The provider may end it for the new
  one, which the login says at its terminal, a window's included.
- What the login writes is copied out, stored in the vault and the copy deleted at once; for that moment it
  lies in plaintext on the way, in memory: the agent's config directory is a `tmpfs` of the login container,
  and the copy lies under `$XDG_RUNTIME_DIR/porelo/login`. Swap can still reach both, so only an encrypted
  swap, or none, keeps it off every disk, an accepted risk ([the
  decision](decisions.md#a-sign-in-passes-through-plaintext-on-its-way-to-the-vault)).
- Where podman cannot copy out of the running container, as under gVisor, the image's own `tar` reads the files inside
  it as the agent, and Porelo unpacks what it sends. It takes files and folders alone: a link, a device, a path that
  leads out, or more than 64 MiB, 10,000 entries, 32 levels or 60 seconds is not taken. An
  archive that is refused, or an image without `tar`, ends the sign-in, which says so; what is only not there yet is
  looked for again. Each look has an empty folder of its own, which is removed after it.
- Ctrl-], Porelo's own detach key, ends the login from its terminal whatever the agent's login screen does
  with Ctrl-C: its container is removed, nothing it wrote is stored, and `vault login` says `cancelled` and
  exits 130. Press it once: two presses that the connection hands over together reach the login instead, and
  a further single press then ends it.

### Remote login flows

- Over SSH, the agent's declared sign-in flow determines what happens. For `paste-code`, open the sign-in
  page in your browser and paste the returned code into the terminal. For `device-code`, open the page and
  authorize the device code shown in the terminal.
- A `loopback` flow needs a browser redirect to the account's machine; with `SSH_CONNECTION` set, Porelo
  refuses it naming the agent, before asking the vault, building an image or starting a container. Sign in at
  that machine itself. An adapter that declares no flow can sign in over SSH too.
- Porelo leaves `BROWSER` unset; its browser shim prints the URL for you to open. `porelo agents --json`
  reports each agent's `flow` as `paste-code`, `device-code`, `loopback` or `""` when undeclared, so an
  interface can show the hint before the sign-in starts.

### Concurrent logins

- **One sign-in per agent runs on a machine.** A login holds `logins/<agent>.lock` under Porelo's state
  directory from before its sweep to its end, and names its container beside it. A second `vault login` of
  that agent, at a terminal or from a window, starts nothing: it says that one runs, and a window is given
  its container to attach to.
- A login container carries its agent in the `porelo.login.agent` label, and the sweep before a login removes
  only one whose agent's lock is free, one of its own agent, or one with no label; another agent's running
  login is kept.

### Storing a completed login

- **The vault is opened once, before the login runs**, and what opened it stores the credential, so a
  `vault lock` while somebody signs in does not drop it. A passphrase typed for it at a terminal opens the
  vault as `vault unlock` does, until the machine restarts, so the daemon and a window waiting on the sign-in
  read the agent signed in (the operator's decision).
- A host vault opened by a kept share asks for the share again when it stores; locked meanwhile, the sign-in
  ends `VAULT_LOCKED`, saying the vault was locked during the sign-in: unlock it and sign in again. It is
  stored under the provider the agent's own extractor names for the sign-in, else the agent's default; a
  sign-in for a provider this machine cannot keep it under stores nothing and says so.
- Storing it closes an open question to authorize that credential.

### Sign-in from an interface

- **From a window, the login runs detached** through the daemon: `AgentSignInStart` runs the agent's login in
  the foreground of the container's terminal, under a holding process that keeps the container a moment after
  the login ends, until what it wrote has been collected, and offers no shell; it answers the command that
  attaches to it.
- The container is removed once the login's sign-in is collected, when its terminal is closed, or after 30
  minutes when nobody finished it. A terminal counts as closed once an attached one has been gone for two
  seconds, so one made anew keeps the login; a login that had written its sign-in by then stores it, any other
  stores nothing and ends `CANCELLED`. A login nobody attached to yet waits for its 30 minutes. It is no
  task: `List`, `Watch` and `Screen` never see it.
- `AgentSignInWait` returns when the agent's sign-in ends, from a window or a terminal, at most after 30
  minutes, and says whether the vault holds the credential then, never judging by how the login exited;
  `AgentSignIns` gives each agent's state.
- A batch start asks `AgentSignIns` once and signs in each missing agent in turn before it starts its tasks.
  Neither starting nor waiting on a sign-in is offered to a task over MCP.

### Waiting for sign-in at start

- `Start(waitForSignIn: true)` can wait for its selected agent's running sign-in when that agent's model
  credential is missing. The wait has its own 30-minute limit, independent of the run's `minutes`. Afterwards
  the vault is re-checked for exactly the credential the start needs for its selected provider.
- A sign-in that stored for another provider, or stored nothing, leaves `SignInNeeded(agent, running)`;
  without the wait, the same error answers at once, naming a running sign-in when there is one. A locked
  vault answers `VaultLocked`. Other missing credentials (forge, builds or another OAuth grant) never cause
  this wait.
- **A sign-in that has passed its recorded end and that Porelo cannot renew is treated as a missing one**, so
  the start waits for a running sign-in or answers `SignInNeeded`, and goes on once a new one is stored. A
  terminal is told when it ended and which command signs in; for a key with a recorded end, which command
  stores a new one. A sign-in Porelo can renew refuses nothing: the broker renews it at the first request. One
  the provider took back before its recorded end is found only by the first model request.
- **A start that runs the agent again in a task that is up asks the same of the credential that serves the
  task**, and of no other credential of its project. A refusal leaves the container, its helpers and what the
  last run left as they are, and names how to renew the kind of credential the task uses. Going into the task,
  and a message that wakes its agent, are never refused for it.
- These refusals precede hook repair, credential extraction, upstream probes, token purchases and container
  creation, on a new start and a resume alike. `waitForSignIn` is not offered to a task through MCP; a task's
  start never waits for a person's sign-in.

### A subscription granted once: GitHub Copilot

Copilot is reached with a GitHub token a person grants once, through GitHub's device flow. One command makes
the entry and starts the flow:

```
porelo vault authorize github-copilot
porelo task start --provider github-copilot --model <a model the agent lists for Copilot> ...
```

- **Whose app is granted.** GitHub's device flow needs an OAuth app's client id. Porelo ships none of its own: it
  grants the app the agent itself signs in with, as declared in the agent's definition (`login.grants`), and
  says whose it is. Several installed agents sign in to Copilot? `--agent` picks one. The provider's URLs and
  scope come from that provider's file.
- **Another app.** `porelo vault put github-copilot --type oauth-device --setting client_id=<id> ...` stores your
  own; asked for its client secret, press Enter for a public client. `vault authorize` then uses that entry.

- The token never expires and has nothing to renew it. The task gets a stand-in of its own in
  `COPILOT_GITHUB_TOKEN`.
- **Nothing here can revoke it.** Revoke it on GitHub under Settings → Applications → Authorized
  OAuth Apps. `vault remove` says so, and forgets it only with `--without-revoking`.
- The model must be one the agent lists for Copilot; otherwise Copilot answers `400`.
- The broker attaches the token to `api.githubcopilot.com` as it is; no exchange for a short-lived
  token happens through the task, so the task needs no route to `api.github.com`.

### A service that publishes its own endpoints

A service that publishes OAuth metadata, as an MCP server does, can be named by its address alone:

```
porelo vault put forge --type oauth-device --setting resource_url=https://mcp.example.com/mcp \
    --setting scopes="repo offline_access"
porelo vault authorize forge
```

- **The endpoints come from the service.** `vault authorize` reads the resource's
  `/.well-known/oauth-protected-resource` document (RFC 9728) for its authorization server, then that server's
  `/.well-known/oauth-authorization-server` document (RFC 8414) for the device, authorization, token, revocation
  and registration endpoints. A document that names another resource or another issuer is refused, and so is an
  endpoint that is not https (plain http only on this machine's loopback).
- **The client is registered once, on the host.** Where the entry has no `client_id` and the server offers
  dynamic client registration (RFC 7591), Porelo registers a public client named `Porelo` for the entry's flow.
  The client id, the endpoints and a client secret if the server issued one are written into the entry, so every
  later `authorize`, the broker and every task use them as they are, and nothing is registered again. A service
  without registration needs a `client_id` you registered there yourself.
- **The grant is kept hidden and spent on the host.** `vault authorize` stores the refresh token as `grant/<name>`
  with who granted it and when (never the token); the broker buys each access
  token per task in memory and writes a rotated refresh token back to the vault, or attaches an access token that
  has no expiry and no refresh token as it is (one that expires without a refresh token is refused). Whom a task
  acted as is recorded in `task status` and in `$XDG_STATE_HOME/porelo/grants.log`, which outlives the task.
- **The registration access token is kept hidden**, as `registration/<name>` beside the entry, shown in no listing.
- **`vault remove` deletes the registration at the service too** (RFC 7592), after revoking the grant. If the
  service cannot be told, the entry is kept; `--without-revoking` removes it anyway.
- A setting you put on the entry yourself wins over what the metadata says. The kind still chooses the flow:
  `oauth-device` needs a device endpoint, `oauth-code` an authorization endpoint.

**GitHub's remote MCP server**, measured on 2026-10-19: its document names `https://github.com/login/oauth` as its
authorization server, which offers the device flow but no client registration. So the entry takes the client id of
an installed agent that declares GitHub's grant, as `porelo vault authorize github-copilot` does, and the server is a
destination of its own, `$XDG_DATA_HOME/porelo/destinations/github-mcp.yaml`:

```
name: github-mcp
label: GitHub's remote MCP server
upstream: https://api.githubcopilot.com
auth_header: Authorization
auth_prefix: "Bearer "
```

A task then names it as `--credential github-copilot=github-mcp` and reaches the server at
`$PORELO_URL_GITHUB_COPILOT/mcp/`.

## The listing of credentials

`porelo vault list` and `porelo credentials list` print the same sections: every plain entry the vault keeps and every
credential record, whether its secret lies in the vault or outside it (the ssh-agent, a file, an environment
variable). Each is one section headed by its name, with one `Key: value` line per field below it, as in the example
below. The text has one form, no table, no value and no length of a value; `--json` gives the same entries as data.

```
github-porelo-ai-token
  Type:       token
  For:        github https://github.com/porelo-ai/
  Holder:     Person
  Account:    example-login
  Confirmed:  yes
  Source:     🔒 Vault

github-fuinorg-ssh
  Type:       ssh-key
  For:        git ssh://forge.example/fuinorg/
  Holder:     Person
  Confirmed:  no
  Source:     ~/keys/example-login/id_rsa

anthropic
  Type:       oauth
  Source:     🔒 Vault
  Expires:    2026-11-20 ⚠
```

- **Fields, in this order, and one without a value is left out:** `Type` (`unknown` for an entry that names none),
  `For` (the adapter and the address with its path), `Only` (the exception: a service and its functions, such as `git`
  or `git: push`), `Holder` (Person, Task id, Project name, Host or Organization), `Account` (the login on the
  instance), `Confirmed` (yes or no), `Source`, `Expires`, `Parameters` (the kind's non-secret values, such as
  `header = X-Api-Key`) and `Carried` (the names of the values a call sends beside the secret).
- **`Source`** is `🔒 Vault` for every value the vault keeps, plain entries and record secrets alike, and
  `🔒 Vault ⚠ missing` for a record whose secret the vault does not hold. A value outside the vault shows its place:
  `ssh-agent` (with the fingerprint when one is named), the file's path or the environment variable's name.
- **`Expires`** is the date; one already passed carries `⚠` after it, with no word beside it.
- **Without a UTF-8 terminal** (the first of `LC_ALL`, `LC_CTYPE` and `LANG` that is set must name UTF-8), `🔒` and `⚠`
  are left out and the words stand alone.
- **A shut vault:** `porelo vault list` asks for the passphrase, as it always did, and when none can be had it
  lists nothing and exits 70. `porelo credentials list` never asks: it lists the records, says on standard error
  that `porelo vault unlock` opens the vault for its other entries, and exits 0; standard output keeps the listing.
  Only `porelo credentials list` says "Nothing is declared" when no record is.

## The listing as JSON

`porelo vault list --json` and `porelo credentials list --json` print their entries as one JSON document on standard
output instead of text: an array with one object per entry, each name once. `vault list --json` gives the vault's plain
entries, sorted by name, with each model provider's record in place of a plain entry of its id; `credentials list
--json` gives every credential record, in the registry's order. A field without a value is left out, as its line is in
the text; no secret and no length of one is ever in it, and a name is written as it is, a `/` included, with each
control character replaced by `?`. The text of both commands lists plain entries and every record alike, while
`vault list --json` gives only the plain entries and the providers' records and `credentials list --json` gives
every record in full.

On a shut vault `vault list --json` writes nothing on standard output, says on standard error that `porelo vault
unlock` opens it and exits 70, as the text form fails; `credentials list --json` lists the records, says the same on
standard error when a record's secret is in the vault, and exits 0, with no `missing` flag, since a shut vault cannot
say whether it holds a secret. With no vault, or an empty one, `vault list --json` writes `[]` and exits 0.

| Field | JSON type | Present | Value |
|---|---|---|---|
| `name` | string | always | the entry's or record's name, as its section heading |
| `type` | string | always | `token`, `ssh-key`, `basic`, `header`, `oauth`, ...; `unknown` for an entry that names none |
| `for` | object | a record with an adapter | `{"adapter": "<adapter>", "address": "<address with its path>"}` |
| `only` | string | a record with an exception | the service and its functions, such as `git` or `git: push` |
| `holder` | string | a record | `Person`, `Task <id>`, `Project <name>`, `Host` or `Organization` |
| `account` | string | when known | the login on the instance |
| `confirmed` | boolean | a record | |
| `source` | object | always | `{"place": "vault"}`, with `"missing": true` for a record whose secret the vault does not hold; `{"place": "ssh-agent"}` with `"fingerprint"` when one is named; `{"place": "file", "path": "<path>"}`; `{"place": "environment", "variable": "<name>"}` |
| `recordGone` | boolean | a secret whose record is gone | `true` for a `credential/<id>` secret that the vault still holds after `porelo credentials forget` removed its record; `vault list --json` only |
| `expires` | string | when it ends | the date, `YYYY-MM-DD` |
| `expired` | boolean | with `expires` | `true` once the date has passed |
| `parameters` | object | when the kind has any | the non-secret values by name, such as `{"header": "X-Api-Key"}` |
| `carried` | array of strings | when a call sends any | the names of the values a call sends beside the secret |

A secret that `porelo credentials forget` left in the vault, its record gone, is listed by `vault list` and `vault list
--json` under its vault name, `credential/<id>`, and not by `credentials list`, which lists records. The text section has
`Type`, `Source` and `Expires` and a `Record` line saying that the record is gone and that `porelo vault remove
credential/<id>` removes the secret; the JSON object has `name`, `type`, `source`, `expires` and `expired` when set, and
`"recordGone": true`. A `credential/<id>` secret whose record exists is shown through its record only.

The object of a vault entry or a provider record has `name`, `type`, `source` and, when they exist, `expires`, `expired` and `parameters` (the entry's settings other than its end; a provider record's are `tokenUrl` and `clientId`, as `credentials list` gives them).

Example, either command on the same machine:

```json
[
  {"name": "github-porelo-ai-token", "type": "token",
   "for": {"adapter": "github", "address": "https://github.com/porelo-ai/"},
   "holder": "Person", "account": "example-login", "confirmed": true, "source": {"place": "vault"}},
  {"name": "github-fuinorg-ssh", "type": "ssh-key",
   "for": {"adapter": "git", "address": "ssh://forge.example/fuinorg/"},
   "holder": "Person", "confirmed": false,
   "source": {"place": "file", "path": "~/keys/example-login/id_rsa"}},
  {"name": "anthropic-oauth", "type": "oauth",
   "for": {"adapter": "anthropic", "address": "https://api.anthropic.com/"},
   "holder": "Person", "confirmed": true, "source": {"place": "vault"},
   "expires": "2026-11-20", "expired": true,
   "parameters": {"tokenUrl": "https://console.anthropic.com/v1/oauth/token", "clientId": "example-client"}},
  {"name": "PORELO_ACCEPTANCE_TOKEN-record", "type": "token",
   "for": {"adapter": "github", "address": "https://github.com/porelo-ai/"},
   "holder": "Person", "confirmed": true,
   "source": {"place": "environment", "variable": "PORELO_ACCEPTANCE_TOKEN"}},
  {"name": "anthropic", "type": "oauth", "source": {"place": "vault"}, "expires": "2026-11-20", "expired": true}
]
```

A test reads it with `jq`, for instance `porelo credentials list --json | jq -e '.[] | select(.name == "anthropic-oauth" and .type == "oauth" and .for.adapter == "anthropic")'`.

## A credential nothing ends

Some providers hand out only a key that never ends. Porelo stores it, and says so when it does:
`vault put` prints `expires   never - nothing ends this credential; ...` after `stored`, and
`vault login` and `vault import` say the same sentence after what they stored. The exit code stays 0.

- **`vault list` shows no `Expires` line for each such entry**, and `Credentials()` answers `noExpiry: true` for
  it, so the one long-lived secret left stays in sight of whoever can replace it with one that ends. That
  covers every entry without an end: a provider key, a forge token and an ssh key.
- A renewable sign-in and an entry whose `expires_at` names an end show it as `Expires`.

If the provider told you when a key ends, record it: `porelo vault put <name> --setting
expires_at=<instant>`, with an ISO-8601 instant such as `2027-01-01T00:00:00Z`. A value that is no
such instant is refused (exit 2) and nothing is stored, since a typo would otherwise count as an end.

## A sign-in that ends, renewed on the host

A subscription sign-in leaves an access token that ends within hours and a refresh token that
renews it. **`porelo vault login` keeps both.** `vault list` shows the access token's end as `Expires` and its
renewal parameters as `Parameters`; the refresh token is stored beside it and shown nowhere.

- **The broker renews it on the host, never in the task.** It uses the stored token until a minute before it
  ends, then renews it and writes the new token, its end and the rotated refresh token back into the vault.
  Each task has its own broker, so the renewal is one update under the vault's lock: whichever broker comes
  second finds a fresh token and uses it.
- A renewal the agent asks for itself is refused, and a token in an answer is still withheld from it.

To see renewal work without waiting for the token to end, run `porelo vault renew <name>` to mark
the sign-in due, then start a new task. Its broker renews the sign-in on the first request and
prints `porelo: renewed the sign-in for '<name>' on the host; it now ends <instant>` to its standard
error. `porelo vault list` shows the new `Expires` date. A running task keeps its token until its own end.

- **A pasted token is never renewed.** `vault put --type oauth` keeps the token alone, and it is used until its
  recorded end; store a new one, or sign in with `porelo vault login <agent>`, when it has ended.
- **A running task takes a new credential of the same kind without being stopped**: in the place of one Porelo
  cannot renew at its next request, in the place of one it can renew once that one is due. An answer that is still
  arriving goes on. While the vault is locked the task keeps the one it has: one Porelo cannot renew until its end,
  one it can renew until 60 seconds before.
  A new credential of another account or with other renewal parameters is not taken: the broker's refusal says to
  stop the task with `porelo task stop` and start it with `porelo task start`. So a sign-in of another shape, such as
  one by `porelo vault login` in the place of a pasted token, needs the task stopped and started. One of another kind
  is a credential of its own, which the task does not use.
- **`vault login <agent> --credentials-from <dir>` keeps a sign-in without running one**, for a test
  against a stand-in: the agent's own extractor reads the directory, a copy made for the run, and the
  sign-in is kept as after a real one, renewable. `--token-url` beside it renews against a stand-in,
  only plain `http` on a literal loopback address; anything else is refused before anything is kept.
  A sign-in in the agent's own directory is refused as `vault import` refuses it, since renewing a copy
  would end it. A real sign-in still runs the agent's own.
- **`vault remove` forgets the refresh token with the entry.**

## More than one credential in a task

A task can also hold credentials for other services, such as a search API, a forge or an MCP server.
Each works like the agent's: the container gets a token worthless anywhere else.

1. **Say where the service is** in `$XDG_DATA_HOME/porelo/destinations/<name>.yaml` (packages install
   theirs in `/usr/share/porelo/destinations`). A model provider is a destination too.

   ```
   name: brave-search
   upstream: https://api.search.brave.com
   auth_header: X-Subscription-Token   # where the key goes
   auth_prefix: ""                     # text before it, for example "Bearer "
   # auth_query: key                   # or in the URL instead, for a service that wants ?key=
   ```

   With `auth_query`, the key travels in the URL: the proxy takes the task's token out of that query parameter,
   puts the real key into the same parameter of the request it sends upstream, and adds it to no header. **No value
   in a query string reaches the proxy's log**: a logged request keeps its path and the names of its parameters,
   never their values.

   **The address holds no user name and no password.** The file is not encrypted, so an `upstream` with anything
   before an `@` in front of the host, such as `https://user@host/`, is refused, in a destination's file and in a
   [model provider's](#model-providers) alike, by words that do not repeat it. An `@` in a path or a query is fine. A
   file that is refused for this is left out of every listing, and a task that names it does not start;
   `porelo doctor` names it in its `stored addresses` line. Your own refused file keeps its name: no packaged file and
   no provider of that name takes its place, and nothing is lent or stored under a refused provider's name. Remove the
   user name and password from `upstream`, and change the password at the service, since it was kept unencrypted.

2. **Store the key:** `porelo vault put search`. Configuration goes in settings, such as
   `--setting token_url=https://auth.example.com/token`. Settings are printed, so no secret belongs
   in one.
3. **Name it** for every task of a project in [`project.yml`](project-file.md) under
   `credentials:` (`search: brave-search`, entry to destination), or for one run with
   `porelo task start ... --credential search=brave-search`. A run can add credentials but not
   remove or redirect the project's. **Anyone who can start a task in the project can use its
   credentials.** An offline project names none.

Inside the task each appears as `PORELO_TOKEN_<NAME>` and `PORELO_URL_<NAME>`, the name in upper case with `-` as
`_`. So a name is lower-case letters, digits, `_` and `-`, a letter or digit first, at most 31, and two names that
become one variable, such as `a-b` and `a_b`, are refused, in a project file and in a run alike:

See the example in [More than one credential in a task](credentials.md#more-than-one-credential-in-a-task).

**An endpoint on this host is a socket, `unix:<path>`.** An MCP server Porelo runs for a task, such as
`porelo-mcp`, listens on a Unix socket and has no port. Its destination names the socket instead of an address:

```
name: porelo-mcp-task-1
upstream: unix:/run/user/1000/porelo/mcp/task-1.sock
auth_header: Authorization
auth_prefix: "Bearer "
```

- **Only directly in `$XDG_RUNTIME_DIR/porelo/mcp`**, the person's own runtime directory. Anything else is refused,
  each with its own reason (`UnixUpstream.Refusal`): a relative path (`RELATIVE`), a `..` (`PARENT`), an empty or `.`
  segment or a trailing slash (`NOT_NORMALIZED`), a character other than letters, digits and `. _ - /`
  (`CHARACTER`), another directory or one below it (`OUTSIDE`), and a path any part of which is a symbolic link
  (`LINK`). The form is checked wherever a declaration is read; the directory and the links when it is written
  (`WriteDestination`, a `DestinationRefused`), when the gateway starts with it, and the links again before every
  connection.
- **The gateway speaks HTTP/1.1 over the socket**, one request per connection, to the path `/mcp`: the task's request
  to `$PORELO_URL_<NAME>` arrives there as `/mcp`, one to `$PORELO_URL_<NAME>/x` as `/mcp/x`. The key goes in the
  header the destination names, `Authorization: Bearer <key>` for `porelo-mcp`; the task holds only its own token.
  So a task sends MCP to `$PORELO_URL_PORELO_MCP` as it stands: `$PORELO_URL_PORELO_MCP/mcp` arrives as `/mcp/mcp`,
  which `porelo-mcp` answers with `404`.
- **A streamed answer (`text/event-stream`) is passed on event by event**, as from an https destination. An answer
  framed by neither `Content-Length` nor chunks, by both, by a transfer coding other than chunked, or with a head that
  is not HTTP/1.1 is refused with `502` before anything reaches the task; one that breaks its chunks later is cut off.
- **No additional egress rule is involved**: the task reaches only its broker's port on this host, and the gateway
  reaches the MCP server's socket on the host.

**The token decides where a request goes, never the request.** A key held for one service cannot be
attached to a request for another. A tool whose address is compiled in and cannot be pointed at
`PORELO_URL_<NAME>` cannot use this.

- `porelo task start` names each credential the task was given, the host it goes to, and its two variables;
  it never prints a stored value. A destination's host is reached by the broker, on the host, and is not
  added to what the task itself can reach. A destination nobody declared refuses the start before anything is
  made, and so, for an unattended run, does a credential the vault does not hold.
- A stopped task that starts again gets the same tokens back.

### Lending a signed-in credential for reading

`porelo task start --credential NAME=ADAPTER@ADDRESS` lends the task the credential you made by
[signing in](#a-credential-made-by-signing-in) at that instance, such as `issues=github@https://github.com/`. Only a
run can ask for it; a project file names destinations and providers alone.

- **The record is found by what the task needs:** to read issues at that instance, with a token of yours. A record for
  exactly that wins over one for the whole instance. When none answers, or two do equally, the start is refused before
  anything is made, and the refusal names the sign-in to run or the two records. So is one whose secret is missing,
  expired or no longer fits its record, in every mode, a shell too.
- **Only where the adapter says so.** Its description has to offer `issues: read` and name the API host of the
  instance's address. It does so for github.com. A forge at a server of its own is refused in words, and a token of its
  own as a destination is the way left.
- **The task can only read with it.** The sign-in itself may do more, such as comment, push and merge, so the proxy
  sends `GET` and `HEAD` alone. It refuses every other method, and every request with an `X-HTTP-Method-Override`,
  `X-HTTP-Method` or `X-Method-Override` header, with `403`, and the forge never sees them. This holds in every security
  class.
- **A lent sign-in reads whatever that sign-in may read at the forge, not one issue alone:** every repository it
  reaches, private ones too. To give a task less, use a token made for it, as in
  [Reading a GitHub issue](#reading-a-github-issue).
- **The loan is checked before every request.** The proxy reads the record anew: it has to stand, answer the same need
  at the same address with its port, be the record that was lent, of the same account, and hold the secret stored for
  it. Otherwise the request is answered `503` with the
  reason; no other record takes its place. So removing the credential, or locking the vault, ends the loan at once, also
  for a running task. A token that is due is renewed on the host first.
- **A stopped task that starts again gets the same loan under the same limit**, or stays stopped and says what to run.

### Reading a GitHub issue

You want a task's agent to read a GitHub issue itself, with a token of yours that never enters the task.

**With the sign-in you have:** run `porelo credentials sign-in --instance github@https://github.com/` once, start the
task with `porelo task start --credential issues=github@https://github.com/`, and go on at step 5. The task can read
everything your sign-in may read at GitHub, and write nothing; see
[Lending a signed-in credential for reading](#lending-a-signed-in-credential-for-reading).

**With a token for a few repositories only:**

1. **Make the token at GitHub**: a fine-grained personal access token for only the repositories meant, with read access
   to *Issues* and no other permission. **What the token may do, the task can do through the proxy**: with write access
   to issues, the task could write comments under your name. GitHub lets every such token read all public repositories
   besides.
2. **Say where it goes** in `$XDG_DATA_HOME/porelo/destinations/github-issues.yaml`. You write this file; Porelo ships
   none for a forge.

   ```
   name: github-issues
   upstream: https://api.github.com
   auth_header: Authorization
   auth_prefix: "Bearer "
   ```

3. **Store the token:** run `porelo vault put issues` and paste it at the prompt.
4. **Start the task in a project** with `porelo task start --credential issues=github-issues`, beside whatever else the
   start names. A task in `default` takes no such credential.
5. **Tell the agent** which issue to read, and how:

   ```
   curl -sS -H "Authorization: Bearer $PORELO_TOKEN_ISSUES" \
       "$PORELO_URL_ISSUES/repos/<owner>/<repository>/issues/<number>"
   ```

   The issue's comments are at the same address with `/comments` after it.

The proxy on the host reaches GitHub, and nothing is added to what the task itself can reach. `PORELO_TOKEN_ISSUES` is
the task's own token, worthless anywhere else.

### An MCP server outside of Porelo

A destination of `kind: mcp` is an MCP server, named under `mcp_servers:` in the project file, never under
`credentials:`. The steps are in [credentials](credentials.md#an-mcp-server-outside-of-porelo).

- **A server may take no key.** `kind: mcp` without `auth_header` and `auth_query` says so: the task still needs its own
  token for the server, and the gateway attaches nothing to its requests.
- **The agent gets a list** of the servers at the start: each one's name, the gateway's address and the task's token for
  it. All servers have the same address, and the token alone picks the server. The task's guide lists them too, by the
  variables `PORELO_URL_<NAME>` and `PORELO_TOKEN_<NAME>`.
- **Only an agent with the project's services gets a server.** A task without an agent, one without the project's
  services and one of an offline project get none, a server without a key included.

The gateway reads both revisions of the protocol in use, `2025-11-25` and `2026-07-28`, and refuses what it cannot read:

- **The declared address alone.** A request with a further path or a query is answered `404`, and a method other than
  `POST`, `GET` and `DELETE` `405`, before the key is attached.
- **The task's own sessions.** An `Mcp-Session-Id` or `Last-Event-ID` the server did not give this task is answered
  `404`. So is every one from before a restart of the gateway; a client then opens a new session.
- **Messages with one meaning.** A message that names a member twice is refused, since the gateway and the server could
  read two different calls. One message holds at most 32 MiB.
- **Headers that say what the message says.** A request whose `Mcp-Method` or `Mcp-Name` header names another method or
  tool than its message is answered `400`: a server that goes by these headers would run a call the gateway never read.
  A request without them goes on.
- **Readable answers.** An answer that is neither JSON nor server-sent events is answered `502` in its place, or with
  the server's own status where that was an error. A stream with an event that cannot be read is cut off.

**A task uses only what it was granted.** What the project file releases under
[`tools`](project-file-details.md#what-a-task-may-call-of-a-service) and the task's start took is recorded at the
start. A task, also one brought back, may use of it what the project file still releases as it reads now: a file that
releases less takes effect at the next message, one that releases more gives a running task nothing. While the file
cannot be read, every call and list is refused with that reason. A server without a grant lists nothing and takes no
call.

| Message | What the gateway does |
|---|---|
| `tools/call`, `resources/read`, `resources/subscribe`, `resources/unsubscribe`, `prompts/get`, `completion/complete`, `subscriptions/listen` | Passed where every name or address in it is granted; else answered with the JSON-RPC error `-32602`, naming it as not granted. The server never sees it. |
| `tools/list`, `resources/list`, `resources/templates/list`, `prompts/list` | Passed, and what is not granted is cut out of the answer. |
| `tasks/get`, `tasks/result`, `tasks/update`, `tasks/cancel` | Passed for a long call this task made itself. The gateway keeps the ids of the last 1024 in memory, so after its restart the task calls the tool again. |
| `initialize`, `ping`, `server/discover`, `logging/setLevel`, the protocol's own notifications, an answer to a request of the server that reached the task | Passed. |
| `tasks/list` and every other method | Answered with `-32601`, naming it: the server would list the calls of other tasks too. |

- **From the server** `ping`, `roots/list`, `elicitation/create` and notifications reach the task. Sampling, by which a
  server has the task's model answer it, reaches it only with `sampling: true`. Without it the gateway answers the
  server with an error; where the request stands inside a call's result, the task's call ends with one.
- **In a batch** the granted calls go on, and each id has one answer.

**A server without a key can be asked past the gateway** where the project's egress allows its host: the task then
reaches it directly, and nothing holds it to its grant. Leave such a host out of the project's egress.

**The journal** `$XDG_STATE_HOME/porelo/tasks/<task>/mcp-calls.jsonl` holds one line for each list of tools and each
call: the time, the server, the tool, the size of the arguments and the outcome. A refused call is there as `refused`,
one whose answer was refused as `answer refused`, any other refused request with its method and code but without the
name it asked for, and an answer of the gateway the server did not take as `not delivered`. It holds no argument, no
result and no token. A task brought back after a reboot goes on with it, and removing the task deletes it.

**With telemetry on, each call is a span** in a trace of its own, linked to the task's trace and to one the agent sends.
It holds the server's name, the method, the tool, the task's name, the outcome and the time taken; a call the gateway
refused has one too. A method the protocol does not define is `unknown`, and so is a tool that neither the server's last
list nor the task's grant names, so no word of the agent's choice, no argument and no result is in it. A server may end
its stream for the task to open it again: such a call ends there without an error, and its outcome is not known. On the
task's own endpoint the gateway reads no answer, so the outcome is the HTTP status alone, or that the answer broke off,
and every tool is `unknown`. A request refused before its server is known has no span: one whose token is not accepted
or has expired, one whose credential nobody has granted yet, and one that repeats a framing header. The name a project
file gives an outside MCP server or a package repository stands in the trace as it is written, and whoever reads the
traces sees it.

**A changed tool is named, not held back.** The gateway compares each complete list of tools with the one before, by a
digest of every tool's description and schemas. `porelo task status` names the new, changed and gone tools.

**Not covered:**

- A server over stdio runs inside the container as the agent's own, and the gateway sees nothing of it.
- A server under `credentials:` with a destination that does not say `kind: mcp` is reached like any other service. Its
  messages are not read, and Porelo cannot detect that it is an MCP server.

## A credential that buys its token

Some services take no stored key: the client presents a client id and secret to an authorization server
(OAuth `client_credentials`) and spends the short-lived token it gets back. Porelo's broker does that on the
host. Store the secret with its settings:

See the example in [A credential that buys its token](credentials.md#a-credential-that-buys-its-token).

- `token_url` must be `https`. Name the entry with a destination as for any other credential. The broker buys
  a token when the task first needs one, keeps it in memory - never on disk, never shared with another task -
  and buys again a minute before it ends; requests that arrive together wait for the one purchase.
- The container sees only its own task-scoped token: never the secret, never the bought token.

- At start the purchase is tried once. If it fails, an unattended or agent run is refused before a container
  exists, and a shell task warns and starts.
- A failure during the run reaches the container as `503`, saying either "the authorization server at <host>
  refused these client credentials", with the HTTP status and the OAuth error code (one OAuth defines, else
  "an error code OAuth does not define"), or that it could not be reached; neither repeats anything else the
  server sent back.
- The authorization server is reached by the broker alone and is not added to what the task can reach. A
  grant asked for from inside the container is refused before it is forwarded: the broker holds this
  credential and buys or renews its tokens itself.

## What this machine connects out with

The host itself connects out too: following a project, measuring how far a mirror is behind,
forwarding an approved change. Whoever started it, the connection is made by this host, so its
credential is chosen here. A credential is a record plus a secret, bound to each other:

```
$XDG_CONFIG_HOME/porelo/credentials.yml     every field of a record but its secret
$XDG_DATA_HOME/porelo/vault.bin             the secret, under credential/<id>, when this machine keeps it
```

The record holds nothing secret and is readable with the vault shut, so Porelo can tell "unlock the
vault" from "nothing is configured, store one".

### The record

A record says where a secret goes, whose it is and what it is:

| Field | Meaning |
|---|---|
| `id` | The name the person gives, `[a-z][a-z0-9-]{0,62}`; never made from the other fields. |
| `instance` | `adapter`, `address` and an optional `path`. The address is `https` (`http` only on this machine's loopback; Porelo's own git also `ssh`), host and port ending in `/`, and an adapter whose describe names the addresses of its instances serves only those; the path lies below it without a leading `/`. Porelo's own git is the adapter `git`. |
| `exception` | Absent for every service of the instance; otherwise `service` and the `functions` of it (none for the whole service). `git` is a service of every instance whose adapter's describe names a git address, so `github@https://github.com/` with `git` and `push` is accepted. |
| `holder` | `kind` PERSON, TASK, PROJECT, HOST or ORGANIZATION, and the `identity` (a task's id, a project's name) for TASK and PROJECT. |
| `account` | The login on the instance, and its id once the instance has said it. A write at a pull request is bound to the account that produced its held item and takes only a credential whose record names that account, so a credential declared without `--account <login>` answers `review: read` but never a `comment`, `thread-open` or `thread-resolve`. |
| `kind` | As the adapter spells it in `credentialKinds`: `token`, `ssh-key`, `basic` (the login in `account`, the password alone as the secret), `header` (its header name, the parameter `header`), and kinds later services add. |
| `parameters`, `carried` | The kind's values that are not secret, and the names of the values a call sends beside the secret (the file holds the names only). The keys are the kind's own: a `basic` credential's `user`, a `header` credential's `header`; a kind with none has an empty map, and any other key is refused. |
| `source`, `location` | `VAULT`, `FILE`, `ENVIRONMENT` or `AGENT`; the path, the variable or the SHA256 fingerprint (absent for `VAULT`). |
| `expires`, `confirmed` | When the secret ends; whether the instance said whose the credential is when it was stored. |

A record that names an adapter this machine does not have, or a service or function its describe does
not name, is refused by name.

### The binding

The secret lies in the vault under the reserved name `credential/<id>`, with the SHA-256 of the fields that decide
where it goes and how it is presented: `id`, `instance`, `exception`, `holder`, `account` (its id and login), `kind`,
`parameters`, the names in `carried` and, for a `VAULT` record, `source`. `expires`, `confirmed` and, outside the
vault, `location` are not bound, so a renewal that rewrites the secret and its end keeps it. The reserved name is
read only through the record: a plain vault entry that happens to be named like a record's id is never lent as its
secret, and a record's secret never replaces such an entry. A secret whose record was forgotten is removed with
`porelo vault remove credential/<id>`; while the record exists, that is refused.
When `credentials.yml` is changed so that these fields differ, the next use is refused by name
(`CredentialFieldsChanged`) and the secret does not leave the vault: store it again with `credentials declare`.

### The order of a write

Every write that stores or removes a secret in the vault runs under the records' lock, a file beside
`credentials.yml`, in two steps: the vault is updated first, under the vault's own lock, and `credentials.yml` is
written after it. These are two files with two locks, so there is a gap between the two writes. A record never
describes a secret the vault did not get.

- **Storing and confirming** bind the secret in the vault first. A vault that cannot be written leaves the record as
  it was. When the record cannot be written after it, a second vault update puts back the entry the first one
  replaced, or removes the one it added, so the old record is lent its old secret again; an entry another writer
  changed in between is left as it is, and the failure says so. The command fails with the record's own reason, a
  restore that failed added to it.
- **A provider's renewal** writes the new secret first and the record's new end after it. A record that cannot be
  written leaves the old end beside the new secret, and the next call renews again with the refresh token the vault
  holds.
- **Moving old forge entries** changes the vault first and the records after it, and puts the vault back when the
  records cannot be written.
- **Forgetting a provider** (`vault remove <provider>`) removes its secrets first and its records after them. When
  the records cannot be written, they stay without their secrets, which reads as a missing secret, and forgetting
  again removes them. `credentials forget` changes the record alone and leaves the secret on purpose.

A crash exactly in the gap leaves the new secret beside the old record, which withholds it until it is stored again;
a provider forgotten in the gap keeps its records without their secrets. A reader in the gap of a write that changes
a record's bound fields, such as a confirmation, finds the new secret beside the old record and has it withheld for
that moment (`CredentialFieldsChanged`); once the record is written, the next read lends it.

### Whose it is, asked once

Before anything is written, the instance is asked whose the credential is: a token through the review service's
optional function `account` (an adapter that does not serve it is not asked), an ssh key by `ssh -T`. A login that
differs from the one named is refused (`CredentialAccountDiffers`) and nothing is stored. An instance that refuses the
token or key is refused (`KEY_REFUSED`) and nothing is stored. Where the adapter does not serve the question, the
instance cannot be reached, or the record names no account, it is stored with `confirmed: false` and the command
says so. A credential's secret is not carried to another vault: its name is reserved, and a vault that wants it
has the credential declared and stored there.

### A credential made by signing in

`porelo credentials sign-in --instance ADAPTER@ADDRESS` stores a token a person decided in a browser, with the
grants a model provider's sign-in runs (`vault authorize`) and the renewal a provider's sign-in has.

- **How the instance grants is the adapter's to say.** The review service's optional function `sign-in` answers,
  for an instance, the grant's `kind` (`device`, a code typed in any browser, or `browser`, a redirect back to this
  machine's loopback), its `authorizationUrl` and `tokenUrl`, the `scopes` the services need and the client's
  `clientId`. An adapter that does not name `sign-in` is refused by name and the paste is named: the way left is a
  token made in the forge's page and stored with `credentials declare`.
- **The client is public and never a secret.** At github.com the sign-in runs as the GitHub App of the organization
  `porelo-ai` that Porelo ships, and its adapter answers that client id. At a Forgejo or GitHub Enterprise instance an
  administrator registers an app once, and the client id is entered under `sign_in.clients` in the account's
  `config.yml`, keyed by the instance's address; the adapter is given it and answers it. A sign-in at an instance
  with no client id is refused, naming that setting.
- **The token is stored as a `token` credential of the person (holder `PERSON`),** at the instance given, with no
  exception. Where the instance hands out a refresh token, the record carries `client_id` and `token_url` as its
  parameters and the secret is the named parts `token`, `refresh_token` and `expires_at`; where it hands out none, the
  secret is the token alone, and the record's `expires` is the end the instance named, if it named one.
- **Whose it is is asked of the instance, and must be answered.** The adapter's optional function `account` is
  asked with the new token. An instance that cannot say, or says another login than `--account`, leaves nothing
  stored and says so; the token stays valid at the instance until it is revoked among its authorized apps.
- **The grant stays at the instance.** The adapter's addresses must lie at the instance's own host (over its scheme,
  and its port where the instance names one); an instance on this machine's loopback may point only at the loopback.
  Anything else is refused by name before the person is asked to do anything.
- **`--id` names a credential that exists:** only one at the same instance, of the person and of kind `token` is
  replaced, and only by a sign-in as the account it holds unless `--account` names another. A token granted and then
  refused stays valid at the instance, and the refusal says to revoke it among its authorized apps.
- **Nothing is stored unless all of it is:** a denied or expired grant, a refusal at any check, another credential
  answering the same need (`CredentialsCollide`, refused before the grant where `--account` names the login, after
  it otherwise) and a vault that cannot be written all end with the records and the vault as they were.
- **Renewal is where a credential is used.** A use lends the token alone. When its end is within a minute, the
  refresh token buys a new one inside one update of the vault, under its lock, and the rotated refresh token and the
  new end are written back; whichever process comes second finds a good token. The record is not rewritten, so the
  credential given out stays as it was. A renewal the forge refuses (revoked or expired) is refused as `CREDENTIAL_ENDED`, naming the
  credential and the `sign-in --id ... --account ...` command that replaces it; a renewal that could not be made now
  (the forge is out of reach) lends the held token while it has not ended and otherwise is refused as
  `CREDENTIAL_UNAVAILABLE`, naming the cause. A use that cannot be lent a token says so in its own words.
- **No token is ever in an answer, a line or a log:** the code shown is the one the person types, and the
  token, refresh token and device code are never printed.

### One need, one credential

Storing a credential that would answer a need as narrowly as one already stored is refused
(`CredentialsCollide`), naming both ids. Narrowness is compared over the instance and its path, the holder
with its identity, the account, the kind, and the service and functions: a person may keep an API key beside a
subscription of one provider, and a task's credential beside its person's at one address. The same id again
replaces its record.

```
printf %s "$TOKEN" | porelo credentials declare --id forge-robin --instance forge@https://forge.example/ \
    --holder PERSON --account robin --kind token            # the secret on standard input
porelo credentials keys                            # files and public identities in the SSH agent
porelo credentials declare --id forge-agent --instance git@ssh://forge.example/ --holder PERSON \
    --kind ssh-key --source agent --location SHA256:PUBLIC_FINGERPRINT
porelo credentials check git@forge.example:acme/x.git    # what would be used, and whether it reads
```

- **The kind is said, not guessed:** one the instance's service names in its `credentialKinds`.
- **The longest instance address and path wins**, after normalizing `git@host:path` to `ssh://host/path`; an IPv6
  host stays whole in its brackets, so `git@[2001:db8::1]:x` and `ssh://[2001:db8::1]/x` are one destination.
- **Four sources.** `vault` is encrypted and shut when idle, and its secret is read on standard input, never from
  the command line. `file` (such as a key in the SSH folder) and `environment` are not protected by Porelo, and
  `credentials list` shows their `Source` as the file's path or the variable's name, not as the vault. `agent` uses
  the account's own ssh-agent. `--location` selects one SHA256 fingerprint or public key line; only its public half is placed in a temporary file for SSH. A missing key?
  Open KeePassXC, unlock it, and refresh the list.
- **An SSH push requires a declared identity.** With none declared, or an agent declaration that names
  no single key, forwarding stops before contacting the forge. Fetches keep their existing fallback.
  A key can be tried before it is kept:

  ```
  porelo credentials try-push git@forge.example:team/repo.git --repository /path/to/repository --refspec HEAD:refs/heads/work --agent --key SHA256:PUBLIC_FINGERPRINT
  ```

- This runs `git push --dry-run` with that key alone, disables hooks, and saves no credential or remote ref.
  `--file /path/to/private-key` selects a file instead.
- After a successful trial, `credentials declare` keeps the choice for the address, and the existing approval
  command forwards the reviewed work.
- **`--json`** answers a stored credential with `{"id","stored":true,"replaced","confirmed","account":{"id","login"}}`;
  a refusal exits non-zero with one object `{"outcome","detail","collidesWith"?,"identity"?}` on standard output.
  Neither stream ever carries the secret.
- **`credentials forget <id>`** forgets the record and leaves the secret in the vault, saying so.

### A credential is found by what a use needs

- **Every use of a credential for git or a review states a need:** the instance, the service, the function and
  the holder, and the account where an act depends on one. A fetch is `git: fetch` and a push `git: push` with
  the person as holder; a write at a pull request is `review: comment`, `thread-open` or `thread-resolve`, opening
  the task's pull request `review: open`, reading one `review: read`. git's credential helper cannot say whether
  it fetches or pushes, so its need names no function and takes only a credential for the whole service.
- **Porelo answers a need from `credentials.yml` alone, with the vault shut:** the candidates are the credentials of
  that instance, below no path the need is not at, of the holder and account asked and of a kind the service takes
  (an ssh key never answers `review`). An exception naming the function wins over a credential for the whole
  service, that over one for the whole instance, then the longer path wins. An https credential naming no port
  stands for its host on any port, and one naming the port wins at it; a plain http credential naming no port
  stands for no address that names one, since anybody on the machine may listen on another loopback port.
- **None is refused as `NoCredential`, naming the need; two equally narrow as `CredentialsCollide`, naming both
  ids; a need naming no kind with candidates of two kinds, naming both kinds.** All are refused before any secret
  is read, and the instance a repository belongs to is the one whose adapter's git addresses cover it, two that
  cover it equally being refused by name. Where several adapters only serve any host, git takes the credential stored
  for one of them at that address, and refuses to choose between credentials of two.
- **A project file's `credential` names an id only where a person settled the choice ahead;** it is refused when
  it does not fit the need. A review uses its project's matching `reviews` instance, then an instance named by credential metadata,
  then an installed adapter describing review at the address. No separate forge registry is read.
- **A write bound to an account takes only a credential that names that account.** A credential with no account is
  no candidate for it; the refusal names the need and says to declare the credential with `--account <login>`.
- **A review token goes only to its instance.** A pull request's opening, reading and writes send it to the API the
  instance's own address implies, never to an adapter's default public host, and an adapter's answer for the task's
  own branch is accepted only at the project's repository: a pull request of a sibling repository at the same
  instance is refused, and no credential is asked for it.
- **A forge token goes over plain http only to the host's own forge while it is held.** Every token call in the
  installed review, build, directory and admin readers takes that hold before sending anything, including
  account checks, pull request opening, listing, closing and forking. The fetch of a review head from the host's
  forge takes it before git starts and keeps it until git has ended. The host's root-owned `forge.conf` must
  name exactly one `git_port` from 1 to 65535, matching the address's literal `127.0.0.1` and port. The reader
  holds the forge before reading that file and releases it after the call. A missing file or feature lock, an
  unchecked file owner or mode, and another port refuse the loan. A removal in progress refuses it with exit
  code 75, an uncheckable hold with 69, and an address outside that rule with 77. In the review and build
  readers an omitted API still checks the plain-http upstream the adapter derives its instance from. HTTPS and
  the forge's public API hold nothing.
- **A pull request's head is fetched with the git `fetch` credential of the repository's instance,** never with the
  review token, which stays with the review calls. When no git credential answers, the pin is refused as
  `MissingForgeToken` in the words of the need.
- **A vault entry named after a host is not a credential.** `vault credential --entry NAME` reads a plain vault
  entry that is no forge credential, such as a room token; it refuses a credential record (`credential/<id>`) and
  the old forge names `git.token`, `git.token.*`, `git.ssh`, `git.ssh.*`, `git.author.*`, `ssh.default`,
  `*.person` and `*.central`, naming `--for URL`. An entry an older Porelo kept under such a name is moved when the vault is
  first opened, as the next section says.
- **`vault put` refuses those forge names and any declared record's id**, naming `porelo credentials declare`.
  It reads no value and writes nothing; a plain vault entry still goes in by its name.

### A conversation's tokens are records at its homeserver

- **A homeserver's registration token is a credential:** the instance is the transport at the homeserver's
  address (`transport@https://chat.example/`), the service `chat`, the function `register`, the person as holder, the
  kind `token`, and no account, so it stays unconfirmed. Two for one homeserver are refused when the second is
  stored, as any two credentials equally narrow are. Storing one is `porelo credentials declare` with that
  instance, `--service chat:register`, `--kind token` and the token on standard input; `porelo project
  show` names them in `lent`: for each transport the project gives settings, each credential it borrows by its name
  and the instance it is lent at, `{"<transport>": {"<name>": "<transport>@<instance>"}}`.
- **A task is given a `chat` record by its id:** a project's `credentials: <id>: <destination>` finds
  a record of the `chat` service by its id, its secret read as the record's binding allows, and a plain vault entry of
  the same name wins. No other record is named this way. The registration token is lent only to `setup` and `enroll`
  of the transport, whatever else its describe lists, from a vault record, a file or a variable, and only from a record
  of the homeserver's exact origin: an http chat instance must name its port, so `transport@http://127.0.0.1/` is
  refused when stored. The bundles a transport makes for itself stay reserved
  entries, handed whole and removed with their task or project.

### An organization's administration needs an owner's admin token

- **What only an organization owner may do at the forge goes with a token declared for it:** making a project's
  repository (`porelo project create-repository`), a host's read keys (`porelo host give-up`, `porelo org host
  refresh`) and `token-reach` in the check of `porelo org create` ask git's need at the organization's instance with the
  function `admin`, holder the person, kind `token`. Only a credential whose scope names `git: admin` answers it: a
  sign-in token, or one declared for fetching and pushing or for the whole instance, never does, so a token a person
  signed in for is not used to administer the organization.
- **Declaring it** is `porelo credentials declare --id ID --instance git@https://forge.example.org/ --holder PERSON
  --service git:admin --kind token`, the token on standard input. With none declared, each of those commands refuses
  naming that line; `porelo org add-read-key` and `remove-read-key` take the token on standard input, as before.
- **Founding needs no admin token:** `porelo org create` and the `token` its check looks for ask with the token that
  answers git's `fetch` at the organization's https address, and an admin token alone does not answer that.

### A package repository's credential is a record at its address and path

- **A package repository states a need like any other use:** the address of its manager with the path below
  it, the service `packages`, the function `read` (GET and HEAD) and the person as holder. The service belongs
  to the built-in adapter `packages`, which `porelo forge list` lists beside `git` and which takes the kinds
  `basic`, `bearer` and `header`.
- **One credential without a path answers every repository below its address, a longer path wins.** A
  credential for `https://nexus.corp.example/` reads `https://nexus.corp.example/repository/maven-public/` and
  `https://nexus.corp.example/repository/maven-releases/`; one for `https://nexus.corp.example/repository/maven-releases`
  reads the second alone, and wins there.
- **A second credential for the same address and path is refused when it is stored** (`CredentialsCollide`),
  whatever its login or kind, since a repository is read with one.
- **`basic` keeps the login in the record's account and the password alone as the secret;** a secret holding
  `login:password` is refused, and a password of fewer than 12 characters is refused when the broker starts,
  since answers are scanned for it. **`header` names its header as the parameter `header`;** a record without
  it is refused.

```
printf %s "$PASSWORD" | porelo credentials declare --id corp-nexus \
    --instance packages@https://nexus.corp.example/ --holder PERSON --kind basic --account builder
printf %s "$KEY" | porelo credentials declare --id corp-artifactory \
    --instance packages@https://jfrog.corp.example/artifactory/ --kind header --parameter header=X-JFrog-Art-Api
```

- **A project file's `tool_repositories[].credential` names an id only where a person settled the choice;** it
  must fit the need and is refused when it does not.
- **The broker is given each repository with the credential's id and prefix,** never an entry name and never a
  secret. It reads the record, refuses it unless the repository's address and path lie under the record's, and
  reads the secret by the id; a credential is therefore never sent beyond the address and path it was recorded
  for.
- **A task reaches each served repository at `http://host.containers.internal:<port>/<token>/<name>/`.** The broker
  listens on `127.0.0.1` of this host on a port held with the task's other ports, looks up each connection's account
  and closes one of another account unread, and requires the task's token as the first path segment; a request
  without it is answered `403` and never forwarded, and nothing sent to the repository's server carries the token.
- **The token stays with the task for its life.** The broker mints one token per task, writes it to an owner-only
  file (`repository.token`), and Porelo keeps it in the vault for a resume so a resumed task has the same port and
  address. The token stands in no line Porelo writes, though what a program in the task prints (such as Maven
  printing download addresses) stays as printed in the run's log and `porelo task logs`, where the token is worth
  nothing outside this account and nothing after the task ends.
- **A credential found in a build tool's settings is offered when a project file is drafted.** An ecosystem
  adapter that serves `offered-credentials` names, for each repository and mirror, the address with its path,
  the kind, the login or header name, where the settings hold it and whose they are, and a suggested id (the
  tool's own id, lower-cased, each character outside `[a-z0-9-]` made `-`, cut to 63 and numbered when it
  repeats; for a further offer of the same id, made with the address's host). The holder is the person. The
  person confirms each with one answer; the secret of the tool's id is then asked of the adapter once, over its
  own socket, and written to the vault at once for each record. A secret the tool keeps encrypted with a
  password only the person knows, or takes from the environment, is `typed`: the person types it. A credential
  the adapter cannot offer is listed with its reason.

### Old forge entries move at the first opening

A vault that still holds the forge entries an older Porelo kept - `git.token.<host>`, `git.token`, `git.ssh.<host>`,
`git.ssh`, `ssh.default`, `git.author.<host>` and, on a host, `<forge>.person` and `<forge>.central` - has them moved
to credentials the first time a command or the daemon opens it, before the credential that opening was for is
answered. The move runs at that opening, not at `porelo vault unlock`; `porelo credentials list` and `check` open the
vault too and so may move, while a dry run (`--dry-run`) opens it without moving anything. There is no command for it
and no daemon method, and a second process waits on the vault's lock.

When `vault credential --for URL` finds no declared record, it opens an available vault through that same opening
hook and asks the records again, so a token under an old forge name can answer git's first request. A shut vault
stays shut: the helper answers nothing, says so on one line and exits non-zero without asking for a passphrase.

- **Each entry that names a host becomes a credential of its holder, a person.** `git.token.<host>` and
  `git.author.<host>` are a token, `git.ssh.<host>` an ssh key limited to git, at the instance whose adapter hosts git
  at that host, or at Porelo's own git where none does. `<forge>.person` is a token at the host's own forge and
  `<forge>.central` a token at the central forge the person's push files name.
- **The id is made once**, from the login and the instance's host (`<login>-<host>`), with a number where it would
  repeat; where no login is known yet, from the host.
- **Its account is asked of its system as storing asks it.** One that cannot be asked - the system is unreachable
  or gives no answer without the vault - is written not confirmed, and is asked again at the credential's first use
  through a git fetch or push, which refuses it by its id when the account then differs from the one the record names.
- **Deleted: an entry that names no host** (`git.token`, `git.ssh`, `ssh.default`), **both of two entries that hold
  different tokens for one need**, such as `git.token.<host>` and `git.author.<host>`, since neither can be chosen,
  **and an entry for a need that a credential already covers**, whatever it holds: the credential there stays as it is.
  The same token under two names becomes one credential.
- **Kept: an entry that cannot be placed** - a `<forge>.central` that names no single central forge, a `<forge>.person`
  on a host whose forge settings name no valid port, a host two adapters claim, an address with a user part, a name
  that holds no host, an entry with no secret. It stays in the vault. Its name and the digest of its value, never the
  value, are kept in a small file beside the vault, and it is looked at again only when it, the forge settings, the
  central forges or the installed adapters change.
- **The vault is written first and the records second**, under the credentials' lock, so that a record never appears
  without its secret; a failure leaves the vault as it was.
- **Standard error carries one line for each credential written, each deletion and each entry kept**, naming the
  entries and the reason, never a secret or a part of one. A move that failed is said, and tried again by the same
  process at a later opening, at most once a minute.
- **No reader looks under the old names**: the builds, the host's pull-request reader and the host's push find their
  credential by what they need, so an entry that stays is used by nothing until it is moved.

### Names a host implies, and transport scope

- The host is the one git connects to: for https up to the first `/`, `?` or `#`, for ssh up to the first
  `/`, each after the last `@`. An https address with a user part or any `@` takes no implied token; drop the
  user part, or declare a credential, which still applies by its normalized address.
- An address that names no host, or one git reads as another host, takes no entry at all.
- **A key never leaves the vault.** Porelo serves an ssh-agent for the length of the command.
- A token reaches git through git's credential helper over a pipe, for that address only; nothing is written
  to a config and no value is on a command line.
- **A token is lent to the scheme, host and port of the
  address git fetches, over `https://` only, or `http://` on this machine's loopback** (`127.0.0.1`, `localhost`,
  `[::1]`, any port), so a forge on its own port gets it and another port of that host does not unless the
  credential names no port.
- **The forge's API is asked
  with the token declared for the organization's `https://` address**, however its repositories are cloned,
  from the vault, a file or a variable; for an `https://` address on its own port only a token declared for that
  port. The port of an `ssh://` address is not the forge's: the token is the one declared for `https://<host>/`.
- Telling who owns a GitHub organization takes a token that sees its memberships: an organization admin's, or
  a GitHub App's installation token for that organization, whose App has Members: read. Such a token lives an
  hour, so it is declared with `--env` rather than put in the vault:

  ```
  porelo credentials declare --id forge-acme --instance forge@https://forge.example/acme/ --holder ORGANIZATION \
      --kind token --source environment --location GITHUB_APP_TOKEN
  ```
- **An `oauth` record is not renewed.** An expired one is refused by name, with what to run.

### A program reading a private repository

A program that reads a private https repository with this account's login passes git the address, never
the token or where it is kept:

See the example in [A program reading a private repository](credentials.md#a-program-reading-a-private-repository).

- **The token is the one Porelo's own git calls take:** the credential declared for the address. The program gets no entry name and no map from addresses
  to entries.
- **For an organization's address it is also the forge's API token:** asked for `https://<forge>/<organization>/`,
  the helper answers with the token Porelo's own calls to that forge's API take where there is one: a token declared
  for the organization's address, from the vault, a file or a variable. The program may call the forge's API with it.
- **Git-only credentials.** What else the helper answers is
  git's alone, and Porelo asks no forge's API with it: a user and password declared for the
  address, and a token for a forge on its own port, where the API takes only a token declared for that
  host and port. A token declared for one repository of the organization rather than for the organization is not
  what the helper answers for the organization's address. Which rights the token carries, such as reading and
  writing its tickets, is the person's choice when making it; Porelo checks none.
- **Only git's request for that address is answered:** `https`, the same host compared as ASCII lowercased, the
  same port (443 when none is named), and the same path or one below it at a `/`; `/acme/p2` is not below
  `/acme/p`. git sends the path only with `credential.useHttpPath=true`, and without it a `--for` that names a
  path answers nothing. Where the helper answers nothing, git asks at its own terminal prompt for a user and a
  password, so the caller sets `GIT_TERMINAL_PROMPT=0` and git fails instead.
- **A `--for` without a path serves every repository on that host and port.** git sends the path as it was typed,
  so a `--for` of `.../acme/p` does not serve a clone of `.../acme/p.git`; name the address as the clone names it.
- **Some addresses and requests get nothing at all:** a path with an empty, `.` or `..` segment, on either side; a
  host that is not plain ASCII (give an international name as its `xn--` form); and a request that sends a field
  twice, or one past 64 KiB or 256 lines, far beyond what git sends.
- **An ssh address, or a credential that is a key, is answered with nothing:** a key reaches git through the agent.
- **A shut vault ends the helper with one line on standard error and a failure**, never a prompt, since the caller
  is at no terminal; `porelo vault unlock` opens it. `store` and `erase` are ignored.
- **The token goes to git's pipe alone:** never to standard error, a log or a file, and a terminal as standard
  output gets nothing.
- **`--for` states git's need:** the instance and the path git sends, `git` with no function, the person; it takes
  no `--entry`, `--env` or `--file`. Plain `http://` is answered on the loopback only, and refused elsewhere.

### The repositories and branches a credential reaches

The daemon's `ForgeRepositories` lists every repository the person's credentials reach, for an interface
that offers them. It asks each forge instance a person's credential names through that forge's installed adapter, once
with each credential that may list there: one for a part of the forge, such as a token of one organization, is asked
beside the one for the whole, and one limited to another service is not. A repository more than one of them reaches is
listed once, as the credential for the longest part that holds it says. The call's `instance` only chooses one of
these and is never used as an address. The token goes to the adapter the credential names, and only when no other
installed adapter covers the instance more specifically.

An instance that does not answer with all its repositories is named in `refused`, and the others still answer. The
`detail` begins with the credential the refusal is of and its part, so one instance can be named once for each:

| Reason | Meaning |
|---|---|
| `no-credential` | nothing is held that answers; `missing` says what to store |
| `vault-locked` | its credential lies in a vault that is locked |
| `credential-refused` | the forge does not honor the credential, which has to be renewed |
| `not-supported` | the adapter is not installed, lists no repositories, or is not the one for the instance |
| `rate-limited` | the forge takes no more requests for now |
| `unreachable` | the forge or its adapter did not answer, or the instance is not reached over https |
| `forge-answer` | what came back could not be read |
| `bounds` | the instance has more than 100 pages or more rows than one reading holds, and none of it is shown; or the detail counts repositories left out beside those shown |

A repository is left out when its https address is at another host or port than the instance, when an address or the
default branch is none a start takes, or when a name holds hidden characters. One reading holds at most 20,000
repositories. Callers at the same time share one reading of an instance, which may take two minutes; past them the
instance is `unreachable`. A refusal is answered again for five seconds without asking the forge, and one that names
its own wait for that wait, ten minutes at most. Another credential or another value is asked with at once.

`RepositoryBranches` lists the branches of one repository, named by its https or ssh address or as a project's
repository. It asks the address itself with `git ls-remote` and the person's credential for it, never the forge's API.
Git follows no redirect there and reads no Git configuration of the account, so a `url.<base>.insteadOf` or a
`credential.helper` set there does not apply. More than 50,000 branches, or a branch whose name cannot be shown, is
refused as `UpstreamUnreadable`. At most four such listings run at once; one more waits for a place for as long as a
listing may take.

Both answers name a `reading`, which the daemon keeps in memory for ten minutes after its last use. Given back with
another `search`, it is searched without asking a forge. Rows that do not fit one message are paged: `paged` names
them for `ForgeRepositoriesPage` and `RepositoryBranchesPage`. A new search takes the place of the rows the search
before it found. A reading no longer kept answers `ForgeReadingGone`, and the caller asks again without it. No task
can call these methods.

## An authority of your own

Porelo checks every TLS connection it makes against the certificate authorities it was built with: to a model
provider, to a service a credential buys its token from, to a forge. An organization that inspects TLS on its way out
signs with an authority of its own, and a provider on your own machine may carry a certificate no public authority
signed. Put that authority's certificate, in PEM, in

```
$XDG_CONFIG_HOME/porelo/ca-certificates.pem
```

and Porelo's clients on the host trust it beside the built-in ones; several certificates may follow one another in
the file. This includes a task's broker on the host. Porelo never copies this file into a task. A file that holds
no certificate is an error that names it, never ignored.

- The host's git commands trust this file too, including following a project and the gate's push of approved
  work. For an HTTPS destination, Porelo combines the system's roots with these certificates in an owner-only
  bundle under its state directory and gives git the bundle through `GIT_SSL_CAINFO`, whether or not a
  credential is lent. The system bundle is `/etc/ssl/certs/ca-certificates.crt` on Debian and Ubuntu, or
  `/etc/pki/tls/certs/ca-bundle.crt` on Fedora.
- If the account's file exists but neither system bundle is available, the command refuses and names the
  paths it checked. Without the account's file, git keeps its existing trust.

To let a task trust the host's own authority, put only that authority's public certificates, in PEM, in a separate
file owned by your account:

```
$XDG_CONFIG_HOME/porelo/task-ca-certificates.pem
```

Set its permissions with `chmod 600 $XDG_CONFIG_HOME/porelo/task-ca-certificates.pem`.

Several X.509 certificates may follow one another; private keys and other content are refused. A malformed file,
a nonregular file, a file owned by another account, or any group or other permission refuses the start and names
the file and the fix. With no file, Porelo adds no mount, trust-store step, or Node variable.

- A new task receives its own copy in its state directory, mounted read-only at `/porelo/host-ca.pem` with a
  private SELinux label. Your original file keeps its label. Before the agent starts, one root step adds the
  authority to the system store: `/usr/local/share/ca-certificates/porelo-host.crt` with
  `update-ca-certificates` on Debian, Ubuntu and Alpine, or
  `/etc/pki/ca-trust/source/anchors/porelo-host.pem` with `update-ca-trust` on Fedora and RHEL 10. Porelo
  chooses by which update command exists.
- If neither exists, or the update fails, the start refuses and the container is stopped; use an image with
  working CA update tooling. `NODE_EXTRA_CA_CERTS` names the mounted PEM file for Node. A JVM that does not
  use the system store needs its own configuration.

- The copy survives a reboot and is applied again when the task resumes. Create a new task to pick up a
  changed authority or to add or remove this trust. TLS trust does not allow a network destination: the
  task's egress rules still decide what it can reach.
- Keep inspecting-proxy authorities in the host clients' file alone; putting one in the task file would let
  that proxy's certificates be trusted inside the task too.

## Working from another machine

**No secret crosses the daemon's socket**, in either direction: no credential value, no vault
passphrase, no recovery secret. A remote interface reaches the socket only through an ssh forward,
so its user already has a shell on the host, and secrets are typed there:

See [Working from another machine](credentials.md#working-from-another-machine) for the terminal example.

- This is not about transport security, as ssh encrypts either way. It keeps plaintext out of GUI processes,
  clipboards and crash dumps, and out of the socket layer, whose JSON ends up in logs. The entry name is the
  provider's name, falling back to the agent's.
- If ssh is locked to a forced command with no shell, a remote person cannot store a new credential, only
  import an API key already on the host. Whether the rule should stay is an open design question; until it is
  decided, this is the rule.

- **An IDE's remote backend on the host is not a way to review a task's work.** It runs as the account that
  holds the unlocked vault and the daemon's socket, and building or testing the work there runs the agent's
  code with all of it.
- Fetch the waiting work into your own clone (`porelo gate pending` says how) and open it in your IDE's safe
  mode; run it only in a container on the machine. Attaching an editor to the task's container is not made to
  work either: it would need the editor vendor's hosts or an editor server copied in. Open the work with
  `porelo gate checkout`, and let `porelo gate protect` 's pre-push guard catch a hand push.

### A login from a laptop

![an OAuth login driven from a laptop: the browser opens the authorization URL, is redirected to localhost on a forwarded port, and the code reaches the node's listener through the ssh tunnel; the node exchanges it for a token the provider delivers only to the node](images/auth-remote-oauth.svg)

Only the public authorization URL goes to the laptop, and only a single-use code comes back. The
token is delivered straight to the host. Where a login redirects to a loopback port, `vault
authorize` prints the forward to open: `ssh -L <port>:127.0.0.1:<port> <this machine>`. A
device-code flow needs no forward.

- It is a **local** forward, and the port cannot be remapped: use the port in the printed URL.
- A forward opened before the listener exists works as soon as it comes up. OpenSSH binds both
  `127.0.0.1` and `[::1]`.
- **A port collision lies.** If something already holds the laptop's `127.0.0.1:<port>`, ssh still
  exits `0`, binds only `[::1]` and prints the error on stderr. Verify a forward by connecting
  through it, never by ssh's exit code.
- An existing connection can add and drop the forward without re-authenticating:
  `ssh -S <ctl> -O forward -L 8484:localhost:8484 node`, then `-O cancel`.

## The vault's keyslots

The vault is one AES-256-GCM file. Its master key is made once and stored only wrapped, once per
credential that may open it. The whole header is authenticated, so nothing in it can be changed
unnoticed. A file of another version is refused; create it again with `porelo vault init`.

- **A passphrase vault has a passphrase slot**, wrapped with Argon2id. `porelo vault passphrase` changes
  that existing slot; every device keeps working.
- **A vault made with `--share-stdin` has only an `ssh-agent` slot**, wrapped directly under the supplied
  32-byte share. It has no passphrase or recovery slot, and passphrase operations cannot add one. Rotating
  the share through the vault API keeps the entries and replaces the old share's way in.
- **A device slot holds a 32-byte share** in its own keystore. The host cannot
  open a device slot by itself, so a copy of the machine is not a copy of the vault.
- **A host share lives in the daemon's locked native memory and in the kernel keyring.** Passphrases and device shares
  for passphrase vaults use the kernel keyring alone. Neither cache keeps the master key, so a revoked slot stops working at once. The daemon
  and later commands use what the account keeps.
- **A slot's name, enrollment time and last use are readable while the vault is locked.** None of it
  is secret, and a device unused for months is easy to spot.

`porelo vault devices` lists the slots and what each is worth. The host records the storage a device
declares but cannot check it. On a desktop the share usually sits in a keyring any process of that
user can read, which is still better than a stored passphrase: it is scoped to one device and
revocable.

See the example in [The vault's keyslots](credentials.md#the-vaults-keyslots).

A locked vault makes every flow on this page answer "not yet" rather than "missing".

### How a host share is derived

A client that opens a host vault without `porelo` on its own machine derives the same 32 bytes by this rule, from
the person's Ed25519 key in an SSH agent, the host's verified Ed25519 key fingerprint and the login:

1. The text signed is `host=<fingerprint> account=<login>` in UTF-8, with one space, for example
   `host=SHA256:uNiVztksCsDhcc0u9e8BujQXVUpKZIDTMczCvj3tD2s account=builder`. The fingerprint is `SHA256:` and 43
   unpadded base64 characters; the login is a lowercase account name.
2. It is signed as SSHSIG in the namespace `porelo-vault`. The key signs the bytes `SSHSIG`, then, each as an ssh
   string (a 4-byte big-endian length and the bytes), the namespace, an empty reserved string, `sha512`, and the
   SHA-512 of the text. An agent asked for this signature signs with plain `ssh-ed25519`.
3. The signature blob is the binary SSHSIG, not its armored text: the bytes `SSHSIG`, the 4-byte version 1, then as
   ssh strings the key's public blob, the namespace, the empty reserved string, `sha512`, and the agent's
   signature (itself the ssh string `ssh-ed25519` followed by the 64-byte signature as an ssh string).
4. The blob is verified against the key; then the share is HKDF-SHA256 with that whole blob as input key material,
   an empty salt and the info `porelo-vault-share-v1`, 32 bytes long.

Ed25519 signs deterministically, so a fixed key gives fixed bytes at every step. Porelo's own test pins this vector,
in hex; its key was made for the vector alone and is nobody's:

The fixed test vector is in [How a host share is derived](credentials.md#how-a-host-share-is-derived).

The host steps run over the client's own SSH connection to the login, after it has checked the host key against
the fingerprint it derived the share for. The share goes on standard input with no terminal, and nothing else
follows it; each command prints one line `{"vault":"<answer>"}` whose exit status agrees:

| Step | Command on the host | Standard input | Answers |
|---|---|---|---|
| Open | `porelo vault unlock --share-stdin --json` | exactly 32 bytes, the share | `open` 0, `absent` 66, `other-key` 77, `not-a-host-vault` 65 |
| Create, on `absent` | `porelo vault init --share-stdin --json` | exactly 32 bytes, the share | `open` 0 |
| Clear, on `other-key` and only on the person's yes | `porelo vault clear --yes --force --json` | nothing | exit 0 with `{"items":[...],"refused":false,"kept":""}`, then create |
| Change the key | `porelo vault rekey --share-stdin --json` | exactly 64 bytes, the old share then the new | `open` 0, `absent` 66, `other-key` 77, `not-a-host-vault` 65 |

A wrong length or a terminal on standard input exits 64; an unreadable or damaged vault, or any other failure,
exits 70. Any other answer, or an exit that disagrees with the line, ends the client's steps: it sends no
more shares or commands. `not-a-host-vault` is never cleared, and `other-key` alone never clears a vault without
the person's yes, since a damaged vault can answer it too.
