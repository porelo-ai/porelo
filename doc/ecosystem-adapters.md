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
- **Environment:** The process starts from the chosen environment, as every verb of a transport does: the search path, the
  account, its home, shell and temporary directory, its locale, time zone, XDG directories and user bus, and nothing
  else of the caller's. A process started for `Resolve` receives the
  person's proxy settings and nothing else.

## Installing an adapter

Install the executable as the file `adapter` in a directory named for the adapter, matching
`[a-z][a-z0-9-]{0,62}`, under one of two places (checked in order):

1. `$XDG_DATA_HOME/porelo/adapters/<name>/adapter`, using its usual default when unset.
2. `/usr/libexec/porelo/adapters/<name>/adapter` for a machine package.

The directory may hold anything beside `adapter`, which Porelo never reads, and the same directory serves every
service the adapter offers.

The file `adapter` must be a regular file its owner may execute, and neither it nor its directory may be writable by
others (writable by its group is taken: an account is not guarded from its own group): what another account can
rewrite is not run. A symbolic link is followed only while its target stays
under the `adapters` directory it lies in. An `adapter` that is none of this is listed as refused, with the reason,
and still hides a packaged adapter of the same name, so a broken copy of the account's is never replaced silently;
`porelo doctor` names it.

On macOS and Windows the places and the check differ:

| | macOS | Windows |
|---|---|---|
| The account's own place | `$XDG_DATA_HOME/porelo/adapters`, using its usual default when unset | `%LOCALAPPDATA%\porelo\adapters` |
| The second place | `adapters` beside the running program | `adapters` beside the running program |
| The file | `adapter` | `adapter.exe` |
| Who may write to it and to each folder above it | root, the account, an administrator of the Mac; on `/Applications` also the group `admin` | the account, the system, the administrators, Windows' installer |

