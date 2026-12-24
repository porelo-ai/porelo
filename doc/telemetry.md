# Traces, measures and log lines

You want to see what a command did, how long each step took and where it failed. Porelo can send that to a
**collector**, a program that receives such data in the OpenTelemetry format (OTLP) and shows it.

- **Nothing to switch on:** Porelo looks for a collector on your own machine and sends to it while one answers.
- **Without a collector nothing is recorded or sent**, and every command works as usual.
- **No secret and no content leaves:** what an agent, a request or a file says is never part of it.

## Seeing a command as one trace

You want to follow `porelo task list --watch` through Porelo.

1. Start a collector on your machine that takes OTLP over HTTP, with protobuf, on port 4318.
2. Run the command. `porelod` finds a collector that was started after it within a minute.
3. Open the trace in the collector's viewer. End the open list first: a step arrives once it is over. Ended with
   Ctrl-C, the list leaves out its own step; `porelod`'s steps arrive.

A trace is a tree of steps, each with its start, its length and its outcome:

```
task list                      porelo
└─ TaskControl/Watch           porelo, the call
   └─ TaskControl/Watch        porelod, its answer
      └─ podman ps             porelod, a program it ran
```

What `porelod` does for a command is in that command's trace.

A task's gate, its network watcher and its build followers have no step for their whole life: each program and call they
run is a trace of its own, under the names `porelo-gate`, `porelo-clearance` and `porelo-builds`.

## Switching it off, or sending it elsewhere

Two variables decide. A command reads them from your shell, `porelod` from its service's environment:

| Variable | What it does | When it is not set |
|---|---|---|
| `OTEL_SDK_DISABLED` | `true` switches telemetry off: nothing is sent and nothing is said about it | On while a collector answers |
| `OTEL_EXPORTER_OTLP_ENDPOINT` | The collector's address, `http` or `https` | `http://127.0.0.1:4318` |

To set one for `porelod`:

1. Run `systemctl --user edit porelod` and add the variable:

    ```ini
    [Service]
    Environment=OTEL_SDK_DISABLED=true
    ```

2. Run `systemctl --user restart porelod`.

**An address with a user, a key or a query is refused.** Telemetry is then off, for Porelo and for every program it
starts, and one line says so. The path of an address is not checked and is handed on, so no key belongs in it. A
collector that asks for a key cannot be used directly: no header can be set.

**A collector you asked for that does not answer** is named in one line at each start, and the work goes on.

## On a machine several people share

**While no collector runs, another account of the machine can listen on `127.0.0.1:4318` and receive your traces.**
Porelo does not check whose program answers there. Any of these avoids it:

- Set `OTEL_SDK_DISABLED=true`, for your shell and for `porelod`.
- Set `OTEL_EXPORTER_OTLP_ENDPOINT` to a collector of your own.
- Keep a collector running on that port all the time.

## What is recorded

| What | What it carries |
|---|---|
| A command | Its name, such as `task list` |
| A call to `porelod` or to an adapter | The operation's name and its outcome, the adapter's name, and the task it is about |
| A program Porelo runs, such as `podman`, `git` or `ssh` | Its file name, its exit code, and its subcommand where Porelo has it on a fixed list |
| A request to a model provider, a forge, an MCP server or a package repository | The service's name, its host and port, the kind of request, the status, the sizes and the number of tries |
| A log line of `porelod` or of a command | Porelo's own fixed words for it, the kind of error by its class name, and the step it was written in |

Beside the steps, Porelo sends measures: how long commands, calls, programs and requests took and how they ended. A
measure never names a task.

## What never leaves

- **Secrets:** a token, a password, a key.
- **Content:** a prompt, a request's or an answer's body, a file, a message.
- **What you typed beside a command:** its arguments and the values of its options.
- **A full address:** a path or a query of a request.
- **The rest of a log line:** what an exception, a request, a path or another program said is printed in the log on
  your machine as always, and is not sent.

**Names you choose do leave.** Whoever reads the traces sees the names of your tasks, and the name your project file
gives an outside MCP server or a package repository, as it is written there. Put nothing confidential into such a
name.

**A service a task calls gets a random trace number.** While a collector is used, Porelo sends its own `traceparent` with
each request to a model provider, a forge, an MCP server or a package repository. It says nothing about you or the task.

## What is not traced

- **The inside of your system's programs**: `podman`, `git` and `ssh` get no trace from Porelo, so what they do is not
  seen. Some short starts of `git`, `ssh` and their key tools have no step of their own either.
- **The container terminal**: what happens in a task's terminal is not recorded.
- **`porelo-host`**: the host's own program sends nothing.
- **What runs in a task**: a helper of Porelo inside a task's network looks for no collector, since the port there is
  the task's own. A trace a task sends with a call is only linked, never continued.

## What the programs Porelo starts get

Porelo hands an agent adapter, a build reader, an ecosystem adapter, a transport and the message filter the two
variables above, so they send to the same collector or not at all. No other setting of the collector is handed on,
since it may hold a key.

