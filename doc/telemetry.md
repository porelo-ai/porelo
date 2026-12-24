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
