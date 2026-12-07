# Writing a build reader

A build reader tells Porelo what a forge built: where a branch points and what the build of a commit did. It is a
standalone executable installed on the host that Porelo starts and asks over a socket; it never runs inside a task.

What a task sees of it is in [being told what the build did](running.md#being-told-what-the-build-of-a-push-did).
This page is for writing a reader for a forge Porelo does not read yet.

## Manual status queries

[`porelo build status`](commands.md#build) asks the same installed reader by hand for a branch or a full commit.

- **Configuration:** The adapter, the instance's address, the API address and, where a person settled it, the credential's id in `credential` come from the project's `builds:` declaration. Without a credential the builds state a need, the service `build` with the function `read-status` or `read-log` at the instance, held by the person, and the credential that answers it reads them as git's and a review's are answered; an organization that reads builds with a token of its own stores it as an exception for `build`, held by the person like any other (a credential held by a task or a project is not asked). A named credential must fit that need and is refused by name when it does not.
- **Socket and token:** Each query starts the reader with a socket in a new owner-only directory under the
  account's runtime directory and removes that directory when it finishes, including after a refusal. The token
  travels only in the socket call.
- **Human output:** Groups jobs under runs by trigger and id. A failed job's named failed tests replace its log;
  its HTTPS page is shown only on the repository upstream's host. Jobs without an unambiguous matching run are
  listed apart, including when the API clears an unknown run reference.
- **JSON output:** Carries the metadata; a failed job with named tests has an empty `log` field.

## What it is built on

Build against `porelo-build-api` on Central and `porelo-wire` beside it, with nothing else of Porelo's. A reader
implements `BuildReader`, and its main method is one line:

```java
public static void main(String[] arguments) {
    BuildMain.run(new MyForgeReader(), arguments);
}
```

- **Describe first:** an adapter implements `describe()`, which names the adapter (the name a project file gives
  under `builds.adapter`, and the name of the directory its executable `adapter` is installed in:
  `/usr/libexec/porelo/adapters/<adapter>/adapter`, or `$XDG_DATA_HOME/porelo/adapters/<adapter>/adapter` for one
  account, which wins over the packaged one; anything else in that directory is never read, and a directory named
  otherwise than its describe's adapter is listed as refused by name. The file `adapter` must be a regular file its
  owner may execute, writable by others (nor its directory), and a link must not leave the `adapters`
  directory; the details are in [ecosystem adapters](ecosystem-adapters.md#installing-an-adapter). The same directory serves every service the
  adapter offers), the services it offers with every function it serves
  of each and the credential kinds each takes, and the address forms under which its instances host git (each
  ending in `/`, `https://<host>/` standing for an instance's own host). The types are `AdapterDescription` and
  `ServiceContract` in `porelo-wire`; `ForgeContracts` names the review and build contracts.
- `BuildMain` answers `describe` with that describe as JSON, and `serve <socket>` with the varlink interface
  `org.fuin.porelo.Adapter1` (its `Describe`) beside each service it names: `org.fuin.porelo.Build3` and, for an
  adapter that also implements `ReviewReader`, `org.fuin.porelo.Review2`. A describe Porelo would refuse is refused
  by `BuildMain` too, before it serves.
- Porelo starts an adapter as `--limits <line> serve <socket>`, passing its [time factors](limits.md). `BuildMain`
  takes `--limits` before the mode, so an adapter built on a `BuildMain` that does not accept it fails at start.
- **Refused by name before any call:** a service lacking a mandatory function (`AdapterLacksFunction`), naming a
  contract or version Porelo does not speak (`AdapterVersionUnknown`, older and newer alike), or naming a function
  its contract does not know (`AdapterFunctionUnknown`); an adapter that serves no `Adapter1`, describes another
  adapter than the one named, or offers no service the caller needs. Porelo lends every call a token, so a build
  or review service that takes no credential of kind `token` is refused when it starts (`CredentialKindRefused`),
  before any token is read or sent. Text an adapter gives (its name, a service, contract, function or credential
  kind: 1 to 64 of letters, digits, `.`, `_`, `-`; a git address of at most 256 characters without whitespace or
  control characters) and a version that is no whole number within an int are refused as a malformed describe
  (`AdapterDescribeMalformed`), without echoing what was given.
- **Forge facts:** a describe may also declare, statically, what only its forge knows, and Porelo shows and uses
  exactly that and nothing it knows of a forge itself. `ciPaths` lists where a repository holds CI definitions (an
  entry ending in `/` is a directory from the root, any other entry a file name matched in every directory), which
  the review ranks as dangerous beside the project file's `reviews.ci_paths`. `apiAliases` lists pairs of a web host
  and the API host answering for it, the only other host a builds `api` may name. `revocationHints` gives where a
  person revokes an authorized token, a phrase chosen by the client id's longest matching prefix, else a
  `default`. `keySettingsPage` is the path below the forge's address where a person adds an SSH key (for example
  `settings/keys`; a path only). `knownHosts` lists hosts beyond the git addresses, each with the label Porelo shows
  in its egress report. A host belongs to a forge when it equals, or lies below, one of its git address hosts or
  `knownHosts`. Each is checked for shape (lower-case DNS names, relative paths without `.` or `..`, bounded counts
  and lengths) and refused as a malformed describe. With none declared, Porelo ranks no path as CI by forge, refuses
  an API at another host, names the service's own settings for authorized applications, shows no key page and
  calls no host a forge's.
- **Functions:** `build` has `read-status` (mandatory: `head`, and `build` with no logs) and `read-log` (`build`
  with logs); `review` has `read` (mandatory: `pullRequest`, `pullRequestOf`, `comments`), `open`, `comment`,
  `thread-open`, `thread-resolve`, `approve`, `merge`, `account` and `sign-in`. Porelo calls no function an adapter does not
  name: it asks a build without logs of an adapter without `read-log` and says in the verdict's detail that the logs
  were not read, and says which function of which adapter is missing
  where a feature needs one. The server answers a call to a function the describe leaves out with
  `NotSupported(function)` without calling the adapter; an optional method an adapter does not implement throws
  `FunctionNotSupported` by default.
- `porelo forge list` shows each adapter as it describes itself, Porelo's built-in `git` (service `git`, functions
  `fetch` and `push`, kinds `token`, `ssh-key` and `basic`) first, and a refused one with its refusal.

## What it answers

- **`head(target, branch)`**: the commit a branch points at, or "" when the forge has no such branch.
- **`build(target, commit, logs)`**: what the build of one commit did, across everything the forge ran for it.

### Target and secrets

- `target` carries the repository as the project file names it (parsed by the reader alone), the API's address
  ("" for the forge's own), and the token.
- **A reader keeps no secret:** Porelo reads the token from the vault and hands it over the owner-only socket in
  each call. Never write the token anywhere, and never send it to any host but the forge's API (fetch a log behind
  a redirect to storage without it).

## Answering a pull request's review

The same executable can serve the review service over `org.fuin.porelo.Review2` on the same socket. An adapter
that also implements `ReviewReader` and names `review` in its describe serves it beside `Build3` through the same
`BuildMain`; one that does not serves `Build3` alone.

The contract is `org.fuin.porelo.Review2.varlink` in `porelo-build-api`:

- **`pullRequest(access, url)`**: a pull request's facts — the head repository, the reviewed head, the base, the
  merge base, its state, whether the forge shows it approved at the head, the merge commit and target branch
  (exactly when merged), when the forge merged or closed it as an RFC 3339 time in UTC (exactly when merged or
  closed), and the forge account the token stands for (id and login, absent only when the forge does not say).
- **`pullRequestOf(access, upstream, branch)`**: the open pull request from a branch, or none; it opens none.
- **`comments(access, url, cursor)`**: one page of the whole conversation, one [review profile 2](review-profile.md)
  document of kind `page` that states its own completeness (at most 100 results and 1 MiB), and the cursor of the
  next page.
- **`open(access, upstream, branch, title)`** (`open`): opens a pull request from the branch into the repository's
  default branch, or returns the one already open from it (asking twice opens one). Without a title, it takes the
  subject of the branch's newest commit. The task's builds helper asks it once at an `online` task's first push;
  on a host whose builds credential is the person's own token, it asks with the task's own forge token made by
  the host for the task's account at its start, and no other; off a host it asks with the person's credential
  that answers the need `review: open` at the instance, which a credential held only for reading builds does not.
  An adapter that does not serve `open` opens none;
  Porelo says so in `task status`, naming the function, and the task runs as before.
- **`post(access, url, document, opens)`** (`thread-open` when `opens` is true, a new thread; `comment` when it is
  false, an answer in a thread): the server calls it only when the describe names that one function, and Porelo
  sends it only to an adapter that names it; the other function answers `NotSupported(function)`. Writes
  one released result (a profile 2 submission of exactly one result) and
  returns the thread it answered or the id of the new thread's root (the forge's native id in decimal).
- **`account(access)`** (`account`, optional): answers the account id and login the lent token belongs to. Porelo asks it when a
  token is stored, to refuse one that is not the named account's; an adapter that does not name `account` is never asked
  and the record is stored as not confirmed.
- **`signIn(api, clientId)`** (`sign-in`, optional): answers how the instance grants a token to a person's sign-in: the
  `kind` (`device` or `browser`), the `authorizationUrl` (the device authorization address or the browser one), the
  `tokenUrl` (where the grant becomes a token and a token is renewed), the `scopes` and the client's public
  `clientId`. It is asked before any token exists, so it is lent none. `clientId` is the one the person's settings name
  for the instance (`sign_in.clients`), or none: an adapter answers the one it was given; given none, an adapter that
  ships a client of its own for that instance answers that one, and any other answers none, which Porelo refuses by
  naming the setting. A client secret never crosses. An adapter that does not name `sign-in` is never asked and
  `porelo credentials sign-in` refuses it by name, naming the paste of `porelo credentials declare`.
- **`resolve(access, url, thread)`** (`thread-resolve`): marks one thread resolved as the account the token stands
  for and answers nothing; a thread already resolved is a no-op. Of an adapter that does not serve
  `thread-resolve` nothing is asked: the thread stays open, and Porelo marks the item not delivered as
  `ResolveUnsupported` and never sends it again.
- **`approve(access, url, head)`** (`approve`) and **`merge(access, url, head)`** (`merge`): approve or merge the
  pull request at that head as the account the token stands for; a pull request whose head has moved is
  `HeadMoved`, nothing written. `merge` answers the commit the base points at after it.

### Review access and refusals

`access` carries the forge's REST base URL ("" for its public one) and the token lent for that call alone. Nothing
of the forge's format crosses, no method reaches a verdict (`approved` is read-only from the forge), and Porelo
passes every document as bytes without parsing here. An adapter never logs the token and never puts it in an error.

| Refusal | Meaning |
|---|---|
| `RateLimited` | the forge's rate limit is exhausted |
| `CredentialRefused` | the forge rejected the token or it lacks scope |
| `NoSuchPullRequest` | the pull request does not exist |
| `NoAccount` | `account`: the forge took the token but shows no account for it |
| `NoSuchThread` | the thread does not exist |
| `Unreachable` | the forge could not be reached |
| `NotInProfile` | a general or file comment, or anything profile 2 cannot carry, naming the field |
| `NotSupported` | the adapter does not serve the function the call needs, naming it; nothing was asked of the forge |
| `HeadMoved` | an approval or merge named a head the pull request no longer has, naming the head it has |
| `WriteOutcomeUnknown` | a post or resolve was sent with no answer saying whether it was written; Porelo never sends such a post again (the contract allows retrying a resolve once a fresh conversation read still shows the thread open, and this Porelo never sends it again either) |

### Validation of review answers

Porelo holds every adapter answer to profile 2's shapes before using it, and refuses anything else as the
adapter's fault:

- **Addresses:** A repository is `https://<host>[:<port>]/` and 2 to 8 segments of `[A-Za-z0-9._~-]{1,100}`, none
  of them `.` or `..`. A pull request is a repository's address and 1 to 3 more segments, the last all digits.
- **Bounds:** A page is UTF-8 of at most 1 MiB, a cursor at most 256 characters, a thread's id 1 to 64 digits, a
  field `NotInProfile` names at most 128 characters, and the branch a pull request merged onto a name git accepts;
  none holds a control character. A parameter answered as `null` is absent.
- **Messages:** Adapter text reaches a message with the lent token replaced by `[token]` and cut to 512 characters.
- **Broken answers:** A frame that is no varlink answer, or a broken connection, ends the adapter and the next
  call restarts it. During a post or resolve, either becomes `WriteOutcomeUnknown`; a post refused before sending
  (a submission over 1 MiB, or an adapter that will not start again) is safe to send again.

## Serving an issue tracker

The issues service, `org.fuin.porelo.Issues1` at version 1 (`ForgeContracts.ISSUES`), answers about one issue
tracker's issues: one read, created, edited or commented on, a scope's board read one page at a time and written, its
labels, the account a token stands for and how the tracker grants a token. An adapter serves it by implementing
`IssuesReader` beside `BuildReader` and naming the service `issues` in its describe.

- **Alone:** An adapter may describe the issues service and no build service, as a tracker without builds does
  (Jira). `BuildServer` then serves `Adapter1` and `Issues1` without `Build3`, and never calls the reader's `head`
  or `build`. An adapter must describe at least one service, and each service it describes must be one it
  implements: one that names `issues` without implementing `IssuesReader` is refused when it starts.
- **Functions:** `read` (mandatory: `Issue`), `create` (`Create`), `edit` (`Edit`), `comment` (`Comment`,
  `Comments`), `board` (`Board`, `BoardWrite`), `labels` (`Labels`, `AddLabel`), `label-edit` (`DeleteLabel`,
  `UpdateLabel`), `account` (`Account`) and `sign-in` (`SignIn`, of the review contract's shape, since a tracker that
  serves no review has none to carry it). As for the
  other services, a call to a function the describe leaves out is answered `NotSupported` without calling the
  adapter, and the service must take credentials of kind `token`.
- **Shapes:** A reference is the tracker's own text for one issue, 1 to 64 letters, digits and `-_./#:`, never parsed
  by Porelo; a scope is the tracker's container (a repository's or a project's address, a Jira project key). An
  issue carries its title, Markdown body, the tracker's own state name and the transitions open from it, type,
  labels, assignees, its other fields by name as text, parent, children, blockedBy, an opaque `version` that changes
  with every change, and when it last changed.
- **Writes:** Every write is sent once. `Edit` replaces each member given at the version read: an issue changed
  since then is `Conflict` with its version now, and a member the tracker cannot hold is `Refused` naming it; neither
  writes anything. `Create` places the issue in its scope and on its board with its fields in one call; a step that
  fails after the issue exists is `Refused` naming the step and the reference made, so the caller finishes it with
  `Edit` or `BoardWrite`. A write sent with no answer saying whether it was made is `WriteOutcomeUnknown`, and the
  caller reads before it sends it again; a read never answers it, and one that does is the adapter's failure.
- **Bounds:** A page holds at most 100 issues or comments and 1 MiB of text, an issue's title and body at most 1 MiB,
  a cursor or change token plain text of 1 to 256 characters, and a board write at most 100 changes; every reference
  a call or an answer names is one. The server answers a call beyond them `InvalidParameter` without calling the
  adapter, and an adapter's answer beyond them `Failed`; Porelo never sends one and refuses an answer beyond them as
  the adapter's fault.
- **Refused text:** A `Conflict`'s version is plain text of at most 256 characters, a `Refused` field of at most 128,
  and the reference a `Refused` names one; each crosses without the lent token, and one that is not is the adapter's
  failure.
- **Refusals:** `RateLimited(retryAfter)`, `CredentialRefused`, `NoAccount`, `NoSuchIssue`, `NoSuchScope`,
  `Unreachable`, `Conflict(version)`, `Refused(field, reference)`, `WriteOutcomeUnknown` and `NotSupported(function)`;
  anything else an adapter throws is `Failed`, its message without the lent token.
- **Calling it:** `InstalledIssuesReader` starts the adapter, checks its describe for the issues service, lends the
  token for one call at a time and ends the process when closed.

## The verdict, the jobs and their logs

- **Verdict:** One of `queued`, `running`, `success`, `failure`, `cancelled`, or `unknown` across every run of the
  commit: `failure` as soon as one failed, `running` or `queued` while one is unfinished, otherwise `cancelled` or
  `success`. `unknown` states why in its detail (for example, no build of the commit yet).
- **Job:** The smallest unit the forge reports with its own result and log: on GitHub and GitLab a job, on
  Bitbucket a step, on Jenkins a stage with its own log or else the whole build. Its name is
  `<workflow or pipeline> / <job>` spelled as the forge spells it; its result is its outcome in lower case, or its
  state while unfinished.
- **Which jobs:** Every job the forge reports once the verdict is `failure` or final; none while `queued` or
  `running`, so a running build costs one question per round.
- **Which logs:** `logs` is `none` (no logs, jobs still listed), `failure` (each failed job's log, the default when
  absent), or `all` (every job's log once final). A project file's `builds.logs` accepts only `failure` or `all`
  because a task following its pushes needs a failed job's log.
  - Each log is the job's **plain text**, its last 64 KiB. A reader whose forge sends an archive or splits a job
    into per-step files unpacks and joins the steps in order (one header line each) before taking the end.
  - Limits: at most 50 jobs and 2 MiB of logs in all. Past 32 logs of 64 KiB, each keeps an equal share of its end
    so the answer fits one varlink message.

## When the forge will not answer

Refusals are distinct errors rather than verdicts, so both Porelo and the task tell them apart:

| Refusal | When | What Porelo does |
|---|---|---|
| `RateLimited` | the forge's limit is used up; `retryAfter` says for how long | asks again after it |
| `CredentialRefused` | the forge does not take the token, or it lacks the scope | asks again in 10 minutes |
| `NoSuchRepository` | the forge shows the token no such repository | asks again in 10 minutes |
| `Unreachable` | the forge did not answer, or answered something that is not an answer | asks again next round |

A reader that cannot be started, or fails, is an installation fault, and Porelo reports it in the task's
`buildProblem`.