**A transport reaches that one address and port and no other for it.** For an offline project's transport the
collector must be on this machine, named by a literal address or `localhost`. A collector given by a name the
transport cannot look up in time gets nothing from it until it can: Porelo says so once, and the transport works on.
A transport cannot choose where its telemetry goes: a secret named `OTEL_…`, `TRACEPARENT` or `TRACESTATE` is refused.
The details are under
[the telemetry collector](security.md#the-telemetry-collector).

## At the end of a command

A command sends what is left before it ends and waits at most half a second for a collector that stopped answering.
What did not arrive by then is lost; the command's result and its exit code stay the same.

## Sending task records to a collector

You want a collector to keep when each task of a project ran, how it ended and what it used.

1. Run `porelo telemetry export add https://collector.example.org:4318 --kind lifecycle --kind numbers --project shop`.
2. Work as usual. `porelod` sends each record within seconds.
3. Run `porelo telemetry export status` to see what was sent and what waits.

**This is apart from everything above.** It is off until you add a collector, the `OTEL_...` variables neither switch it on
nor off, and adding one switches nothing else on.

### What a record holds

Each record is one line of [the event log](security.md#a-tasks-life-in-the-log), as an OpenTelemetry log record of the
service `porelod`. Its body is the line's kind, and its trace is the run's id. It holds these attributes and no others,
each only where the line has it:

| Attribute | What it is |
|---|---|
| `porelo.record.kind`, `porelo.record.sequence` | The line's kind and number |
| `porelo.project`, `porelo.task.id`, `porelo.run.id` | The project, the task's container and the run |
| `porelo.run.outcome`, `process.exit.code` | How the run ended |
| `porelo.run.duration_seconds`, `porelo.run.requests`, `porelo.run.tool_calls` | What the run took and did |
| `gen_ai.usage.input_tokens`, `gen_ai.usage.output_tokens` | Its tokens, named after release 0.1.0 of `semantic-conventions-genai`, OpenTelemetry's conventions for generative AI |

- **The input tokens count the cached ones too**, read and written, as those conventions say: Porelo's `input`,
  `cacheRead` and `cacheWrite` added up, as far as they are known. The output counts the reasoning.
- **Never sent, and no choice for it**: a prompt, a tool's or the agent's output, the line's own text, and every other
  kind of line. The names of the project and the task do leave.

### A run's span

A collector that gets `lifecycle` also gets one span for each ended run, made from the line that ends it. It is named
`task run`, goes from the run's start to the time of that line, and stands in the trace the run's log records name. It has
the status error for a run that failed. Its attributes are `porelo.task.id`, `porelo.run.id`, `porelo.record.sequence`,
`porelo.project`, `porelo.run.outcome` and `process.exit.code`, and no others.

- **There is one span for a run and none for a tool call.** Its id is made from the run's, so a span sent twice is the same
  span.
- **A span can be too long**: where nobody saw the run end, such as after a restart of the machine, it ends when Porelo
  noticed. The run then has no `porelo.run.duration_seconds` in its log record.
- **A run that is still open has no span yet.**

### The runs' numbers as metrics

A collector that gets `numbers` also gets five sums that only grow:

| Metric | Unit | What it adds up |
|---|---|---|
| `porelo.task.runs` | `{run}` | Ended runs |
| `porelo.task.run.time` | `s` | How long they took |
| `porelo.task.requests` | `{request}` | Their requests to the provider |
| `porelo.task.tool_calls` | `{call}` | Their tool calls |
| `porelo.task.tokens` | `{token}` | Their tokens, with `gen_ai.token.type` `input` or `output`; the input counts the cached ones as above |

Their attributes are `porelo.project` and `porelo.run.outcome`. **Neither the task nor the run is one**, since each would
make a series of its own for ever.

- **A number that is not known adds nothing**, such as the tool calls of a stopped run or the time of one whose end nobody
  saw: a sum is that of what the event log says, and a sum no run has a number for is not sent.
- **Each send carries the whole sums since the collector was added**, under an id of its own, so one that arrives twice
  counts once and the newest makes up for all that did not arrive. Removing a collector and adding it again starts new
  sums.
- **Their start is the time the collector was added, with `--from` too**: runs that ended before then are in the sums, and
  look as if they had ended after it. A graph over time shows them as one step at the first send.

### When the collector does not take them

No task waits for a collector: the records are read from the event log, and what is missing is sent later, also what
was written while `porelod` was not running. Each collector has a position
of its own for the log records, for the spans and for the metrics, and each moves only after its answer. A collector that
takes no spans still gets the log records and the metrics:

| Its answer | What happens |
|---|---|
| Taken | The next lines are sent, up to 100 at once |
| Taken in part | The same; what it refused is counted, since the protocol forbids sending such a batch again |
| None within 5 seconds, or 429, 502, 503, 504 | The same lines are sent again after 5 seconds, then after waits that double up to 60 seconds; a longer wait it asks for is kept up to 60 seconds |
| 400 or 413 | The batch is halved until the refused line stands alone. It is passed over and counted once the collector took a line behind it and refused this one again |
| 400 or 413 to 10 lines in a row, or to all there are | Nothing is passed over; all of it is tried again after 60 seconds |
| Any other status | Nothing is passed over; it is tried again after 60 seconds |

- **No refusal passes a metric over**: whatever the status, the next sums go out with the next line about a run's numbers,
  after 60 seconds at the earliest, and hold everything.
- **A collector can refuse a span whose start lies far back**, as after `--from`. With 400 it is passed over like a line.
- **A record can arrive twice**: when the collector's answer is lost or `porelod` ends before it came, the batch is
  sent again. So can a line the collector took behind one it refused, when `porelod` starts anew before that one was
  settled: the position is one number, and it stands before the refused line. The task, the run and the sequence
  together tell a double.
- **One silent collector holds up another by 5 seconds at most** for each try, since only one of its log records, spans and
  metrics is tried at a time, and `porelod`'s end by nothing.
- **A log that no longer holds the last line sent stops that collector**, and so does a file of the export that cannot
  be read: `status` and `porelod`'s log say so, and nothing is sent from the start. Removing the collector and adding
  it again goes on from there.
- **A line of the log that does not read stops it too**, once the lines before it were sent. The reason names the line:
  remove the collector and add it again, with `--from` and the number behind that line.
- **An `https` collector is checked against the authorities built into Porelo.** One whose certificate comes from an
  organization's own authority cannot be used: `ca-certificates.pem` does not count here.
- **No key can be given**, so a collector that asks for one answers 401 or 403.