No link may be among the file and the folders above it, and what cannot be read is refused. The refusal names the
folder and what to do: a folder unpacked right below `C:\`, for one, can be changed by every account that signs in, so
the program belongs into the account's own folder or among the installed programs.
An adapter that runs as a service is checked again before each start, also when Porelo starts it again.
For a program installed as an MSIX package, the check of an adapter in that same package ends at the folder Windows
itself names as the package's place, and in it takes an entry with a condition as long as it gives no right to write.
Such a package must turn off Windows' redirection of files below `AppData`, or its adapters' sockets cannot be reached.

### Discovery and `describe`

- Discovery considers the executable regular file `adapter` of each directory only, and sorts by name.
- The first directory wins for each name, even if its adapter is broken. Remove or replace a broken local copy to
  use the packaged copy of that name.
- A broken adapter stays in the discovery answer with its name and refusal reason; the other adapters are still
  checked.
- Discovery invokes each executable with `describe` and reads a JSON object on standard output with the members of
  the answer of the contract `Adapter`: `adapter`, `services` and optionally `git`.
- `adapter` must equal the directory's name, the ecosystem it serves; a mismatch is listed as refused by name.
- The describe names one service, `build-tool`, contract `Ecosystem`, version `7.0`, the credential kinds `basic` and
  `header`, and the functions it serves: `detect` and `configure` are mandatory, `resolve`, `offered-credentials` and
  `offered-secret` are optional.
- Limits: a description has ten seconds to finish and may contain at most 64 KB.
- Compatibility: an unknown contract, a major other than 6, a minor above Porelo's (`AdapterTooNew`), an unknown
  function or a missing mandatory function is refused by name; a describe without a minor is minor 0. Porelo never calls `Resolve` of an adapter whose
  describe does not name `resolve`; the proposal then says that the program does not serve the function.

### CLI commands and proposal drafts

- `porelo ecosystems --json` lists discovery as `ecosystems`, each entry holding `name`, `path`, `refusal`
  (null when usable) and, for an adapter that describes itself, its `adapter` and `services`; the text listing shows
  each service's contract, version and functions. Each usable adapter is asked once to detect settings in an empty
  folder with an empty home: any answer will do, `NotRecognized` too, and one that gives none has
  `failed: <reason>` as its `refusal`. An adapter that crashes only on a certain project is found by a first start
  there.
- A failure is told as Porelo saw it: the exit code, no answer within the limit, an answer that cannot be read, or the
  name of the error answered. Of what the adapter printed or answered with it, only the full name of an error at the
  start of a line, such as `java.lang.NullPointerException`, is shown, since the rest may quote a settings file.
- `porelo project init CHECKOUT --json` asks every usable adapter to detect settings in the checkout and the
  account's home. It reports refused and unreadable adapters without stopping the others. An adapter that does not
  recognize the checkout contributes no findings. Where none is installed, `notes` says that nothing about the
  project's tools is proposed.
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
| `container.<image>` | `containers.images`, the images a build may start (below) |
| `credential.<id>` | Ignored: a credential is offered by `OfferedCredentials` with its address and path, never by a bare name |
| Other tools | Comments for a person to place |

A container image a build starts is a finding of the part `TOOLS`:

- **Read:** key `container.<image>` and the value `<image>`, both exactly as the file writes it, such as
  `postgres:16`, one finding for each place. The same image at several places is proposed once. An image without a
  tag or digest is proposed with `:latest`, which is what a build that asks for it gets.
- **Not readable:** key `container`, no value, `unknown`, with the file and the line. Porelo names each such place and
  shows once how to write an image into the project file; it never guesses one.

A program with a window or pages a person looks at is a finding of the part `VIEW`:

- **Key and value:** key `browser`, value `true` where the pages need one and `false` for a window; at most one for
  each adapter, and never `unknown`.
- **In the draft:** it becomes the file's [`view`](project-file.md). Where adapters differ, `true` wins and stands in the
  draft; it is no disagreement.

## At a first start

### Project naming and confirmation

- Running `porelo task start` with no project named, in a checkout with no `porelo.yml`, queries the adapters and
  builds a repository draft in `default`.
- The repository is named after the checkout directory, as other starts in `default` name it.
- Nothing an adapter found is written or opened until a person says yes at a terminal; `porelo.yml` is then written
  to the checkout for the person to commit, and this machine allows its settings.
- The daemon's `FirstStart` and `ConfirmFirstStart` provide the same flow for an interface on the same computer.

### What the prompt shows

- `FirstStart` answers `kinds`, each recognized kind's `key` and `name` once by key, in the order adapters are asked.
- `tools` names every adapter's tools: `key`, `name`, optional `version` and `failure`, and `asks`, each with `value`
  and `source` (the file, as for a finding). Equal tools by key, version and failure appear once with all distinct
  asks. An unknown version is absent; the tool does not read as set up without one. A failed tool stays beside an
  equal tool whose adapter succeeded.
- Every discarded setup value, including an unsupported key, an invalid repository entry or a clashing extension
  path, becomes the failure of the supplying adapter's tools that name its key. A disagreement affects every supplier;
  extension keys belong to each adapter alone. Its version becomes unknown. The reason is joined to any existing failure with `; `, once per text.
  Without an associated tool, invalid data goes to `failures`; values left for hand placement keep their remarks.
  When no repository file can be proposed, every tool has an unknown version and each tool without its own failure
  says "no repository file was proposed". The cause stands once in `failures`.
- `failures` also carries adapters not used, failed or unreadable, failed lookups, unreadable files and drafts that
  cannot be made. A failing `unplaced` item goes there with its adapter, file and line; other unplaced items and
  host remarks go to `notes`. A failure appears in its tool or in `failures`, never in `notes`.
- In every outcome, a terminal prints tool failures with the tools' names and other failures before any question,
  each text once, apart from remarks. The short output shows these too, followed by one summary line and what bears
  on trust: each image line and each host named only by the checkout.
- `porelo task start --notes` also prints every finding with its file and note, every host and every remark in full.
  Notes, kinds, tools and failures change nothing written and are not part of what confirmation covers.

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
- A failed lookup is reported in `failures`; Detect's tools stand with their own failures, including "not looked up".
- Confirmation binds to the lookup that produced the prompt so what is written matches what the person read;
  confirming after that lookup is no longer kept triggers a new lookup, and a changed answer counts as a changed
  file.

## Implementing the contract

### Build and wire startup

- Build against `org.fuin.porelo:porelo-ecosystem-api`, `org.fuin.porelo:porelo-wire` and
  `org.fuin.porelo:porelo-wire-adapter`, which brings the generated contracts along, importing
  `org.fuin.porelo:porelo-bom` for their versions. All of them use Apache-2.0, so an adapter may choose its own
  license.
- Implement `Ecosystem` and pass it to `EcosystemMain.run` from the executable's main method, which supplies
  `describe` and `serve <socket>`. Build the executable with GraalVM Native Image.
- Porelo starts an adapter as `--limits <line> serve <socket>`, passing its [time factors](limits.md).
  `EcosystemMain` parses `--limits` before the mode; an adapter built on an `EcosystemMain` that does not accept it
  fails at start.
- `serve` listens on the named Unix socket, prints `ready <socket>` after listening, and serves
  the contracts `Ecosystem` and `Adapter` over HTTP/1.1. Porelo ends the process when it closes the client.
- `serve` ends when its standard input ends. Porelo holds the other end while it uses the adapter and writes nothing
  to it, so an adapter does not outlive a Porelo that was killed. Started by hand, it needs an input that stays open.
- The contract `Ecosystem` in [porelo-contracts](https://github.com/porelo-ai/porelo-contracts) is the wire contract, implemented jointly by the API's server and client.

### `Describe`

`Describe` of the contract `Adapter` returns `adapter`, `services` and optionally `git`, shared with every kind of
adapter. An implementation states it in `Ecosystem.describe()`, with the constant `EcosystemContracts.BUILD_TOOL`;
nothing finds the overridden methods by reflection. Both discovery and the running client's handshake check it.

- A mandatory function is an abstract method of `Ecosystem`: `detect` and `configure` (its overload with an extension
  is a default that delegates).
- The optional function `resolve` is `Resolution resolve(directory, home, findings, tools)`, a default that throws
  `FunctionNotSupported("resolve")`; the server answers `NotSupported(function)` for a function the describe does not
  name, without calling the implementation. An empty resolution means no findings and no tools, not that resolving is unsupported.
- A change that adds a function raises the contract's version.

### `Detect(directory, home)`

`Detect(directory, home)` reads settings in the checkout and the person's home, returning `kind`, `findings`, `tools` and `unplaced`.
Do not execute a build file to learn what it would do.

- **Kind:** `key`, shared by adapters that recognize the same kind, and `name`, such as "Java".
- **Tools:** `key`, `name`, `version` (empty when unknown), `failure` (empty when nothing is wrong), `asks`, and
  `findings` (the finding keys that set up the tool). A tool whose version needs a lookup says "not looked up" as
  its failure in Detect. Each ask carries `value`, `file`, `line` and `origin`, with the same source rules as a finding.
  A tool naming a finding absent from the same answer is refused, in Detect and Resolve alike.
- **Finding fields:** `part` (`TOOLS`, `RULES` or `VIEW`), `key`, `value`, `file`, `line`, `origin`, `unknown`, and `note`.
- **Origins and paths:**
  - `YOURS`: path relative to home.
  - `CHECKOUT`: path relative to the checkout.
  - `MACHINE`: values from neither (such as a tool's default or a parent in a local repository); path may be
    absolute outside home, or empty with line zero when there is no file.
  - No path may contain `..`. `line` is zero when the file has no line for the value.
- **Unknowns, credentials, and unplaced material:** If a value cannot be read without running code, set `unknown` to
  true and leave `value` empty. Name a credential by its id only, never its value. Report material that cannot be
  placed as `unplaced` with its `file`, `line`, `note` and `failure`, true for what went wrong and false for a remark.

Three `RULES` keys carry what a first start's draft writes beside the image:

- `repository.<name>`: a repository the tool reaches, its value the URL. Declared as a tool repository of that name
  with its host in `egress`. The name matches `[A-Za-z0-9_-]` and is at most 64 characters. A credential recorded
  at the repository's address and path (with the same origin, port included) reads it, and the task reaches the
  repository through its broker, to which `Configure` receives the address. Once the draft is accepted, starts
  call `Configure` for these repositories with this adapter's block.
- `extension.<key>`: a text value written under `extensions.<adapter>.<key>`, dots nesting, for this adapter's
  `Configure` to read (`extension.mirrorOf.corp` becomes `mirrorOf: {corp: ...}`).

A key `credential.<id>` is not placed: a name alone stores nothing, and an adapter offers the credentials its tool's
settings hold with `OfferedCredentials`.

### `OfferedCredentials(directory, home)` and `OfferedSecret(directory, home, id)`

Both are optional, named in the describe as `offered-credentials` and `offered-secret`, and asked only when a
project file is made. `OfferedCredentials` reads the tool's own settings and answers `offers` and `notOffered`.
An offer is one repository or mirror that holds a credential: `id` (the tool's own name for it, such as a Maven
server id), `address` (the repository's or mirror's address with its path), `kind` (`basic` with its `login`, or
`header` with its `header` name; the other field is `""`), `addressFrom` (`YOURS`, `MACHINE` or `CHECKOUT`: whose files name the
address itself; Porelo offers nothing at an address only the checkout names, since a checkout may name any, and lists
it as not offered), `file` and `line` (where the settings hold it, the file
relative to the home), `origin` (`YOURS` the person's own settings, `MACHINE` the machine's, whose file may be
absolute or `""`) and `typed`, true where the person types the secret: the tool keeps it encrypted with a
password only the person knows, or takes it from the environment. Several offers may share an `id` at different
addresses: one server serving several repositories with its one secret. `notOffered` lists each credential
the settings hold that cannot be offered, with `id`, `reason` (in the adapter's words, never what the settings
hold), `file`, `line` and `origin`. It answers no secret, opens no connection and writes nothing. Porelo turns
each offer into a proposal to store a credential record of the person for the built-in adapter `packages` at that
address and path, with the suggested id made from `id` (and, for each further offer of the same `id`, the
address's host and a number where that is taken), shows the file and line in its question, and lists each
`notOffered` one with its reason.

`OfferedSecret` answers the plain secret of one server `id` (`value`, a password alone or a header's value) and
is asked only after the person confirmed an offer of it, once however many offers share the id; Porelo stores it
for each record. It writes it to the vault at once and never shows it, logs it or puts it on a command line. An id
that is gone from the settings, that is `typed`, or that has no plain secret is answered with the error
`OfferGone(id)`, which the draft says as "no longer in your settings".

### `Resolve(directory, home, findings, tools)`

`Resolve(directory, home, findings, tools)` looks up once the exact versions of what `Detect` read: the newest stable
release a project asks for, its download URL, and its digest. Porelo calls it only when a project file is created
(never for a start with an existing file), passing only this adapter's own `Detect` findings for that directory and
home, with its own tools. It returns a `Resolution` with `findings` and `tools`, replacing both whole; the kind and
unplaced items stay Detect's. Tools without findings are looked up too.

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
  up in time keeps Detect's unknown version and its "not looked up" failure.
- **Fallback:** An adapter that cannot say leaves `resolve` out of its describe, and the default of
  `Ecosystem.resolve` answers `NotSupported`. On `NotSupported`, refusal, failure, or timeout, Detect's findings and
  tools stand. First start reports the lookup in `failures`; `project init` keeps its note naming what was asked,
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

`answers.json` supports these members, among others:

- `detect`: holds `findings` and `unplaced`.
- `resolve`: holds `findings`; omitted means the stub cannot say.
- `configure`: holds `files`.
- `refuse`: holds `reason` and `detail`.
- `end`: holds `code` and `says`; the stub prints what it says and ends with that exit code when asked.

Adapter tests should exercise the server through `InstalledEcosystem`, check finding files and lines, verify that
unknown values, unreadable files, and credentials obey the contract, and check in discovery tests that `Describe`
names the installed executable.
