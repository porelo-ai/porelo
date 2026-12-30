# Agents

An agent is **its own native binary and its own package**. Porelo finds it by
scanning a directory and talks HTTP to it over a Unix socket. Nothing in Porelo names an agent,
and nothing lists them — an agent installed after Porelo shipped works with the
binary that is already there.

```
agents/
├── api/          porelo-agent-api       the agent contract; both sides link it
├── support/      porelo-agent-support   code the agent adapters share
└── stub/         porelo-agent-stub      → the agent the acceptance suite drives
```

The three modules here: [api](api/README.md), the contract, [support](support/README.md), the code the agent
adapters share, and [stub](stub/README.md), the agent the acceptance suite drives.

**Every shipped agent lives in its own repository**, building against the published
contract, releasing on its own cadence, with this repository containing no reference
to either:

| Agent | Repository |
|---|---|
| Claude Code | [porelo-claude-code](https://github.com/porelo-ai/porelo-claude-code) |
| Pi | [porelo-pi](https://github.com/porelo-ai/porelo-pi) |
| Oh My Pi | [porelo-omp](https://github.com/porelo-ai/porelo-omp) |

The stub stays. Without an agent in the tree the acceptance suite would have nothing
to drive, and a suite that cannot run is one that quietly stops being maintained.

```
$ porelo agents
no agents installed. Looked in:
  $XDG_DATA_HOME/porelo/adapters
  /usr/libexec/porelo/adapters

$ sudo apt install porelo-agent-claude
$ porelo agents
NAME         BINARY           LABEL                  FROM
claude       claude           Claude Code            /usr/libexec/porelo/adapters/claude/adapter
```

No rebuild. No re-sign. The `porelo` binary contains no occurrence of the string
`claude` — checkable with `strings`.

An agent developed outside this repository needs nothing from it but the
published `porelo-agent-api`.

## Onboarding a new agent

Six files, none of them outside this directory except two lines of `pom.xml`.

Start with a `README.md` in the new directory whose first line links the upstream
project — the exact repository, and the npm package or download URL the build
installs. Names are not unique in this field, and an agent that only says "Pi" or
"Codex" cannot be told apart from the fork next to it.

### 1. `agents/<name>/pom.xml`

Copy an existing one. Depend on `porelo-agent-api`, `porelo-wire` for `Json` and `porelo-wire-adapter` for the
describe types (`AdapterDescription`, `FunctionNotSupported`); the generated contracts and their HTTP transport,
`porelo-contracts-adapter` and `porelo-contracts-http`, come along with them. `porelo-agent-support`, which builds
against the agent API and `porelo-wire` alone, may join them for the code the agents share, as may `porelo-agent-wire`
from [porelo-adapters](https://github.com/porelo-ai/porelo-adapters) for the wire protocol. These are the agent's
allowed production dependencies. This repository also publishes `porelo-acceptance-kit`, `porelo-bom`,
`porelo-build-api`, `porelo-ecosystem-api`, `porelo-ffm-check` and `porelo-cpu-check`, making
ten published artifacts; the acceptance kit is test-only for an agent. **Do not add a dependency on another agent**
— the build will reject it.

Declare **two** things:

- **its own `<version>`**, not Porelo's. This is the package version, and it is
  what makes the agent releasable on its own schedule. Porelo's dependencies still
  resolve because the root POM pins them with `${porelo.version}` rather than
  `${project.version}` — a parent's `${project.version}` is interpolated against
  the module that inherits it, so it would resolve to *your* version and find
  nothing.
- **`agent.cli.version`**, the CLI version this agent installs.

### 2. `agents/<name>/src/main/resources/agent/<name>.yaml`

The definition. Everything that is data lives here:

```yaml
name: example                 # must match the directory and the class below
label: Example
binary: example-cli           # what it is invoked as inside the container

git_identity:                 # commits are attributed to the agent, not the operator
  name: Example
  email: noreply@example.com

headless:                     # the agent's own spelling of the common ideas
  prompt_flag: "-p"
  model_flag: "--model"
  max_turns_flag: "--max-turns"
  verbose_flag: "--verbose"
  output_format_flags: ["--output-format", "json"]

session:
  supports_resume: true
  resume_flag: "--resume"
  opening_flag: "-i"                # optional; how an attended session takes an opening text: "" as its
                                    #     last argument, else the one flag it follows. Absent, only an agent
                                    #     whose prompt_flag is "" takes one, positionally; others refuse it
  session_id:                       # optional; where it names the session it runs
    record: { type: system }        # an unattended run: the record naming it ...
    key: session_id                 # ... and its field holding the id
    directory: ".example/sessions"  # an attached agent: its session files, absolute or under its home ...
    suffix: ".jsonl"                # ... ending in <suffix>; in the newest, the first record above names
                                    #     the session, else its name without <suffix> does
    file_record: { type: session_meta }  # optional; a session file's own record, when not a run's ...
    file_key: payload.id            # ... and its field holding the id
  ready_marker: "Ready for work."   # text shown once at work, attached, having asked nothing
  ready_within_seconds: 60          # optional; the kit's default is 120
  waiting:                          # optional; what waiting for a person looks like here
    screen:                         # the attached agent's own screen, as tmux draws it
      - contains: "Do you trust this folder?"   # one line, matched without regard to case
        in_last_lines: 5            # optional; the last N non-empty lines, else the whole screen
        for: "trusting the folder"  # optional; what it waits for, as a person reads it
    not_its_screen:                 # optional; a pager or viewer open over the agent
      - contains: "(END)"
        in_last_lines: 1
    last_message:                   # optional; where a finished unattended run's last message is
      record: { type: result }      # the last record whose fields have these values
      text: result                  # and the field of it holding the text
      # part: { record: { type: text }, text: text }   # optional; when that field holds a list of
                                    # parts, the parts that are text and their text field, joined by a newline
  at_rest:                          # optional; what its screen shows when it waits for its next turn
    shows: ["bypass permissions on"]               # text that must all be on the screen
    lacks: ["esc to interrupt", "Esc to cancel"]   # text that must none be on it
  wake_command: ["/usr/local/bin/example-take", "{line}"]   # optional; hands the agent a line of Porelo's

subagents: count              # optional; off (the default) or count: what the adapter can enforce

instructions:                 # optional; how the agent takes standing instructions from a file
  arguments: ["--append-system-prompt-file", "{file}"]   # {file} is where the file's path goes

effort:                       # optional; how the agent takes a reasoning effort, and which
  arguments: ["--effort", "{effort}"]   # {effort} is where the value goes; a config line works
                                        #     too, e.g. ["-c", "model_reasoning_effort={effort}"]
  values: [low, medium, high]   # the values it takes, in its own words and order; Start's
                                #     effort is one of them, absent passes nothing; quote
                                #     "off", "on", "yes", "no": YAML reads them bare as booleans

models:                       # optional; the agent's own model menu, per provider
  example-provider:
    - {id: large, name: Large Model}
    - {id: small, name: Small Model}

login:
  arguments: ["auth", "login"]
  flow: paste-code             # optional; paste-code, device-code or loopback
  documentation: https://example.com/sign-in

commit_trailer:               # optional; the command that prints its commits' trailer lines
  arguments: ["/bin/sh", "/usr/local/bin/example-trailer"]   # absolute first element

usage:                        # optional; the requests porelo observes for usage, and how it asks a stream for it
  paths: ["/v1/example", ":generate"]      # path suffixes, each starting with / or :
  rewrite:
    - path_suffix: /v1/example             # one of paths
      when_stream: true                    # only a request whose body says "stream": true
      set: {options.include_usage: true}   # dot-separated object keys, any JSON value
  headers: [retry-after]                   # response headers read-usage receives; none that carries a credential

provider:
  dialect: openai               # wire format the agent speaks, or 'native'
  endpoint: url                 # required when brokered; 'socket' or missing is refused
  token_env:
    oauth: EXAMPLE_OAUTH_TOKEN
    _default: EXAMPLE_API_KEY
  base_url_env: EXAMPLE_BASE_URL
  adds_path: false              # optional; true when the agent adds the dialect's path itself
  # knows: [anthropic, openai]  # only beside 'dialect: native'; the providers it recognizes by name

allowed_domains:              # what the shield and the resolver must permit
  - api.example.com

install:                      # what the image build fetches, pinned and verified
  version: "1.4.0"
  artifacts:
    - url: https://example.com/releases/1.4.0/example-cli-linux-amd64
      sha256: "…64 lower-case hex…"
      target: <the-task-accounts-local-bin>/example-cli
      mode: "0755"
      # owner: root               # optional; root or agent (the default): who installs it
  as_root: |                  # anything else; shell, unavoidably
    RUN mkdir -p /opt/example && chown agent /opt/example
```

**`provider.endpoint` must be `url` for a brokered provider.** Every task reaches its credential broker at a host
address, and Porelo mounts or binds no socket for an agent. A definition whose `provider` declares a `dialect` and
sets `endpoint: socket` or leaves `endpoint` out is refused with a message naming `url` and `base_url_env`. A
`provider` block with only `token_env` is not brokered and stays accepted.

`login.flow` declares how the person authorizes the sign-in. `paste-code` opens a page and asks the person to
paste the returned code into the sign-in; `device-code` asks them to authorize the displayed device code in a
browser. `loopback` needs a browser redirect to a local listener and is refused when `SSH_CONNECTION` is set,
before the vault is asked or a login image or container is started. It runs on the person's own desktop.
Any other value is refused naming `login.flow`. An omitted flow keeps the older sign-in behavior, over SSH too.
Porelo leaves `BROWSER` unset and keeps the URL-printing browser shim. Measure the adapter's flow before declaring
it. `porelo agents --json` reports each agent's `flow` with the declared spelling, or `""` when undeclared, so an
interface can show the corresponding sign-in hint.

**`commit_trailer.arguments` is how an agent's commits get their trailer.** Porelo's one `commit-msg` hook runs
this command, as given and with no shell of its own, as the committing agent user in the repository's top directory,
with the commit's environment and the commit message file's path appended as the last argument, within 30 seconds.
The command only reads that file and prints trailer lines, `Key: value` one per line, on standard output, such as
`Assisted-by: <tool>, <model>`; the hook applies them, replacing a trailer of the same key. A non-zero exit, a
command that takes longer, a line that is not `Key: value` and a key starting with `Porelo-` each refuse the commit.
A commit made as root runs no command. The first element must be an absolute path inside the task container, the
list must not be empty, and no argument may hold a control character such as a line break; a definition that breaks
any of these is refused when read. Absent, the agent adds no trailer. Porelo names the hook in the task's system git
configuration (`core.hooksPath`), so in a task it replaces the repository's own hooks; an agent sets no
`core.hooksPath` and no hook of its own. Over the agent API the field is `commitTrailerArguments`.

**`usage` declares which requests porelo observes for usage, and the one rewrite that asks a stream for it.** Porelo
reads no provider's format. After an observed POST's answer ends, it hands the request's path and query with every query value removed, its body as
sent upstream (after any rewrite, decoded) and the answer's event blocks, or the whole body of an answer that was not
streamed, to the agent's optional function `read-usage`, which answers the usage in Porelo's own record, or none for
an answer it does not read. Porelo frames the answer, bounds it (1 MiB a block or body, 16 MiB a stream), and keeps the
time, agent, provider, credential, status and how the answer ended; an overflow, a lost chunk, an absent or late
adapter, or an answer out of shape records usage unknown with one warning line naming the adapter, and never touches
the relay. One call carries at most 3.75 MiB encoded (the interface's 4 MiB message limit less a margin): the request
goes as an empty string, never cut, when it would pass that, and the answer's events passing it alone leave usage unknown.
The call is made over a connection of its own, and one that failed or ran late is followed by a new connection. A name,
model or finish reason an adapter reports is at most 256 characters without a control character. A
`rewrite` sets JSON members of a POST request's object body before it goes upstream (a missing object on the path is
created); a request that holds every value already, whose body is no JSON object, or that is over the bound goes as it
came. Each `path_suffix` is one of `paths`. An agent without the section has no request observed. An agent written in
Java may declare it in code with `YamlAgent(String name, UsageDeclaration usage)` instead, never in both: a file with
the section beside a Java declaration is refused at load, naming the agent. Over the agent API the field is `usage`.

**`read-usage` also tells Porelo that a usage limit is reached.** The call carries the answer's HTTP status as the
provider sent it (a 429 stays 429 where Porelo withheld the body) and the response headers `usage.headers` names, by
lower-case name; no other header reaches the adapter. A header that can carry a credential or a session is refused
when the definition is read: `authorization`, `proxy-authorization`, `cookie`, `set-cookie`, `x-api-key` and any name
ending in `-key` or `-token`; at most 16 names. The adapter answers `limitReached` true when the answer says the
agent's limit for this credential is reached, told by the status, the declared headers and the error object only,
never by generated text, and `limitResets` with the reset time, ISO-8601 in UTC ending in `Z`, where the provider names
one; a spent paid balance (a 402, `insufficient_quota`) counts as reached and names no reset. It never answers
`limitReached` false: an answer that says nothing of a limit leaves it absent.

Porelo keeps each limit in the account's state (`usage-limits/` under its state directory), one record per agent,
provider and credential, named by a digest of the three, holding the names, the model asked, since and until and
nothing of the answer. A limit stands until its reset, capped at eight days, or for an hour where none was named; an
answer still limited after that records it again. Only a positive answer clears it before: status 2xx, read whole,
complete and without an error, of the same agent, provider, credential and model, begun after the limit was written,
so a late success never clears a newer limit. `porelo` List and Watch name the agents and providers whose limit
stands as `usageReached`, empty on a fresh account and absent only when the records cannot be read; an agent whose
describe leaves out `read-usage` (`porelo agents --verbose` shows its functions) never reports a limit.

**`models` is the agent's own menu, keyed by provider.** Each provider names a non-empty list of
`{id, name}` entries, preserving provider and model order. Provider names follow the provider definition's name
rules; ids must be non-empty and unique within their provider, and both fields must be text. Unknown members and
malformed sections are refused, naming the member. Quote values YAML would read as numbers or booleans.
`porelo agents --verbose` prints these lists per provider. The daemon's `Models` uses the selected agent's list for
that provider when the provider gives no list or its ask fails, including with a shut vault; a provider list wins.
It answers `from: "agent"`, each `name` as `label`, and no `efforts`, so clients offer the agent's efforts. This
static list makes no request, needs no vault unlock, and is neither cached nor limited per minute.

**A digest is required.** The fetch and the check are generated into one `RUN`
with `set -e`, so a mismatch fails the layer and nothing is installed — verified
against a real container: correct digest installs and runs, wrong digest exits 1
with `sha256sum: FAILED`.

Where a publisher offers no digest, say so rather than dropping the field:

```yaml
    - url: https://example.com/install.sh
      unverified: true
      reason: "the publisher offers no digest"
      target: <the-task-accounts-local-bin>/example-cli
```

An artifact marked `unverified` with no `reason` is rejected. A gap that has to
be written down is a gap somebody notices; a missing field is a habit.

**`owner` says who installs an artifact.** `agent`, the default, fetches it as the agent's user,
after `USER agent` and before `as_agent`, as every definition did before the key. `root` fetches it
as root, with the same digest check, at the start of the root part - before `as_root`, so a root
fragment can unpack it. Any other value is refused, and so is a root artifact whose target is
`/home/agent` or below it: a file the agent's directory holds is the agent's to replace, whoever
owns the file. An agent's binary belongs in a root-owned place, so that what the agent writes
during a task never picks what Porelo starts as that agent next time.

**A tool that is a tree of files ships in the agent's own package** instead, under
`packaged`, and is copied into the image rather than fetched:

```yaml
  packaged:
    - source: example/tree.tar.gz   # beside the agent's binary; or an absolute path
      target: /opt/example
```

A relative `source` is read beside the agent's `adapter` file, so a copy of the agent in
one account's `$XDG_DATA_HOME/porelo/adapters/<name>` ships its own tree, and `..` is
refused. **A declared tree that is not there refuses the task**: an image built
without it would start a task with no tool in it.
`porelo agents --supply-chain` lists every artifact and marks the unverified ones,
so an audit reads the roster rather than the build logs.

**`ready_marker` is what a check of the agent waits for**, attached, to prove it reached work
with nothing asked first. The acceptance kit's step *"the … agent reaches work without being asked
anything"* types nothing and waits for this text, within `ready_within_seconds` or the kit's
default. Declare about four times your measured time to the ready screen, counted from the session
existing; the kit refuses a bound above 120 s, and the N of *"... ends within N seconds"* likewise.
Any question before it - a trust dialog, a login, a setup wizard - blocks it, so the step
fails the day a release adds one, including one nobody has seen. An agent whose ready screen has no
stable text declares none, and the step then fails saying it cannot tell. `porelo agents --verbose`
shows what each agent declares.

**`session_id` is how a task that comes back continues its conversation.** Porelo records the
session a task's agent was running - from an unattended run's records, or from the agent's own
session files when an attached task stops - and starting the task again passes `resume_flag` and the
id, and says it did. An agent that declares nothing starts fresh and says so; nothing is guessed. It
needs `supports_resume`. A session id is an identifier, not a credential, so it may be on a command
line; it is kept with the task and forgotten when the task is removed.

**A field may be named by a dotted path** - `payload.id`, `item.type` - of at most four segments of
letters, digits and underscores, each through a mapping, for an agent that writes a value below the
top level of a record; this holds for every record's fields, `key`, `file_key` and `text`. A name
without a dot is a top-level field.

**`waiting` is how Porelo tells a person the agent is waiting for them**, read from outside and
never by a rule of Porelo's own. For an attached task Porelo reads the screen tmux draws every few
seconds, and a `screen` rule that matches makes the task read as *waiting*. A `not_its_screen` rule
that matches - a pager open over the agent - keeps the last reading rather than reporting on the
pager. For a finished unattended run, `last_message` names the record whose text is shown as what it
said last. An agent whose message is a list of parts - its thinking, its text, its tool calls - names that list as
`text` and its text parts with `part`; only those are said, in order. A `record` value matches as YAML types it:
`is_error: false` matches the boolean false, `num_turns: 3` the number 3 (also written `3.0`), and a quoted
`"false"` only the text; a list, a mapping, a date, `null` or a number past a double is refused. The same holds
for `part`'s and `session_id`'s records. Rules are literals, not expressions, and bounded when the manifest is read: at most 16 per
list, 200 characters each, 50 lines of region; a declaration past them is refused. An agent that
declares nothing is shown as *cannot say*, never as *not waiting*. A declaration read for a day
without matching once is shown as *unproven*: the wording probably changed with the agent's version.
Prove it in the agent's own repository, at the version it pins, with the kit's *"porelo shows the …
agent in task … waiting for a person"* after driving the agent to a question - and *"… not waiting
for a person"* while it works.

**`at_rest` is when a message or a file may wake the agent.** When a message names a task whose agent rests at its
prompt, or a file arrives in its `/porelo/files`, Porelo types one line of its own into its terminal saying so - only
while the screen matches `at_rest`, and never while a `waiting` rule says a question to a person is open, since the
line would interrupt its work or answer the question. **An agent is typed into only when it declares both**: one
with `at_rest` and no `waiting` rule cannot say when a question is open, so it is never woken and finds what arrived
when it looks, as its guide tells it. **The rest must hold:** the screen is read twice, about a second and a half
apart, and both must match. **The line must leave the input box:** a screen that still matches `at_rest` a moment
after the line was typed means the agent took the Enter while it drew something; Porelo presses Enter once more and
says so in its journal, and a line still standing after that is said as not delivered and only submitted, never typed
again, at the next try. `shows` and `lacks` may not both be empty. The values above are
Claude Code's own: each agent declares what its screen shows, measured at the version it pins. The same reading
makes `task status` and `task list` say an attached agent is `at rest` or `working`; an agent without `at_rest`
stays `unknown` there.

**`wake_command` is how the agent takes that line without its terminal.** A line typed while a person writes in the
agent's input cuts their text in two, and its Enter sends it. An agent that can be told something another way names a
program and its arguments, the first an absolute path in the container and exactly one element `{line}`, where the
line goes as one argument; no shell reads it. Porelo runs it as `agent`, inside the task's profile, with the
container's own variables and no standard input, at the same rest that `at_rest` and `waiting` describe. A session's own
variables are not there, so the program finds the running session itself. **Exit code 0 says that the line was handed
over**, not that the agent read it, so a program that cannot be sure ends with another code. After any other code, or
none within 10 seconds, the message stays untold and the next pass tries again; the line is never typed instead, and it
can arrive twice when the answer came too late. Porelo's journal gives the exit code, never what the program printed.
An agent that names none is typed into as above.

**`instructions` is how a task's agent is told what Porelo gives it there.** Porelo writes one guide - `/porelo/files`
and what arrives there, the builds of its pushes, and its mailbox where it has one - to `/run/porelo/guide/README.md`,
read-only in the task, and adds these arguments, with the guide's path for `{file}`, on every way of starting the
agent - attended, unattended, continued - behind whatever turns its prompts off. A task made before this version
has its mailbox's guide, `/run/porelo/mail/README.md`, instead, and an agent that declares nothing is not told. The flag is the
agent's own, so it is declared, never guessed. The guide is the same for every task of one Porelo version, so a
provider that caches a prompt by its beginning keeps caching it.

**`subagents` is what the adapter can enforce of the subagents a task allows.** A task gives one number, 0 by
default for none, 1 or more for the most subagents its agent may run at the same time inside the task; the adapter
receives it as `subagents` in `RunRequest` and in `SetupContext` (the parameter `subagents` of `BuildCommand` and
`ContainerSetup`, always sent; anything but a whole number from 0 up is refused by `AgentServer`, never rounded)
and turns it into the agent's own switch, a flag, a setting or a file. `off` says it
can only switch them off, so only 0 is held; `count` says it bounds the number at once. A definition without the key
is read as `off`, and a task asking for more than the definition declares is refused before it starts, naming the
agent. Write `off` unquoted or quoted; YAML reading it as `false` is the same declaration. Declare `count` only once
the adapter holds the agent to it, measured at the version it pins.

### 3. `agents/<name>/src/main/java/org/fuin/porelo/agent/impl/<name>/<Name>Agent.java`

```java
public final class ExampleAgent extends YamlAgent {
    public ExampleAgent() {
        super("example");
    }
}
```

That is the whole class, unless the agent needs behavior the definition cannot
express — see *When YAML is not enough*.

### 4. `agents/<name>/src/main/resources/META-INF/services/org.fuin.porelo.agent.api.Agent`

One line: the fully qualified class name. This is how `ServiceLoader` finds it,
and native-image resolves it at build time with no metadata of any kind
(verified, spike S9).

### 5. A `main`, and the native profile

```java
public static void main(String[] args) {
    AgentMain.run(new ExampleAgent(), args);
}
```

Copy the `native` profile from `agents/stub/pom.xml` and change the image
name. The binary answers three modes: `serve <socket>` for Porelo, `describe`
for a human — `adapters/example/adapter describe | jq` is what to reach for when
Porelo will not use an agent that looks installed — and `definition`, the agent's definition as JSON.

### 6. `agents/pom.xml`

One `<module>` line, and only so this repository builds it. An agent maintained
elsewhere skips even this.

Nothing in `core`, `app`, or any other agent changes, and there is no file
anywhere that lists agents.

### 7. `agents/<name>/README.md`

The one piece of documentation an agent must ship, because nothing else can hold
it: **which credentials the agent accepts, and where an operator gets each one.**

Porelo cannot answer that. It knows the variable a credential goes in, because the
definition declares it, and `porelo agents --verbose` prints what an agent needs to
reach — but the difference between an API key and a subscription token, which
console issues it, and which `--credential-type` matches, is knowledge about a
vendor. Put it beside the vendor's adapter, not in Porelo's own documentation,
for the same reason the code lives here.

[porelo-claude-code](https://github.com/porelo-ai/porelo-claude-code)'s own README is the
worked example — it left this repository with the adapter it documents. Cover at least:

- each credential kind, the `--credential-type` that selects it, and where to get
  it
- what the container actually receives, and what it does not
- how to bump the pinned CLI version and digest
- what to check when authentication fails — the `request` lines in `vault.log`
  distinguish "the provider rejected your key" from "the agent never used the
  proxy", and those have completely different fixes

### The build every agent repository carries

**An agent repository builds, publishes and then proves the published packages on rented
machines.** Three jobs, and the third is the one that is easy to leave out and the only one that
answers the question an operator actually has:

- **build** — unit tests, the native binary, the `.deb` and the `.rpm`. On a pinned
  `ubuntu-24.04` runner, never `ubuntu-latest`: a native image links glibc dynamically, so it must
  be compiled against the oldest glibc it has to run on. 24.04 is not a machine Porelo runs on -
  it needs podman 5, which 24.04 does not ship - but it is where the binary is compiled, because
  one built there starts anywhere a newer Porelo does.
- **publish** — the packages to Artifactory, and a check that they are *indexed* rather than
  merely stored. A `.deb` uploaded without `deb.distribution`, `deb.component` and
  `deb.architecture` is accepted and never appears in the index, with no error anywhere.
- **acceptance** — a matrix of `ubuntu` and `fedora` on rented Hetzner machines, installing
  **from the package repository** rather than from a build tree, driven by `porelo-machines acceptance`
  from `porelo-buildtools`. Ubuntu **26.04** and Fedora 44: the two differ in package format and security
  module, and both have podman 5. The server is destroyed in a `finally`, and `porelo-machines sweep --mine`
  deletes what a killed run left.

Everything before the third job proves the code is right; only the third proves that what an
operator installs is right, and the two have been different before - a package carrying a stale
binary, a package whose dependency would not resolve. Its tier-2 half needs a real credential and
is skipped without one, so a fork or a revoked key loses coverage rather than turning the build
red with no information.

### What you do *not* have to write

No native-image metadata. `ServiceLoader` classes are resolved by native-image on
its own, but the resources those classes read are not — an unregistered
definition means the agent is discovered and then fails to construct, with
`No agent definition at /agent/<name>.yaml`. `porelo-agent-api` registers the glob
`agent/*.yaml` once, and resource registration is a pattern over the whole
classpath, so it covers every agent that will ever exist.

## When YAML is not enough

Override a method on `Agent`, **in your own module**, and name its function in `describe()`:

| Method | Without an override | Override when |
|---|---|---|
| `credentialExtractor()` | not served | the login credential is not a dotenv variable or a JSON field |
| `logFormatter()` | not served | the agent emits a structured stream worth rendering |
| `ended(String line)` | not served | the agent's output says how its run ended (finished, or an error and whose), so `task status` can say it |
| `toolEvents(String line)` | not served | the agent's output shows its tool calls, so a task's record can hold them |
| `imageLayer()` | not served | the build needs more than fragments |
| `headlessCommand(RunRequest)` | abstract | always: call the shared builder unless the command line is genuinely a different shape |

`EnvFileExtractor` and `JsonFieldExtractor` in the agent API already cover most
credential layouts. Reach for an override only when they do not.

Porelo asks `ended` line by line from the end of the task's log, once the log has been quiet for a while; the first
line answered for is how the run ended.

`ToolEvents(lines)` (optional function `tool-events`) answers, for a batch of lines of an unattended run's output, one
`ToolEvent` per moment of a tool call: `line` (the line's index in the batch, set by the server), `id`, `phase`
(`START` or `END`), `tool` (the agent's own name), `kind`, `command`, `background`, `jobId`, `at`, `name`,
`parent`, `durationMs` and `usage`. `kind` is the
closed set `shell`, `edit`, `read`, `search`, `web`, `sub-agent`, `mcp` and `other`; a tool the agent does not know is
`other`, never left out. A line arrives whole, however long, up to the 4 MiB one request may have. The mapping is per
line and holds no state: Porelo joins a start to its end by `id`, and a
background job's start and end by `jobId`, its end then the job's end. `command` is a shell call's whole command line
as the stream gives it, never masked by the agent, since Porelo masks it before anything is stored. `at` is the
stream's own time where it has one; without it Porelo stamps the line's arrival. `name` is, for a `sub-agent`
start, the name the sub-agent was given, such as the id of the issue it works on; `parent` is the id of the
sub-agent call a call ran under (in Claude Code's stream, `parent_tool_use_id`), absent outside any sub-agent. `durationMs` is, on an `END`, how long the
call took in milliseconds as the stream says, a whole number from 0 up; Porelo takes a time the stream does not give
from it before it stamps a line's arrival, so a burst of lines read together still spans the call's true time.
`usage` is, on a `sub-agent` call's `END`, the tokens the sub-agent spent as the stream counts them (`input`,
`cacheRead`, `cacheWrite`, `output`, `reasoning`, each a whole number from 0 up and left out where the stream gives
none); an agent whose stream says nothing leaves it out, never zero. Porelo takes a sub-agent's first end's
`usage` alone. An event whose `durationMs` or token count is no whole number from 0 up is no event. An agent that leaves the function `tool-events` out is never asked, and Porelo records that it cannot say, never that no tool ran.

**Never** add a branch outside your module that tests an agent's name. That is
the failure this structure exists to prevent: the next agent falls into the
`else` and is quietly wrong, with nothing to indicate it.

## Packaging

Every agent gets a `.deb` and an `.rpm` from the shared `dist` profile in
`agents/pom.xml`. **You write no packaging configuration** — declare the module's
`<version>` and `agent.cli.version`, and the rest follows:

```
mvn -Pnative,dist verify
  → target/porelo-agent-claude_1.0.0~SNAPSHOT_amd64.deb
  → target/porelo-agent-claude-1.0.0~SNAPSHOT-1.x86_64.rpm
```

Both install the program as `/usr/libexec/porelo/adapters/<agent.name>/adapter`: one directory per
adapter, named by the agent, which `dist/package-check` proves in a clean Debian and Fedora. The
package's own name is free (`porelo-agent-<name>` by convention), and the directory may hold anything
beside `adapter` - a tree, a bill of materials - which Porelo never reads: it runs only `adapter`. The
directory's name must equal the `adapter` name the program's describe gives, or it is listed as refused
by name. No post-install script runs: installing the package is the whole integration.

An account tries its own build without root by putting it at
`$XDG_DATA_HOME/porelo/adapters/<name>/adapter`, which wins over the packaged one of the same name;
`porelo doctor` names both. A program left in the directories agents were found in before
(`agents/`, `agents.d/`) is not found; `porelo doctor` names it with the command that moves it.
`porelo agents` names an adapter whose describe is refused, and why.
The `adapter` file must be a regular file its owner may execute, and neither it nor its directory may be
writable by others; a link must not leave the `adapters` directory. One that is none of this is named by
`porelo agents` and `porelo doctor`, and still hides the packaged one of its name.

**The package version is the agent module's own version**, and nothing else.
Porelo's release line does not appear in the artifact — that is the point of
shipping agents separately. An agent released against an unchanged CLI is still
an upgrade, which a version keyed on the CLI alone could not express.

The **CLI version lives in the description**, so the package still answers what
an image build will fetch:

```
$ dpkg -l | grep porelo-agent
ii  porelo-agent-claude  1.0.0~SNAPSHOT  amd64  Porelo agent for Claude Code 2.1.236

$ dpkg -s porelo-agent-claude | grep ^Description
Description: Porelo agent for Claude Code 2.1.236
```

`agent.cli.version` is written once, in the agent's `pom.xml`, and filtered into
its `agent.yaml` and the package description. Bumping a CLI is that line plus the
new digest — and the module `<version>`, since the package contents changed.

Snapshot builds render as `1.0.0~SNAPSHOT`, because `~` sorts *below* everything
in both Debian and RPM ordering. Left as `-SNAPSHOT` it would sort above the
release and `apt` would refuse to upgrade from a snapshot to the real thing.

## What an agent describes

An agent answers `Describe` of the contract `Adapter`, as every adapter does: its `adapter` name and the `services` it
offers, each with its contract, its version as one text such as `8.0`, the functions it serves and the credential
kinds it takes. An agent offers one service, `agent`, contract `Agent`, version 8.0; the contract is
`AgentContracts.AGENT` in the agent API. `<agent> describe` prints the same answer as JSON, and `<agent> definition`
prints the agent's definition, which the describe no longer carries (the call `Definition` answers it to Porelo).

| Function | Mandatory | Kit method |
|---|---|---|
| `definition` | yes | `definition()` |
| `build-command` | yes | `headlessCommand(RunRequest)`; `HeadlessCommandBuilder.build(definition(), request)` is the shared builder |
| `extract-credential` | no | `credentialExtractor()` |
| `find` | no | `finder()` |
| `container-setup` | no | `containerSetup()` |
| `format-log` | no | `logFormatter()` |
| `ended` | no | `ended(String)` |
| `tool-events` | no | `toolEvents(String)` |
| `image-layer` | no | `imageLayer()` |
| `headless` | no | `headless()` |
| `read-usage` | no | `readUsage(String, String, boolean, List<String>, int, Map<String, String>)` |

An agent states its describe in `describe()`; no reflection finds the methods it overrides, so a native image needs no
metadata for it. A mandatory function is an abstract method. An optional function is a default method that throws
`FunctionNotSupported(function)`; the kit's server answers `NotSupported(function)` for a function the describe does
not name, without calling the implementation. Where the definition supplies the answer, an agent calls the helper
itself: `CredentialExtractor.none()`, `Finder.cannotSay()`, `ContainerSetup.none()`, `LogFormatter.plain()`,
`definition().imageLayer()` and `definition().headless()`.

**A function is listed once, in its contract.** Each contract (`AgentContracts`, `EcosystemContracts`,
`ForgeContracts`) is generated in porelo-contracts from its source there: its functions, each with its minor and the
calls it covers, every call's request and answer, and the errors. The kit's server implements the generated server
interface, so a call the contract gains does not compile until it is answered, and it answers `NotSupported` for a
function the describe leaves out (`DescribedCalls`); Porelo calls the generated client, after
`AdapterDescription.requireCall`. Each call is `POST /<contract>/<call>` with the request as its JSON body.
`AgentRecords` in the agent API turns the types an agent builds, which check what Porelo does not trust, into the
generated records and back, and `AgentRecordsTest` fails when the two hold different members. A definition with a
member of a wrong type is refused by that member's name; one finding or tool event out of shape is left out alone.

**Porelo refuses by name.** Before it calls anything, Porelo checks the describe against the contracts it speaks and
refuses an agent that names an unknown contract or a major other than 8, a minor above Porelo's (`AdapterTooNew`), a
function the contract does not know at the minor it describes, or that lacks a mandatory function. An agent of major 8
at a minor at most Porelo's is accepted, so an older agent goes on working; a describe whose version is a whole number
is of an older form, and is refused with the contract and both versions. The refusal names the program, the service
and the point. Porelo calls no optional function the describe leaves out: what an agent finds of itself says which
function of which program is missing, and a run's end or tool calls are left unsaid. An agent that does not serve
`format-log` has its lines shown as they are, and one that does not serve `container-setup` gets no file placed and
starts, attended or not. A credential of a kind the describe's `credentialKinds` leaves out is refused by name before
it is lent to the agent, and one the agent reads of a kind it does not name is refused before it is stored. `porelo
agents --verbose` shows each agent's services, contracts, versions as major and minor and functions.

**The version is the contract's major and minor, `AgentContracts.AGENT.major()` and `minor()`.** A breaking change
raises the major; an additive one (a new optional function or member) raises the minor, and an agent
built against an older minor goes on working. Porelo's `.deb` and `.rpm` provide `porelo-agent-protocol` at exactly
the major (`Provides: porelo-agent-protocol (= 8)` on Debian,
`porelo-agent-protocol = 8` on Fedora), and an agent's package requires it at exactly its own version - on Debian
`Depends: porelo-agent-protocol (= 8)`, on Fedora `porelo-agent-protocol = 8`; no rich dependency, which the rpm
plugin the adapters build with refuses. The packages carry no minor: what a minor too new for this Porelo means is
said by the describe's refusal.

### Changing a contract

The contracts follow **Semantic Versioning** with a **major** and a **minor**: a change is minor only if it is
backward compatible for an adapter of the version before, and major otherwise. A contract is changed in
porelo-contracts, whose source states its version once; a minor starts at 0.

- **Raise the major** for a removed or renamed method, field, type or error, a changed type or enum, a changed field's
  optional marker, a new mandatory field, or a new mandatory function; and in the function table for a function
  removed or renamed, an optional function made mandatory, a method moved between functions or a changed minor of one.
  A new method in an existing function also needs a new major: an older adapter can already advertise that function
  without serving the new method.
- **Raise the minor** for a new optional request or reply field, a new type or error, or a new method exposed only
  through new optional functions, or a mandatory function made optional. Each new optional function names the minor
  that added it. A comment or a change of declaration order changes no contract.
- **Backward compatibility is judged by two more tests the check cannot run, so the author does.** A new optional
  request field is minor only when an adapter that ignores it still answers correctly; a behavior an older adapter
  would silently skip is a new optional function at the next minor, so the describe says whether the adapter knows it.
  A field Porelo needs in some state is mandatory. And removing Porelo's own fallback beside a new optional function
  changes what an older adapter gets, so that function needs a major. The [decisions](../doc/decisions.md) entry on a
  contract's major and minor classes every step so far by this rule.

The build of porelo-contracts compares each contract with its last released form and requires the version increase.

An adapter built later describes the **minor of the kit it was built against**, even when it serves only older
optional functions. Porelo accepts the same major with a minor at most its own, refuses another major or a higher
minor, and calls only functions the adapter describes. The package dependency above names the major.

**How long Porelo waits for an answer** is counted from a call's first byte
sent: 120 s for `ContainerSetup` and for `Format`, which is asked for a batch of
lines, 10 s for `Describe` and `Find`, and 30 s for any other call answered
once. A call past its bound fails and its connection is closed; an agent
declares no bound of its own. Since contract version 6 the start is `<agent> --limits <line> serve <socket>`.

`serve` ends when its standard input ends. Porelo holds the other end while it uses the agent's program and
writes nothing to it, so the program does not outlive a Porelo that was killed. Started by hand, it needs an
input that stays open.

## What an agent finds of itself

`Find(configDirectory)` answers what the agent's tool holds on this machine, so a start without
`--agent` can take the one the person already uses. `Agent.finder()` answers it, and an agent that
leaves the function `find` out cannot say. A finding is `configuration` or `sign-in`, with a path, and a sign-in says `SIGNED_IN`,
`NOT_SIGNED_IN` or `CANNOT_SAY`, whether `vault import` can take that route, and its provider and
kind where known. They come first the route the tool itself would use.

**Presence only, never a credential's value.** Every field is a closed set but the path and the
provider, there is no free text, and Porelo keeps only these fields. A finder reads only as far as it
must, and never runs a helper, starts the tool or reaches the network; every start asks again.

## When an agent will not start

A broken agent is reported against its own name and the others keep working —
one bad package must not make the machine look as though it has no agents.

```
$ porelo agents
claude       claude           Claude Code            …/adapters/claude/adapter
porelo: broken is installed but unusable:
       …/adapters/broken/adapter exited without becoming ready, saying: config file missing
```

A binary that died and one that hung are different problems, and the message
says which.

## Enforcement

`AgentIsolationTest` in `architecture-tests` runs three checks:

1. No class outside `org.fuin.porelo.agent..` depends on an agent implementation.
2. The command line and its areas see the agent API package and nothing else agent-shaped.
3. **No agent name appears as a string literal outside `agents/`.** ArchUnit
   reads types and members, not constant-pool literals, so this one is a source
   scan. It takes the list of names from the `agent/*.yaml` files themselves, so
   it needs no maintaining when you add one.

Rule 3 is the interesting one. It is what would catch the mistake the reference
implementation makes: `claude.yaml` there declares
`capabilities.log_format: claude-stream-json`, the roster parses it into a typed
field and carries it all the way to the code that needs it — and that code then
writes `if effective_agent == "claude"` instead of reading it. A new agent
declaring the same capability gets plain text, silently, with no error anywhere.
