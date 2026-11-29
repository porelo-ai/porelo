# Writing an ecosystem adapter

An ecosystem adapter recognizes one tool's settings, may look up the exact versions they request when a project file
is created, and returns the settings files that tool needs inside a task. It is a native executable installed
separately from Porelo and discovered at run time through the
[ecosystem API](https://github.com/porelo-ai/porelo/tree/main/ecosystems/api).

## Execution model and trust

An adapter runs on the developer's machine as the developer's account.

- **Network access:** Only `Resolve` opens a connection, and Porelo calls it only when a project file is created.
  `Describe`, `Detect`, and `Configure` open none.
- **No execution or writes:** An adapter never runs the project's code and writes nothing itself.
- **Contract boundary:** Porelo does not enforce these limits with a network namespace or a sandbox; install only
  adapters you trust with the files that account can read.
- **Environment:** The process starts with an empty environment. A process started for `Resolve` receives the
  person's proxy settings and nothing else.

## Installing an adapter

Install the executable under its ecosystem name, matching `[a-z][a-z0-9-]{0,62}`, in one of two directories (checked
in order):

1. `$XDG_DATA_HOME/porelo/ecosystems`, using its usual default when unset.
2. `/usr/libexec/porelo/ecosystems` for a machine package.

### Discovery and `describe`

- Discovery considers executable regular files only and sorts names within each directory.
- The first directory wins for each name, even if its adapter is broken. Remove or replace a broken local copy to
  use the packaged copy of that name.
- A broken adapter stays in the discovery answer with its name and refusal reason; the other adapters are still
  checked.
- Discovery invokes each executable with `describe` and reads a JSON object on standard output containing
  `protocolVersion`, `ecosystem`, and optionally `version` (the adapter's own release, omitted when
  `Ecosystem.version()` returns its default `""`; a non-string `version` is refused).
- `ecosystem` must equal the executable's file name.
- Limits: a description has ten seconds to finish and may contain at most 64 KB.
- Protocol compatibility: a version below `EcosystemProtocol.LOWEST` is refused; a newer version is accepted because
  Porelo asks only methods it knows.

### CLI commands and proposal drafts

- `porelo ecosystems --json` lists discovery as `ecosystems`, each entry holding `name`, `path`, and `refusal`
  (null when usable).
- `porelo project init CHECKOUT --json` asks every usable adapter to detect settings in the checkout and the
  account's home. It reports refused and unreadable adapters without stopping the others. An adapter that does not
  recognize the checkout contributes no findings.
- For existing readers, the JSON answer keeps `plugins` for discovery outcomes and `plugin` for the source of each
  finding and unplaced item.
- Detection saves no proposal, writes no checkout file, involves no daemon operation, and removes its temporary
  sockets after each call.
- With `--project`, the answer includes the project repository's revision; `--yes --base REVISION` files the
  repository row as one signed commit. Filing writes YAML anew, so comments do not survive and the answer
  retains the sources.
- With `--project`, the answer includes `entry` (the repository row for a project admin to add to the project's
  `project.yml`) and `by_hand` (image and egress findings kept out of that row). Porelo changes no existing project
  file; `--yes` is refused (`by-hand`) with that entry.
- Before making the draft, `project init` runs `Resolve` on each adapter using the shell's proxy settings. If an
  adapter cannot say, fails, or takes too long, its detected findings stand and `notes` says so. Any `run.<name>` or
  `env.<NAME>` the draft cannot hold is listed in `refused`.

The proposal groups findings by part and key, keeps every source for matching values, and leaves disagreements out
of the draft. Unknown findings, unplaced material, and tools without a generic rule remain in the answer. The
project reader checks the draft before printing.

| Key prefix | Placement in draft |
|---|---|
| `host.<host>` | Egress domains |
| `package.<name>` | Image installation lines |
| `run.<name>` | Image lines (see `Resolve`) |
| `env.<NAME>` | Image environment variable (see `Resolve`) |
| `credential.<id>` | Names a credential needed in the vault, never its value |
| Other tools | Comments for a person to place |

## At a first start

### Project naming and confirmation

- Running `porelo task start` with no project named, in a checkout on the `default` path with no `project.yml`,
  queries the same adapters and builds the same draft.
- The project is named `<repository>-project` (a project named like its repository would read that repository as its
  own, where no task works).
- A repository name over 32 characters is cut back to a whole word so a task beside the project still has 16
  characters of the container name's 64.
- Nothing an adapter found is written or opened until a person says yes at a terminal; the file is then written to
  the checkout and this machine's copy starts.
- The daemon's `FirstStart` and `ConfirmFirstStart` provide the same flow for an interface on the same computer.

### What the prompt shows

- Every `unplaced` item (with its adapter, file, and line) and host notes reach the prompt in `notes`, both at a
  terminal and through `FirstStart`; a tool's `note` stands beside it.
- A terminal prints one summary line (what was found and how many hosts and notes there are) and underneath only
  what bears on trust: each image line and each host named only by the checkout.
- `porelo task start --notes` prints every finding with its file and note, every host, and every note in full. These
  notes change nothing written and are not part of what confirmation covers.
- A value from no file (such as a tool's built-in default) carries its `note` in a draft comment; because it is
  written, it is part of what confirmation covers.

### Untrusted input and lookup

- Although an adapter runs no code and is bounded in time and size, its answer comes from a stranger's repository:
  the project reader checks it and a person reviews it before it counts.
- An unknown finding is shown with its `note` (which should state why and where, such as a parent POM absent from
  the local repository) and omitted from the written file.
- A `host.<host>` named only by the checkout and absent from any egress set is marked, and the confirmation prompt
  defaults to no.
- Where a file would be made, each adapter runs `Resolve` before the prompt: at a terminal with the shell's proxy
  settings, and through `FirstStart` with the interface's `proxy` field (the daemon holds no shell proxy).
- No lookup runs when a file already exists, with `--no-input`, `--yes`, or `--dry-run`, or without a terminal.
- Because fetched lines run as root during the image build, the prompt shows each line whole as `image line` and
  each variable as `image env`, including for a new file; both are covered by confirmation.
- An existing `.porelo.yml` in the checkout is allowed by the same confirmation, so each of its lines is shown as
  `your own file` and covered by confirmation.
- A failed lookup is reported in `notes`.
- Confirmation binds to the lookup that produced the prompt so what is written matches what the person read;
  confirming after that lookup is no longer kept triggers a new lookup, and a changed answer counts as a changed
  file.

## Implementing the contract

### Build and wire startup

- Build against `org.fuin.porelo:porelo-ecosystem-api` and `org.fuin.porelo:porelo-wire`, importing
  `org.fuin.porelo:porelo-bom` for their versions. Both use Apache-2.0, so an adapter may choose its own license.
- Implement `Ecosystem` and pass it to `EcosystemMain.run` from the executable's main method, which supplies
  `describe` and `serve <socket>`. Build the executable with GraalVM Native Image.
- Porelo starts an adapter as `--limits <line> serve <socket>`, passing its [time factors](limits.md).
  `EcosystemMain` parses `--limits` before the mode; an adapter built on an `EcosystemMain` that does not accept it
  fails at start.
- `serve` listens on the named Unix socket, prints `ready <socket>` after listening, and serves
  `org.fuin.porelo.Ecosystem1`. Porelo ends the process when it closes the client.
- The
  [published interface](https://github.com/porelo-ai/porelo/blob/main/ecosystems/api/src/main/resources/org/fuin/porelo/ecosystem/api/org.fuin.porelo.Ecosystem1.varlink)
  is the wire contract, implemented jointly by the API's server and client.

### `Describe()`

`Describe()` returns the protocol version, the ecosystem name, and, when present, the adapter's own version. Both
discovery and the running client's handshake check them.

- The interface only grows: optional additions let older adapters keep working.
- A method missing from an older adapter means it cannot say, never that it found nothing.
- A breaking change raises the lowest accepted version.

### `Detect(directory, home)`

`Detect(directory, home)` reads settings in the checkout and the person's home, returning `findings` and `unplaced`.
Do not execute a build file to learn what it would do.

- **Finding fields:** `part` (`TOOLS` or `RULES`), `key`, `value`, `file`, `line`, `origin`, `unknown`, and `note`.
- **Origins and paths:**
  - `YOURS`: path relative to home.
  - `CHECKOUT`: path relative to the checkout.
  - `MACHINE`: values from neither (such as a tool's default or a parent in a local repository); path may be
    absolute outside home, or empty with line zero when there is no file.
  - No path may contain `..`. `line` is zero when the file has no line for the value.
- **Unknowns, credentials, and unplaced material:** If a value cannot be read without running code, set `unknown` to
  true and leave `value` empty. Name a credential by its id only, never its value. Report material that cannot be
  placed as `unplaced` with its `file`, `line`, and `note`.

Three `RULES` keys carry what a first start's draft writes beside the image:

- `repository.<name>`: a repository the tool reaches, its value the URL. Declared as a tool repository of that name
  with its host in `egress`. The name matches `[A-Za-z0-9_-]` and is at most 64 characters. When a matching
  `credential.<name>` is also found and the broker can hold the URL, the entry names that credential: the task
  reaches the repository through its broker and `Configure` receives the broker's address. Once the draft is
  accepted, starts call `Configure` for these repositories with this adapter's block.
- `extension.<key>`: a text value written under `extensions.<adapter>.<key>`, dots nesting, for this adapter's
  `Configure` to read (`extension.mirrorOf.corp` becomes `mirrorOf: {corp: ...}`).
- `credential.<id>` (value is the id) beside `credential-kind.<id>`: `basic` (username and password),
  `header:<Name>` (token in that header, the name only), or `unsupported`. Its note says what to store in the
  Porelo-Vault. A value is never a secret.

### `Resolve(directory, home, findings)`

`Resolve(directory, home, findings)` looks up once the exact versions of what `Detect` read: the newest stable
release a project asks for, its download URL, and its digest. Porelo calls it only when a project file is created
(never for a start with an existing file), passing only this adapter's own `Detect` findings for that directory and
home. It returns `findings`, replacing them whole.

Two key prefixes are placed by prefix alone:

- `run.<name>`: Containerfile lines for `image.run`, joined in name order after the package lines. Only `RUN`, `ARG`,
  `ENV`, and a `COPY` from an image pinned by its digest are allowed (the same rule the project file is held to); a
  key whose lines break it is left out whole and the prompt says so.
- `env.<NAME>`: a variable's value for `image.env`. Names Porelo sets in every task (`PATH` and `PORELO_*` among
  them) are refused; link a tool's commands into `/usr/local/bin` instead.

Additional rules:

- **Disagreements:** If two adapters give one key different values, neither is written.
- **Environment and proxies:** The process starts for `Resolve` alone with `HTTP_PROXY`, `HTTPS_PROXY`, `NO_PROXY`,
  and their lower-case forms where set, and no other variable. Because a proxy address can hold a credential, an
  answer that repeats one is not used, and a proxy setting never appears in a finding, note, log line, or answer.
- **Timeouts:** Keep each request within 5 seconds (`EcosystemProtocol.RESOLVE_REQUEST_SECONDS`); Porelo waits 20
  seconds for the whole call (`RESOLVE_CALL_SECONDS`). Both are first figures, not yet measured. A value not looked
  up in time is `unknown`.
- **Fallback:** An adapter that cannot say returns `MethodNotFound` (the default of `Ecosystem.resolve`). On
  `MethodNotFound`, refusal, failure, or timeout, `Detect`'s findings stand, with a note naming what was asked and
  never the adapter's own words.

### `Configure(repositories, extension)`

`Configure(repositories, extension)` receives each declared repository's name and URL inside the task, and the
project's `extensions.<adapter>` block (absent when the project keeps none).

- **Extension block:** Plain JSON values, at most 16384 bytes as compact JSON and 8 levels deep. Porelo passes the
  block unchanged and never reads it; the adapter validates it and refuses with `Unreadable(detail)` naming the key,
  never a value. Nothing in it widens what a task reaches (reach follows from the repositories' names and URLs
  alone). Numbers arrive as decimals (`3` as `3.0`); a setting needing exact digits must be text. An adapter built
  before the block ignores it; override `configure(repositories, extension)` in the API to read it.
- **Returned files:** Returns `files`, each with `path`, `content`, and `ownerOnly`. Each `path` is relative to the
  task user's home, with no empty segment, `.` or `..`, quote, backslash, or control character. Porelo places these
  files; the adapter writes nothing.
- **No host workspace:** No checkout directory is passed because the workspace stays inside the container. Return
  settings whenever a repository is declared without inspecting a workspace on the host.

### Refusals

Neither refusal is an empty detection:

- `NotRecognized`: the directory holds nothing of this tool.
- `Unreadable(detail)`: a file the adapter needs cannot be read, naming the file and reason without exposing
  credentials.

## Testing an adapter

The [stub](https://github.com/porelo-ai/porelo/tree/main/ecosystems/stub) answers from `answers.json` beside its
executable, reread on every call, and opens no connection. The acceptance installer places it in the account's
ecosystem directory as `stub-ecosystem`.

`answers.json` supports four members:

- `detect`: holds `findings` and `unplaced`.
- `resolve`: holds `findings`; omitted means the stub cannot say.
- `configure`: holds `files`.
- `refuse`: holds `reason` and `detail`.

Adapter tests should exercise the server through `InstalledEcosystem`, check finding files and lines, verify that
unknown values, unreadable files, and credentials obey the contract, and check in discovery tests that `Describe`
names the installed executable.
