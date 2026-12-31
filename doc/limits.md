# Time limits

Every time limit Porelo keeps is a default multiplied by one of four factors, so a slow network or slow
machine is handled by one setting instead of a new build. Each factor is 1.0 unless set under `limits:` in
[the account's settings](configuration.md).

| Factor | What its limits wait for |
|---|---|
| `services` | An answer from outside: a forge, an API, a download, a homeserver, or another Porelo program |
| `machines` | A program, container, or machine starting, stopping, or running a command |
| `polling` | How long until something is checked again, and how long an answer is cached before asking again |
| `retries` | How often a failed step is retried, and the pause before each try |

## Scaling rules

- **`services` and `machines`**: each limit is its default times the factor, rounded up to a whole
  millisecond (2.0 doubles a timeout).
- **`polling`**: each interval is its default times the factor (2.0 polls half as often).
- **`retries`**: the try count is the default times the factor, rounded up and never less than one; each pause
  is the default pause times the factor.
- **Task image builds**: a task image's apt download timeout, its bound on a slow mirror and its retries follow
  `services` and `retries`, so an image built under different factors reads as stale. The whole build may take
  10 minutes under the larger of `services` and `machines`.
- **Loading an image**: an image a task image is built from that is not on the machine may take 10 minutes to
  load, under `services`. Podman's `registries.conf` names its mirrors: one takes over from a source that refuses,
  never from one that stalls, and the message then names the image, not the mirror.
- **A repository host's first answer**: a host that takes the connection and stays silent is left out after 30
  seconds, under `services`, at every question a start asks first, over https and ssh, the organization's
  repositories and a repository this machine has no copy of yet included. A key that waits for a touch counts the
  same. The copy that follows an answer is not held to it, however large it is: a host that falls silent within one
  is waited for 10 minutes.
- **A forge adapter's call**: one call to a forge adapter may take 330 seconds, under `services`. A wait the
  adapter does at the forge, such as for a new fork to read, lies within that one call.
- **Local program startup**: a local program becoming ready uses `machines`, not `services`. This applies to
  an agent, a build reader, an ecosystem adapter, the task's MCP program, and the `git log` used to read a
  review's makers.

## What is not scaled

- **User decisions**: an agent's run limit, how long a card or a token holds, and how long records are kept.
- **Human interaction time and token lifetimes**: how long a person has to type a password or answer a
  redirect, how often a person may type a wrong passphrase, how long a token is assumed to last when its
  service names no end, and the renewal margin before that end.
- **Non-time values**: sizes, counts, and protocol values follow no factor.

## The limits line

The four factors travel between programs as one string, the limits line:

```
services=1.0,machines=1.0,polling=1.0,retries=1.0
```

### Syntax and validation

- **Pairs**: comma-separated `name=value` entries, each of the four names at most once, in any order, with no
  spaces. An omitted name defaults to 1.0.
- **Values**: decimals from 0.1 to 100 with a dot and at most two digits after it (`1`, `1.5`, `0.25`). No
  sign, exponent, comma, or leading zero.
- **Canonical output**: written with all four factors in the order shown above, each with at least one digit
  after its dot.
- **Refusal**: an empty line (never treated as defaults), an unknown name, a duplicate name, a part that is
  not `name=value`, or a value outside the grammar or range is refused before any work runs. The program exits
  with code 64 and prints `--limits: <what is wrong>`.

### How the line travels

- **`porelo-host`**: reads the factors from `/etc/porelo-host/host.yml` (under `limits:`, written by the
  host's role), never from a person's file. A missing file means all four at 1.0; an invalid file stops
  `porelo-host` non-zero, naming the file and what is wrong.
- **Agents, build readers, and ecosystem adapters**: take `--limits <line>` before the mode or verb
  (`<program> --limits <line> serve <socket>`). Their shared main hands the factors to `withLimits` before
  serving; a program with no time limits of its own needs nothing. Without the option, all four default to
  1.0 so the program still runs standalone. Porelo passes its own factors to every agent, build reader, and
  ecosystem adapter it starts, including at 1.0.
- **Other programs started by Porelo**: each receives the starting account's factors (and `porelo-host` passes
  its own factors to any transport it runs for a room):
  - `porelo-mcp` (after its other options, matching its binding order):
    `porelo-mcp serve --task <container> --socket <socket> --daemon-socket <daemon socket> --limits <line>`
  - Message filter (before any other argument):
    the filter adapter `--limits <line> --mail <dir> ...`
  - Message transports (before the verb):
    `adapters/<name>/adapter --limits <line> <verb> ...`
- **`porelo` itself**: takes a leading `--limits <line>` to replace the account's factors while keeping every
  other account setting. `porelo-host` passes its own factors this way when running `porelo` under a dynamic
  user (which reads no account settings), and passes no `--limits` when running `porelo` as a person (which
  follows that person's settings).
- **Programs `porelod` does not start**: read the account's line with `porelo limits --line`, which prints what
  `porelod` hands on and exits non-zero, printing nothing, when `config.yml` does not read
  ([details](commands-details.md#limits)).
- **Tasks (`PORELO_LIMITS`)**: a task receives the line in `PORELO_LIMITS`, named by `--env` on container
  creation with its value in podman's environment, fixed when the task starts.
- **Task sidecar and hooks**: a task's sidecar carries the line in its `limits` field for the task's hooks.
  The reader hook passes it to `porelo shield read` so that helper runs under the task's starting factors.
- **Sidecar refusal**: a sidecar missing `limits` or carrying a refused line is refused (a task started by an
  older Porelo is recreated). The hooks write the refusal, naming the field, to the task's `hooks.log`. At
  `poststop`, the supervisor hook still stops the helpers recorded in the task's state directory.

## Implementation and test cases

`org.fuin.porelo.wire.LimitFactors` in `porelo-wire` reads, writes, and applies the line for every Java
program. A program in another language follows the grammar above; the contract test cases—each valid line with
its four factors and canonical form, and each refused line with what its refusal names—are published beside
that class in `porelo-wire` as `limit-factors-cases.json`.
