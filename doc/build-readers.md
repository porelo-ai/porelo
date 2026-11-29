# Writing a build reader

A build reader tells Porelo what a forge built: where a branch points and what the build of a commit did. It is a
standalone executable installed on the host that Porelo starts and asks over a socket; it never runs inside a task.

What a task sees of it is in [being told what the build did](running.md#being-told-what-the-build-of-a-push-did).
This page is for writing a reader for a forge Porelo does not read yet.

## Manual status queries

[`porelo build status`](commands.md#build) asks the same installed reader by hand for a branch or a full commit.

- **Configuration:** Repository, API address, and credential entry come from the project's `builds:` declaration.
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

- `BuildMain` answers `describe` with the forge's name and protocol version, and `serve <socket>` with the varlink
  interface `org.fuin.porelo.Build2`.
- Porelo starts a reader as `--limits <line> serve <socket>`, passing its [time factors](limits.md). `BuildMain`
  takes `--limits` before the mode, so a reader built on a `BuildMain` that does not accept it fails at start.
- Before asking anything, Porelo refuses a reader whose protocol version it does not know or that reads another
  forge than the project names.
- If the reader does not serve `org.fuin.porelo.Build2`, the refusal names its executable, the build interfaces it
  serves, and the interface Porelo requires.

## What it answers

- **`forge()`**: the name a project file gives under `builds.forge`, and the name the executable is installed
  under: `/usr/libexec/porelo/builds/<forge>`, or `$XDG_DATA_HOME/porelo/builds/<forge>` for one account.
- **`head(target, branch)`**: the commit a branch points at, or "" when the forge has no such branch.
- **`build(target, commit, logs)`**: what the build of one commit did, across everything the forge ran for it.
- **`openPullRequest(target, branch, title)`** (optional): opens a pull request from the branch into the
  repository's default branch, or returns the one already open from it (asking twice opens one). Without a title,
  it takes the subject of the branch's newest commit.
  - The task's builds helper asks it once at an `online` task's first push as the forge account whose token
    `builds:` names, never the person's (who approves it).
  - On a host whose builds credential is the person's own token, it asks with the task's own forge token made by
    the host for the task's account at its start, and no other; without it no pull request is opened, builds are
    still told, and `task status` says why.
  - Leaving the default in place opens none; Porelo says so in `task status`, and the task runs as before.

### Target and secrets

- `target` carries the repository as the project file names it (parsed by the reader alone), the API's address
  ("" for the forge's own), and the token.
- **A reader keeps no secret:** Porelo reads the token from the vault and hands it over the owner-only socket in
  each call. Never write the token anywhere, and never send it to any host but the forge's API (fetch a log behind
  a redirect to storage without it).

## Answering a pull request's review

The same executable can answer Porelo about a pull request's review over a second varlink interface,
`org.fuin.porelo.Review1`, on the same socket. A reader that also implements `ReviewReader` serves it beside
`Build2` through the same `BuildMain`; one that does not serves `Build2` alone. Porelo refuses an adapter that
serves no review interface, or another review version, before asking it anything.

The contract is `org.fuin.porelo.Review1.varlink` in `porelo-build-api`:

- **`pullRequest(access, url)`**: a pull request's facts — the head repository, the reviewed head, the base, the
  merge base, its state, whether the forge shows it approved at the head, the merge commit and target branch
  (exactly when merged), when the forge merged or closed it as an RFC 3339 time in UTC (exactly when merged or
  closed), and the forge account the token stands for (id and login, absent only when the forge does not say).
- **`pullRequestOf(access, upstream, branch)`**: the open pull request from a branch, or none; it opens none.
- **`comments(access, url, cursor)`**: one page of the whole conversation, one [review profile 2](review-profile.md)
  document of kind `page` that states its own completeness (at most 100 results and 1 MiB), and the cursor of the
  next page.
- **`post(access, url, document)`**: writes one released result (a profile 2 submission of exactly one result) and
  returns the thread it answered or the id of the new thread's root (the forge's native id in decimal).
- **`resolve(access, url, thread)`**: marks one thread resolved as the account the token stands for and answers
  nothing; a thread already resolved is a no-op. A forge with no way to resolve a thread answers
  `ResolveUnsupported` and writes nothing: the thread stays open, and Porelo marks the item not delivered for that
  reason and never sends it again.

### Review access and refusals

`access` carries the forge's REST base URL ("" for its public one) and the token lent for that call alone. Nothing
of the forge's format crosses, no method reaches a verdict (`approved` is read-only from the forge), and Porelo
passes every document as bytes without parsing here. An adapter never logs the token and never puts it in an error.

| Refusal | Meaning |
|---|---|
| `RateLimited` | the forge's rate limit is exhausted |
| `CredentialRefused` | the forge rejected the token or it lacks scope |
| `NoSuchPullRequest` | the pull request does not exist |
| `NoSuchThread` | the thread does not exist |
| `Unreachable` | the forge could not be reached |
| `NotInProfile` | a general or file comment, or anything profile 2 cannot carry, naming the field |
| `ResolveUnsupported` | the forge has no way to resolve a thread |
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
