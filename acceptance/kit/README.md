# Acceptance Kit

Drives a real machine over ssh from a Cucumber scenario - as a person at a terminal, and as a
script that nobody is watching - and reports where GitHub shows it. Published to Maven Central as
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
| `cucumber.plugin` | Include `org.fuin.porelo.acceptance.GitHubReport` for the two GitHub surfaces below. |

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
credential into the run log and into the annotation on the feature file.

`Given the environment variable "VARIABLE" is set` **skips** a scenario the runner cannot prove, so
a fork or a machine without the credential gets fewer scenarios rather than a red run that says
nothing about the product. Skipped shows as skipped in the summary; it is not counted as passed.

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

## Adding steps of your own

Take the same `World` in your constructor. It is the machine, the terminal and the last script's
output for one scenario, handed to every glue class by the picocontainer factory - which is why
that dependency is here: without it each glue class gets its own instance and two steps that look
like they share a terminal are typing into different shells.

```java
public class ClaudeSteps {
    private final World world;
    public ClaudeSteps(World world) { this.world = world; }

    @Then("the agent answers")
    public void theAgentAnswers() throws IOException {
        world.terminal().await("PORELOLIVE", Duration.ofSeconds(240));
    }
}
```

A suite made only of the kit's steps needs no glue class at all.

## The report contract

`GitHubReport` writes two things, and **each has its own switch** - treating them as one is how a
local run either prints workflow commands nobody can see or silently writes nothing:

- **Inline annotations**, when `GITHUB_ACTIONS` is set. One line per failed scenario:

  ```
  ::error file=<features>/<path>.feature,line=<scenario line>,title=<scenario>::<message>
  ```

  The file is repository-relative (`porelo.acceptance.features` plus the classpath path), the line is
  the **scenario's**, not a step's - the sentence somebody wrote is what they have to change - and
  the message is the step's own, capped at 900 characters with `... (see the run log)`, because
  GitHub truncates an uncapped one at a point nobody chose. Newlines, `%`, commas and colons are
  escaped as workflow commands require.

- **A job summary**, when `GITHUB_STEP_SUMMARY` names a file. Appended, so several modules in one
  job stack rather than overwrite:

  ```
  ## Acceptance

  Run against a real machine, over a real terminal.

  | | Feature | Scenario | | Time |
  |---|---|---|---|---:|
  | :white_check_mark: | `task/task-commands.feature` | every task command answers for itself | 10/10 | 3120ms |
  | :x: | `vault/vault-commands.feature` | putting a credential needs a name | | 402ms |

  **41 of 42 passed.**
  ```

  One row per **scenario**, with `n/m` where an outline has examples: an outline of ten is one
  sentence somebody wrote, and ten identical rows is a summary nobody reads to the end. Skipped
  is `:fast_forward:`.

**What must reach the reader, whatever the format.** The frontend found this by making a scenario
fail on purpose: its annotations and summary were correctly formatted and said only *"Test failed.
See exception logs above."*, because the expectation, the actual and the author's own reason were
in an event the report was not reading - and it had been so since the report was written, because
nobody reads a report of a green run. A report satisfies this contract only if a failure carries
all three: **what was expected, what was found, and why the author cared** (the `as(...)` on an
assertion here, the `reason` on an expectation there). Make one fail on purpose before trusting it.

This is the contract the frontend's report follows too, in Dart, from its own test JSON: the same
two surfaces, the same escaping, one row per unit - theirs is the requirement rather than the
scenario, because the id on its `Feature:` line is why the file is there.

To see either locally:

```
GITHUB_ACTIONS=true GITHUB_STEP_SUMMARY=/tmp/summary.md ./mvnw -pl acceptance/suite verify -D...
```

## What will not change without a note here

`Terminal`'s size, term type, echo mode and the two patiences are what a scenario is written
against; a published kit is a promise about that shape. The constants are public and documented on
the class, and a change to any of them is a change to every consumer's scenarios.
