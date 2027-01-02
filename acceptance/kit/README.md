# Acceptance Kit

Drives a real machine over ssh from a Cucumber scenario - as a person at a terminal, and as a
script that nobody is watching. Published to Maven Central as
`org.fuin.porelo:porelo-acceptance-kit`, so a repository that is not this one resolves it in test
scope with no checkout of Porelo.

Two consumers today: [this repository's own suite](../suite/README.md), and each agent repository's
acceptance suite. What they share is everything here; what differs is their feature files.

## Using it from another repository

One dependency, test scope. It brings Cucumber, the JUnit platform, the ssh client and AssertJ with
it.

```xml
<dependency>
    <groupId>org.fuin.porelo</groupId>
    <artifactId>porelo-acceptance-kit</artifactId>
    <version>${porelo.version}</version>
    <scope>test</scope>
</dependency>
```

A JUnit suite that names the kit's glue package, and your own beside it if you have one:

```java
@Suite
@IncludeEngines("cucumber")
@SelectClasspathResource("org/example/acceptance")
@ConfigurationParameter(key = "cucumber.glue",
        value = "org.fuin.porelo.acceptance, org.example.acceptance")
public class AcceptanceIT { }
```

Failsafe, with these system properties. The suite is off unless `porelo.acceptance.host` is given,
so an ordinary build is unaffected:

| property | meaning |
|---|---|
| `porelo.acceptance.host` | The machine. Naming one is what turns the suite on. |
| `porelo.acceptance.user` | Who to connect as. |
| `porelo.acceptance.key` | Private key file. Or `PORELO_ACCEPTANCE_KEY` in the environment, holding the key itself - which is how CI does it, so that no key is ever written to a filesystem. |
| `porelo.acceptance.as` | Whose Porelo to drive, when it is not the connecting user. |
| `porelo.acceptance.features` | Where feature files live, repository-relative, so an annotation lands on the right line. Default `src/test/resources/`. |
| `porelo.acceptance.runtime` | `gvisor` runs the tasks of every project under gVisor: each project file the kit writes says `runtime: gvisor`, unless the scenario's own YAML names a runtime, a script that writes such a file itself puts `project_runtime` into its project block, and a scenario fails, naming the task, when podman recorded another runtime for it. The machine needs gVisor installed. Unset or empty changes nothing; any other value is refused. |

## The message filter in every account

Porelo sends no message its filter has not passed, so a run without the filter `porelo-message-sluice` packages
would fail the first scenario that talks, as something else. Before an account's first scenario, `MessageFilter`
installs the filter into it at `$XDG_DATA_HOME/porelo/adapters/<name>/adapter`, mode 0700, where
Porelo looks first; nothing is installed machine-wide. `<name>` is the adapter name the filter's own `describe` gives,
asked on the machine after the digest is checked (30 seconds, 64 KiB): Porelo refuses an adapter whose directory is
named otherwise. A describe that fails, or gives no valid name, stops the install naming the filter. When it cannot, every scenario of that account fails
naming the filter.

- **The newest snapshot** is taken from Artifactory, whose folders for the `.deb` and the `.rpm` are named in one
  place: `src/main/resources/org/fuin/porelo/acceptance/message-filter.properties`. Before the run's first account,
  the kit lists each folder through Artifactory's storage API, takes the newest `~snapshot.N` of the package's name
  and reads the sha256 Artifactory names for that file. On the machine, the account takes the `.deb` where
  `dpkg-deb` is installed and the `.rpm` where `rpm2cpio` and `cpio` are, downloads it with `curl`, checks that
  sha256 before anything else, unpacks it into a private directory (`dpkg-deb -x`, or `rpm2cpio | cpio -idm`) and
  copies out `usr/libexec/porelo/adapters/sluice/adapter`. A package whose digest differs is never unpacked,
  and an older filter stays untouched until a checked one replaces it, so a failure installs nothing. When Artifactory cannot be read,
  the run stops naming the filter and what Artifactory answered.
- **The override** is `PORELO_ACCEPTANCE_FILTER` with `PORELO_ACCEPTANCE_FILTER_SHA256` in the environment of the
  run: the absolute path of a filter executable on the machine and its sha256, installed in place of the snapshot,
  for a build not yet published. One without the other is refused.

The machine needs `curl` and `dpkg-deb`, or `curl`, `rpm2cpio` and `cpio`, for the snapshot, and `sha256sum` for
either; the machine running the kit reaches Artifactory over https.

## porelo-mcp in every account

Porelo refuses to start a task of a project with an `mcp` section on a machine without `porelo-mcp`, so a run
without it would fail each such scenario at its start. Before an account's first scenario, `McpServer` installs
the newest snapshot the same way into `$XDG_BIN_HOME/porelo-mcp`, beside the account's own porelod, where porelod
looks first. Its folders are named in `src/main/resources/org/fuin/porelo/acceptance/mcp-server.properties` (the
packages hold `usr/bin/porelo-mcp`); its override is `PORELO_ACCEPTANCE_MCP` with `PORELO_ACCEPTANCE_MCP_SHA256`.

## The program that runs the containers

A scenario that has to hold whatever program podman runs containers with names it: `Given podman runs this account's
containers with crun`, or with `runsc`. For `runsc` the machine needs gVisor, installed by Porelo's own
`porelo-gvisor.sh install`, as a leg does it; the step fails without it. `ContainerRuntimeSteps` puts one file of its
own into the account's `containers.conf.d`, which names the installed program with its flag `ignore-cgroups` and, where
SELinux is on, turns labels off. The step fails unless `podman info` then names the program, and the file goes at the
scenario's end, after its tasks. With `ignore-cgroups` the limits of memory, processors and processes do not hold for a
task made this way, so no scenario about them runs with `runsc`.

`When a task called "..." is started in "..." without an agent and left running` starts the kind of task these
scenarios use.

## Builds that start containers

`Given a project called "..." of class "..." whose builds start containers` makes a project whose image holds two small
Maven builds, one with Testcontainers and one with the docker-maven-plugin, and every library they load, so a task
without a network runs them. The project file names the one image their containers are made from, pinned by its digest.
In a task, `/opt/container-builds/calls.sh` is sourced for `build NAME ARGUMENT...` and for the few calls of the Docker
API a scenario makes itself. The files are in `src/main/resources/org/fuin/porelo/acceptance/container-builds`.

## Two vocabularies

Steps live in three classes - `TerminalSteps` for the machine and the terminal, `PoreloSteps` for the
vault and task setup a scenario needs before the thing it is about, `PackageSteps` for what a
package put on the machine - and the difference between the two halves is the point:

- **`Given a terminal on the machine` / `When I run "..."`** - a person is watching. A real pty,
  100 columns by 40 rows, `xterm-256color`, echo off.
- **`When a script runs "..."`** - nobody is. No pty, so `isTerminal()` is false at the far end.

A `porelo task start NAME --project PROJECT` typed with `I run` gets a command appended that prints
`porelo-kit-start-<n>-ended <exit>` on a line of its own once the line ends, so the wait for the
agent's session fails as soon as a start ends with an error, naming its exit and the terminal's
last 40 lines, instead of waiting out its bound.

Half of what a suite exists for is "does not ask when nobody is there", and a suite that always
allocates a pty tests one side of every one of them.

A script of several lines (`When a script runs:`) that names `ask_daemon` or `daemon_python` has both functions,
from the kit's `daemon-calls.sh`. `ask_daemon SECONDS CONTRACT/METHOD [REQUEST]` asks the daemon over HTTP on its
socket with `curl`, which the machine needs, and prints the answer on one line. `daemon_python` prints what a Python
script begins with to ask it: `daemon_ask`, `daemon_stream` and `daemon_paths`. A file the script writes for a later
script takes the shell function along with `declare -f ask_daemon`.

`${NAME}` in a command is replaced from the environment of the machine *running the suite* before
it is typed - for a model or a version CI chooses per run. A missing variable fails the step by
name rather than typing the placeholder.

## A secret never appears, and the steps are shaped so it cannot

A credential enters the machine through a terminal with echo off (`When I type the value of
"VARIABLE"`) or through a script's standard input (`When a script runs "..." with the value of
"VARIABLE" on standard input`). Never on a command line: argv is readable by every process on the
machine.

Every assertion about a secret is by the **name of the variable** - `the terminal does not show
the value of "VARIABLE"`, `its output does not contain the value of "VARIABLE"` - and fails with a
boolean, not a diff. An assertion that failed by printing the expected value would put the
credential into the run log and into the report.

`Given the environment variable "VARIABLE" is set` **skips** a scenario the runner cannot prove, so
a fork or a machine without the credential gets fewer scenarios rather than a red run that says
nothing about the product. Skipped shows as skipped in the summary; it is not counted as passed.

## A fact is read from a field, never from printed text

What porelo prints is for a person, and its words may change; a field of a `--json` answer keeps its
name. So the kit's own steps read every fact about a task or an agent from `porelo task status
--json`, `porelo task list --json`, `porelo task start --detach --json` and `porelo agents --json`,
and fail naming a field that is missing, with the keys that are there. `task status --json`
answers a task that is not there with exit 0 and `state` `absent`; a step fails on that with
`task absent` before it looks for any other field. `porelo agents --json` must exit 0: a broken
package on the test machine is a real fault.

A scenario reads a command's answer with two steps, after `When a script runs "... --json"`:

- **`Then its JSON answer has "<path>" equal to "<value>"`** - the value at the path, compared as
  text.
- **`Then its JSON answer has no entry in "<path>" whose "<key>" is "<value>"`** - the path must name
  an array, and every entry must carry the key: entries that lost it would pass whatever they
  held.

A path is dot-separated keys with `[n]` for an array's entry, such as `agents[0].defaultProvider`,
`tasks[2].forgeBranch` or `repositories.own`; a key that holds a dot or a bracket is written
`["key"]`. A boolean, a number or null compares by its JSON text (`true`, `false`, `2`, `null`); a
string by its value, without quotes. So a JSON null compares as the text `null`, and this step
cannot tell it apart from the string `"null"`. A path that is not there fails the step naming it, the keys
present where it failed, and the answer cut to 2000 characters; an answer that is no JSON fails
showing what was printed.

A scenario that asserts the printed form itself - a page or a notice a person reads - keeps reading
the text, and its feature says so in a comment.

## One connection for the run, a terminal per scenario

`Machine.shared()` is the run's single ssh connection, opened the first time a scenario asks and
closed after the last. A terminal is a channel on it and is the scenario's own. A connection per
scenario was measured at about eighty connects in two minutes, and a rented machine's sshd refused
two of them; nothing was wrong with the machine or the product.

## A wait stops when an agent loops

A wait on the terminal ("the terminal shows", "within N seconds the terminal shows") looks every two
seconds at what has scrolled into the history of every task the account runs and at the marker count
in its declared tool-call record. Script waits run by `Repeated` use the same check between tries.
The wait stops at once, naming what repeated and where, rather than waiting out its time:

- **when the tool failure the scenario declared has scrolled by three times since the step began.** An
  agent repository declares its agent's wording once, in a feature's `Background`:

      Given a tool failure on the screen looks like "✘ Write"

- **when the declared marker occurs three times in additions to the agent's own tool-call record.**
  For an agent whose compact view redraws in place, declare its record directory and file suffix
  beside the marker:

      Given a tool failure on the screen looks like "option requires an argument"
      And the agent records tool calls under ".sessions" in files ending in ".jsonl"

  The directory is relative to the agent's home in the task container. It accepts only letters,
  digits, dots, underscores, slashes and dashes, with no `..` or leading slash; the suffix accepts
  the same characters except slashes. Every look reads the newest matching file, including in
  subdirectories. Only its path and marker count leave the container. Each task's record counts
  from that file's first sight in the wait, including a file first seen after the wait began;
  history still counts from the wait's first look, or from nothing for a task that appears later.
  History and file counts are not added together. The marker matches literal file text, so a
  JSON record needs a marker that survives its escaping. A bare call right after a refused one
  prints nothing and so carries no marker; declare what such a call looks like in the record, and
  the first one after each marker on the same line, before the next marker, counts as another try:

      And an empty tool call in its records looks like '\\"output\\":\\"\\"'

  The step's quotes turn `\"` into `"`, so a backslash the record writes right before a quote is
  doubled.

  An empty call anywhere else - with no marker before it on its line, a second one after a marker,
  or on a later line - is a quiet command that worked, and no try.

- **when one line has scrolled by more often than `porelo.acceptance.repeats` allows** (25 if unset),
  declared or not. Lines without a letter or a digit, such as the bottom edge of a box, do not count.

A wait whose answer is not on the terminal, such as an agent's reply held for a person, runs its check
again under the same watch instead of looping in a script of its own:

    Then within 240 seconds a script running "porelo talk held | grep -q 5555" exits zero

or `within 240 seconds this script exits zero:` with the script as a doc string. It tries every three
seconds.

What scrolled into the history, not what is drawn: a spinner, a timer and tmux's status bar redraw in
place and never get there. A compact view may also redraw failed tool calls in place, which is why
the optional record source exists. Without growing history or a declared record containing the
marker, there is nothing to count and waits run their full time.

## A stand-in MCP server

`McpServerSteps` starts MCP servers outside of Porelo on the machine, gives them their tools and reads which requests
reached them. One process, the script `stub-mcp-server.py`, serves each server at `https://127.0.0.1:<port>/<name>/mcp`.
It needs `python3` and `openssl`.

| step | what it does |
|---|---|
| `Given a stand-in MCP server "search" of revision "2025-11-25" with the tools "read_a, write_a"` | Starts it; it wants a key. The revision is `2025-11-25` or `2026-07-28`. |
| `Given a stand-in MCP server "docs" of revision "2026-07-28" without a key and with the tools "read_a"` | Starts one that takes no key. |
| `Given the stand-in MCP server "search" offers these tools:` | Gives it other tools, a JSON array as `tools/list` answers it. |
| `Given the stand-in MCP server "search" lists its tools in pages of 1` | Cuts its list into pages. |
| `Given the stand-in MCP server "search" answers with events` | Answers as server-sent events, each message over several data lines. |
| `Then the stand-in MCP server "search" received "tools/call read_a" 1 time(s)` | Counts a method, or a call of one tool. |
| `Then every request at the stand-in MCP server "search" carried its key` | And that there was a request. |
| `Then no request at the stand-in MCP server "docs" carried a key` | And that there was a request. |
| `Then the stand-in MCP servers received no request at another address` | No other path and no query. |

- **Address and key** lie on the machine for a scenario's scripts, in `$HOME/porelo-stub-mcp-server/servers/`:
  `<name>.url` and `<name>.key`. The key is made there; store it from the file, on standard input.
- **Its certificate** is signed by a throwaway authority, added to the account's `ca-certificates.pem` and taken out
  again when the scenario ends, passed or failed.
- **The request log** holds methods, tools and addresses, never a key, an argument or a session.

## A stand-in telemetry collector

`CollectorSteps` starts a collector on the machine at `127.0.0.1:4318`, where Porelo looks when nothing is configured,
and reads what arrived. It is the script `stub-collector.py` and needs `python3`; it fails when the port is taken.

| step | what it does |
|---|---|
| `Given a stand-in telemetry collector` | Starts it. A daemon started after it sends from its start; one that runs already, within a minute. |
| `Given a stand-in telemetry collector on a port of this account's own` | Starts it where no other account's collector answers, for a scenario that names it as a destination and stops it. Porelo sends nothing there by itself. |
| `Then within 30 seconds the collector has the span "task list" of "porelo" in the trace "<id>"` | A span by its name and its program. |
| `Then within 30 seconds the collector has the line "<text>" of "porelod" under "task list" of "porelo" in the trace "<id>"` | A `span` or a `line`, at any depth below a span. |
| `Then nothing the collector received holds "marker"` | Searches every request, of measures too, and fails when none arrived. |
| `When the stand-in collector is stopped` | Ends it; what it received can still be read. |

**Name the trace yourself**, with `TRACEPARENT="00-<32 hex digits>-<16 hex digits>-01"` before the command: every
account of the machine that runs Porelo sends to this port.

## Adding steps of your own

Take the same `World` in your constructor. It is the machine, the terminal and the last script's
output for one scenario, handed to every glue class by the picocontainer factory - which is why
that dependency is here: without it each glue class gets its own instance and two steps that look
like they share a terminal are typing into different shells.

```java
public class AgentSteps {
    private final World world;
    public AgentSteps(World world) { this.world = world; }

    @Then("the agent answers")
    public void theAgentAnswers() throws IOException {
        world.terminal().await("PORELOLIVE", Duration.ofSeconds(240));
    }
}
```

A suite made only of the kit's steps needs no glue class at all.

## Checking how a chain grows

`org.fuin.porelo.acceptance.growth` checks that a chain's cost grows in proportion to its size. A plain JUnit test
takes it, with no machine and no Cucumber. `GrowthExtension` hands the test a `Growth`. The test names the sizes, what
they count and the limits, and gives the workload of each size:

```java
@ExtendWith(GrowthExtension.class)
class ListGrowthTest {
    @Test
    void aListCostsInProportionToItsItems(Growth growth) throws Exception {
        growth.unit("item")
                .sizes(1000, 2000, 4000)
                .limits(new Limits(3.0, 2.5, 3.0, 12 * 1024))
                .check(size -> new ListRead(size));
    }
}
```

- **The workload:** `Workload.Sized` makes the workload of one size. What it sets up there is not measured. A
  workload that holds sockets or threads also implements `AutoCloseable`, and is closed after its size.
- **The runs:** each size runs five times unmeasured first, so that the JIT has compiled it. Then it runs five times
  measured, and each figure is the median of those runs (`runs(warmups, runs, recordedRuns)` changes the counts).
- **What is measured:**
  - wall time;
  - the bytes every thread of the JVM allocated, exact, from `ThreadMXBean`, so a thread the chain starts and ends
    counts too, and so does any other work running meanwhile;
  - the CPU time of the JVM's platform threads.
- **The JFR recording:** last, the size runs under JFR. The recording is kept as `target/growth/<Test.method>-<size>.jfr`,
  or under the directory `porelo.growth.dir` names, so a Build can keep it as an artifact. From it the table reads the
  GC pauses and the five methods with the most CPU samples and the most allocated bytes, each named by its first frame
  outside the JDK. The recording leaves out the JVM's environment, its system and security properties and its command
  line, so no secret a Build step passed in lands in the artifact.
- **The table:** it goes into the build's log, and to `<Test.method>.txt` beside the recordings, whether the check
  holds or not.
- **The limits:** they are growth, never fixed milliseconds, so a check holds on any runner:
  - each step to a larger size may cost at most a factor of the smaller one, stated for a doubling. A linear chain
    doubles and a quadratic one quadruples. `Limits.linear()` allows 2.5 for bytes, 3 for time and 3 for CPU.
  - optionally, at most a number of allocated bytes per unit of size at every size, taken from a measured figure.
  - `Limits.UNCHECKED` leaves time or CPU out. A chain of a few milliseconds on a shared runner carries other work's
    stalls in both, so its check is bytes alone, which are exact. Bytes are always checked.
- **A broken limit:** it fails the test with an `AssertionFailedError` that names each limit, what it allowed and what
  was measured, and holds the table.
- **A JVM that cannot count allocated bytes or thread CPU time, or a size that measured none:** it fails the check
  rather than pass it.
- **One check at a time:** other tests running in the same JVM meanwhile count in its bytes, so a growth test is not
  run in parallel with others.

## What will not change without a note here

`Terminal`'s size, term type, echo mode and the two patiences are what a scenario is written
against; a published kit is a promise about that shape. The constants are public and documented on
the class, and a change to any of them is a change to every consumer's scenarios.
