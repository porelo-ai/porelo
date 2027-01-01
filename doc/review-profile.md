# The review profile

Every review document Porelo hands out is SARIF 2.1.0 in one closed profile, version 1: what a task receives with
a reject, and what the command line, the interface, and the IDE plugin read through `Comments`. The daemon alone
writes it from the comments and replies it keeps.

Every reader holds to this page and to the schema `review-profile-1.schema.json`, published in
`porelo-contracts-adapter`, which `porelo-build-api` brings, under `porelo-contracts/json-schema/review/`. Any field not listed here is outside the profile and fails the schema.
[Profile 2](#profile-2-a-forges-conversation-and-a-submission) extends it for a forge's conversation and a
producer's submission.

## The document

- **Root:** `version` is `2.1.0`, `$schema` is `https://json.schemastore.org/sarif-2.1.0.json`, and `properties`
  holds only `porelo/profileVersion: "1"`.
- **One run:** Its tool is `Porelo`. `versionControlProvenance[0]` names the repository as
  `urn:porelo:repository:<project>:<repository>` and the reviewed commit in full as `revisionId`; `columnKind` is
  `unicodeCodePoints`.
- **Run properties:** `porelo/project`, `porelo/repository`, `porelo/push` (the waiting push's name),
  `porelo/baseRevisionId` (the commit the push is compared with, absent when the review names none), and
  `porelo/completeness`.
- **Pages:** Each page holds at most 100 results and at most 1 MiB of UTF-8, and at least one result when any
  exist. `porelo/completeness` is `complete` on the last page and `partial` on every other; `failed` and `unknown`
  are the profile's other two values. A complete page is no evidence that a review is complete: profile 1 carries
  neither findings nor runs.

## A comment and a reply

Each comment and each reply is its own result, ordered by thread and by each thread's items.

| Field | Value |
|---|---|
| `guid` | the daemon's UUIDv4 for this item |
| `kind`, `level` | `review`, `none` |
| `message.text` | plain text, at most 8 KiB as given; written with each backslash and square bracket escaped by a backslash and each literal brace doubled, as SARIF reads a message, so no text becomes a link or a placeholder; no Markdown |
| `locations[0]` | the file as a repository-relative URI reference (each byte but the unreserved ones and `/` percent-encoded; no scheme, no leading `/`, no empty, `.` or `..` segment) and an inclusive line region, lines counted from 1; a reply's is its thread's |
| `fixes[0]` | a comment's suggestion only, never a reply's: one change of the same file, whose `deletedRegion` is the comment's lines and whose `insertedContent.text` replaces them, at most 8 KiB, braces as written; only on the new side |
| `porelo/anchorKind` | `line` |
| `porelo/diffSide` | `old` (the base's version of the file) or `new` (the reviewed commit's) |
| `porelo/threadId` | the thread the item belongs to |
| `porelo/replyTo` | a reply only: the thread it answers |
| `porelo/threadState` | `open` or `resolved`; resolving clears no finding and approves nothing. On the pages Porelo writes for a task, each result says `resolved` when its thread is among the conversation's resolved threads, else `open`; a thread reads as resolved only when every result of it says so |
| `porelo/sourceKind` | who gave the item, by channel |
| `porelo/taskId` | with `task` only: the task's name |
| `porelo/unsigned` | with `task` only, and only as `true`, never `false`: no certified key signed the message the item came in; absent for every signed item |
| `porelo/weaker` | with `task` only, and only as `true`, never `false`: the task ran with less protection than Porelo's own, or nothing is known of it, by this machine's own record; Porelo writes it and takes it from nobody |

A reply carries no anchor of its own: it stands at its thread's place and never shares a `correlationGuid` with
another result.

## Producers

Porelo cannot tell who sits behind a channel, so each producer is named by the channel the item came through:

| `porelo/sourceKind` | Channel | Shown as |
|---|---|---|
| `owner-account` | the daemon's socket and the command line of the account that owns Porelo | owner account |
| `task` | an agent in a Porelo task, through its mailbox | task `<name>` |

No other word names the daemon socket's producer.

## Limits

- **Text and suggestions:** At most 8 KiB of UTF-8 each. Text holds no control character other than line feed and
  tab, no format character (bidi, zero-width, tag), no line or paragraph separator, and no lone surrogate; the
  daemon refuses such an item on input and refuses to write one.
- **Line regions and replacements:** A line region spans at most 100 lines. A suggestion replaces its anchor's
  lines with at most 10 more, each at most 400 Unicode scalar values.

## Later fields

Profile 1 excludes file and general anchors, findings (`kind: "fail"`), Markdown, source levels, risk classes, and
relocation. Any addition requires a new `porelo/profileVersion` agreed with the readers; none is admitted ahead of
it. Forge accounts are in profile 2. Scanner findings use [profile 3](#profile-3-imported-scanner-evidence)
and carry no comment or thread authority.

## Profile 2: a forge's conversation and a submission

Profile 2 extends profile 1 with what a forge's conversation and a submission need, so the forge adapter, reviewer
task, and Porelo share one format. Porelo writes profile 2 for a forge's conversation.

- **Schema:** `review-profile-2.schema.json`, beside profile 1's schema in `porelo-contracts-adapter`.
- **Fixtures:** The tests jar of `porelo-build-api` (`<type>test-jar</type>`) carries one passing fixture each for
  a forge page, a forge page with an outdated thread, a submitted comment, a submitted reply, and a submitted resolve under
  `org/fuin/porelo/build/api/review/fixtures/`, and failing fixtures under `fixtures/failing/`.

Everything profile 1 states holds, with these differences:

- **Root:** `properties` holds `porelo/profileVersion: "2"` and `porelo/documentKind` (`page` for a document a
  reader receives; `submission` for one a producer sends).
- **Pull request run:** A run names either a push (as in profile 1, requiring `porelo/project` and
  `porelo/repository`) or a pull request. A pull request run sets `porelo/pullRequest` to the pull request's `https`
  URL in place of `porelo/push`, and `versionControlProvenance[0].repositoryUri` to the forge's `https` repository
  URL in place of the `urn:porelo:repository` URI (no user, query, or fragment). It carries no `porelo/project` or
  `porelo/repository` (refused by the schema), because a forge's owner is no Porelo project and the pull request
  address and `repositoryUri` identify the repository.
- **The machine's own forge:** The one exception to `https` is a forge on the machine itself: `porelo/pullRequest`
  and `versionControlProvenance[0].repositoryUri` may both be at `http://127.0.0.1:<port>`, the literal address
  with a port of 1 to 65535 written without a leading zero. `localhost`, `[::1]`, a missing port and any other plain
  `http` URL are refused as any URL that is not `https`. Porelo lends a token for such a pull request only at the
  port the host's root-owned forge file names, while that forge is held.
- **Producers by run:** A pull request run's page holds only `forge-account` results, because everything Porelo,
  its owner, or a task says on a pull request reaches the forge through a forge account. A push run holds no
  `forge-account` result.
- **Forge page `guid`:** The adapter's stable UUIDv4 for each comment, identical on every page it writes; Porelo
  uses it as the item's id at its place.
- **Thread ids:** `porelo/threadId` and `porelo/replyTo` remain opaque strings of at most 64 characters. In a pull
  request document they are the forge's native ids (for GitHub, the root comment's REST id as a decimal string). A
  reply from outside Porelo sets `porelo/replyTo` to that id, with no further field.
- **Text:** Remains plain text as in profile 1. An adapter writes a forge's text into `message.text` escaped as
  specified there; `message.markdown` fails the schema.
- **Patterns:** Schema patterns end in `(?![\s\S])` rather than `$`, because `$` in some regular expression engines
  matches before a trailing line feed and would let a value ending in one pass.

### A forge account as producer

| `porelo/sourceKind` | Channel | Shown as |
|---|---|---|
| `forge-account` | a forge's conversation, through its adapter | the forge account's name |

- **Required properties:** `porelo/forgeAccountId` (the forge's id of the account, at most 64 characters; for
  GitHub its numeric id as a decimal string), `porelo/forgeAccountName` (its login, at most 256 characters), and
  `porelo/createdAt` are required with `forge-account` and refused with any other source. `porelo/taskId` stays
  with `task` alone.
- **Timestamp:** `porelo/createdAt` is when the forge says the comment was written, never when it was last edited:
  RFC 3339 in UTC, whole seconds, and a final `Z` (for example `2026-11-20T09:12:05Z`). Porelo takes it as the
  item's time so the last word of a thread shows when it was said, and writes it back unchanged on the pages a task
  reads.

### An outdated thread

A forge calls a thread outdated once the lines it was written on have changed since. Every item of such a
`forge-account` thread, its opening comment and each reply, says so on a page:

| Field | Value |
|---|---|
| `porelo/outdated` | only `true`, never `false`: the thread's lines changed since it was written; absent for every other thread |
| `porelo/originalRevisionId` | the full id of the commit the thread was written against: required with `porelo/outdated` and refused without it |
| `locations[0]` | the thread's original lines, with `porelo/diffSide` the side it was written on; they need not exist in the reviewed commit |

- **The old side:** For a thread on the old side, `porelo/originalRevisionId` is the pull request's commit of that
  time, while the lines are counted in the base of that time, which the forge does not name.
- **No suggestion:** An outdated comment carries no `fixes`, since the lines a suggestion would replace are gone.
- **A reply:** A submitted reply to an outdated thread is checked as any reply. A submission never carries either
  field.
- **The profile's number:** Profile 2 holds both fields under its number, since no release carries the profile
  without them. A released profile takes no field without a new `porelo/profileVersion`.

### A submission

A submission is what a producer sends: one or more results (new comments or replies) and any threads marked
resolved, omitting fields that only Porelo stamps for the channel.

- **Run identity:** Either a pull request run (`porelo/pullRequest` and the forge's repository URL) or a push run
  (`porelo/project`, `porelo/repository`, `porelo/push`, and its `urn:porelo:repository` URI, as sent by a task
  reading another task's waiting push).
- **Reject judgment:** A push run's submission may include one reject: a result whose properties are
  `"porelo/judgment": "reject"` alone, with no location and no fix, and its message as the reason. Only a task's
  submission at a push carries one; pull request runs and pages never do. The receiver discards only the push the
  task's run reads, whatever the run names.
- **Omitted result fields:** Results carry no `guid`, `porelo/threadState`, `porelo/sourceKind`, `porelo/taskId`,
  `porelo/forgeAccountId`, `porelo/forgeAccountName`, `porelo/createdAt`, `porelo/outdated`,
  `porelo/originalRevisionId`, or `porelo/threadId`. A new comment opens a thread; a reply names its thread in
  `porelo/replyTo` alone. A submitted reply's location is its thread's as the producer read it and is not used to
  route the reply (`porelo/replyTo` alone routes it).
- **Omitted run fields:** A submission's run carries no `porelo/completeness`, which belongs only to a page.
- **Resolved threads:** The run's `porelo/resolveThreads` lists the threads the producer marks resolved: 1 to 100
  distinct ids, each 1 to 64 ASCII letters, digits, or hyphens as given by the conversation's `porelo/threadId`,
  with no text, anchor, account, or state. A submission naming resolved threads may hold no result; one naming none
  must hold at least one result. A page never carries this field, so a forge's conversation cannot hand Porelo a
  resolve. Porelo processes each id as one resolve after the results.
- **Schema enforcement:** Any submission naming a forbidden field fails the schema.

### Bounds

Readers enforce every bound below before reading further and refuse any document past one. Each refusal names its
rule and a JSON Pointer, never the document's text.

- **Enforcement in `porelo-build-api`:** `SarifReading` enforces byte/token bounds and the JSON Schema;
  `ProfileCheck` enforces the remaining bounds and channel rules (an adapter sends a pull request run's `page`; a
  task sends a `submission`).
- **Schema vs. reader:** The schema expresses bounds that a JSON Schema keyword can state; the reader enforces the
  rest.

| Bound | In the schema |
|---|---|
| a document at most 1 MiB of UTF-8 | no |
| a result at most 32 KiB of UTF-8 | no |
| at most 100 results | `maxItems` |
| JSON nesting at most 24 levels | no |
| at most 100000 JSON tokens | no |
| a string at most 16384 characters | `maxLength` on every string |
| a property name at most 128 characters | `propertyNames` on each property bag; every object is closed besides |
| a number at most 20 characters as written | no |
| an artifact location's `uri` at most 2048 characters as written, in profile 1 too | no: the schema's `maxLength` is 12288 |
| a region at most 100 lines | no |
| a replacement (`insertedContent`) at most its anchored lines plus 10 lines | no |
| a replacement's line at most 400 characters | no |
| a replacement at most 8 KiB in all, braces as written | `maxLength` 8192 as a necessary bound; the bytes are the reader's |
| `message.text` at most 8192 bytes of UTF-8 per result as given, before SARIF's escaping, as in profile 1 | `maxLength` 16384 on the written form, since each escape doubles one character; the bytes as given are the reader's |
| a pull request run's `repositoryUri` is `https://<host>[:<port>]` and 2 to 8 path segments (on the machine's own forge `http://127.0.0.1:<port>` and as many), the host a DNS name of at most 253 characters (labels of 1 to 63 letters, digits and `-`, none starting or ending with `-`, no trailing dot) and the port 1 to 65535 without a leading zero, and its `porelo/pullRequest` that URL and 1 to 3 more segments, the last all digits; each segment 1 to 100 of `A-Z`, `a-z`, `0-9`, `.`, `_`, `~` and `-`, neither `.` nor `..`, so no percent-encoding, no empty segment and no trailing slash | no |
| a forge account's `porelo/createdAt` is `YYYY-MM-DDThh:mm:ssZ`, a day its month has, an hour of 00 to 23 and a minute and a second of 00 to 59 | the form by `pattern`; that the day and time exist is the reader's |
| `porelo/outdated` is `true` and stands with `porelo/originalRevisionId`, a full commit id, only on a `forge-account` result without `fixes` | `const`, `pattern`, `required` and `not` |

## Profile 3: imported scanner evidence

`review-profile-3.schema.json` is a closed, scanner-only profile in `porelo-contracts-adapter`. Its root has
`porelo/profileVersion: "3"` and `porelo/documentKind: "scanner"`. It keeps the reader's existing bounds:
one run per document, at most 100 results, 32 KiB per result, and 1 MiB per document. A raw scanner report may
produce multiple documents. `SarifReading` reads them, `ProfileCheck` checks channel `SCANNER`, and
`ProfileTranslator` alone translates them into a separate `ScannerRead` containing `ScannerPage` and `ScannerFinding` records. The adapter and task
channels refuse profile 3; scanner input cannot send a forge page or task submission.

The host supplies the scanner identity, import id, repository URI, canonical repository root, and pinned commit.
The profile's tool is `Porelo`, its `columnKind` is `unicodeCodePoints`, and its single
`versionControlProvenance` entry names that repository and commit. Report-provided provenance cannot replace them.

| Run property | Meaning |
|---|---|
| `porelo/importId`, `porelo/scanner` | host-generated UUIDv4 and host-selected scanner identity |
| `porelo/completeness` | explicit `complete`, `partial`, `failed`, or `unknown` |
| `porelo/runIndex`, `porelo/runCount` | zero-based original run index and total raw runs, at most 16 |
| `porelo/pageIndex`, `porelo/pageCount` | zero-based global document index and total documents, at most 116 |
| `porelo/inputResults` | raw results in this run, including pass and suppressed results |
| `porelo/emittedResults`, `porelo/withheldResults` | projected diagnostics and the subset represented conservatively |

Each result has `kind: "fail"`, a bounded printable `ruleId`, `level` (`error`, `warning`, or `note`), escaped
plain `message.text`, and `locations` with either one repository-relative line anchor or no anchor. Its properties
are `porelo/sourceKind: "scanner"`, the original run's zero-based `porelo/resultIndex`, and
`porelo/importedSuppression`. A suppression marker records presence only: the diagnostic remains active. Unsafe
or missing text becomes a fixed withheld diagnostic; an unmappable location becomes an unanchored diagnostic.
Both leave the import partial. Text, URI, and line bounds remain those of the existing profile check.

An explicitly empty result array with successful invocation evidence can be complete. Missing results or
unverifiable completion and error-level tool notifications are partial; explicit `executionSuccessful: false`
and resource or format failures fail the import.
An import is complete only after every page is checked, its counts and sequence agree, the child exits
successfully, and an atomic terminal manifest publishes the whole set. Held or failed imports expose no prefix;
recovery marks an interrupted held import failed. Pages are validated on receipt, their translated results are
dropped, and publication rereads, revalidates, and hashes each staged page before exposing the terminal manifest.

Completeness describes the import, not review approval. Empty reports, omitted findings, pass results,
`baselineState: absent`, and imported suppressions clear nothing. Scanner records cannot resolve threads,
approve work, or enter the comment journal. Invocation payload, environments, source contents, snippets,
attachments, graphs, code flows, fixes, external references, and arbitrary property bags are not copied.

Scanner identity is separate from the comment `Producer` type, a scanner is no `ProfileChannel`, and
`ScannerRead` is separate from `ProfileRead`, so no comment path accepts scanner evidence by type.
Import storage retains the newest three finished imports per scanner/repository pair and at most 16 finished
imports globally, plus the active import; the newest complete or partial import of each pair is kept beyond
both limits, so failed imports never remove it. The page cap is `ceil(10000 / 100) + 16 = 116`; a report exceeding
that cap or a page's byte bound fails. Retention removes archived import artifacts, never marks a finding resolved,
and gives no clearance authority; a later consumer must retain its authoritative finding state independently.
