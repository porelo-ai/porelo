package org.fuin.porelo.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import io.cucumber.java.After;
import io.cucumber.java.AfterAll;
import io.cucumber.java.Scenario;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.fuin.porelo.machines.Ssh;
import org.opentest4j.TestAbortedException;

/**
 * What a scenario can do to a machine, and what it can then say about it.
 *
 * <p>Two vocabularies, and the difference is the point: <em>a terminal on the machine</em> and
 * <em>I run</em> mean a person is watching; <em>a script runs</em> means nobody is. Half of what
 * these scenarios exist for is "does not ask when nobody is there", and a suite that only ever
 * allocates a pty tests one side of every one of them.
 *
 * <p><strong>Complete on its own.</strong> A repository whose scenarios are made only of these
 * steps needs no glue class of its own; one that adds steps takes the same {@link World} in its
 * constructor and acts on the same terminal.
 */
public class TerminalSteps {

    // One command of a line: a start whose task is named first, and its project, as picocli takes
    // it.
    private static final Pattern TASK_START =
            Pattern.compile(
                    "(?:^|[;&|]\\s*)porelo task start ([A-Za-z0-9][A-Za-z0-9._-]*)"
                            + "(?:\\s[^;&|]*)?\\s(?:--project(?:=|\\s+)|-p\\s+)([A-Za-z0-9][A-Za-z0-9._-]*)"
                            + "(?:[\\s;&|]|$)");

    private final World world;

    private final List<String> typedStarts = new ArrayList<>();

    /**
     * Constructor with the scenario's state.
     *
     * @param world What the scenario holds.
     */
    public TerminalSteps(World world) {
        this.world = world;
    }

    /**
     * Closes what the scenario opened: its terminal.
     *
     * @throws IOException If it cannot be closed.
     */
    @After
    public void closeTheTerminal() throws IOException {
        world.close();
    }

    /**
     * Removes every task a failed scenario started in its terminal.
     *
     * <p>A failing step skips the scenario's own removal, and the task stays on the account. On a
     * leg one attended task that died stayed listed, and the two scenarios after it, which start a
     * task of the same name, failed on it too (2026-11-14). As for the tasks {@link LiveTaskSteps}
     * starts: only a failed scenario's, best effort, so a removal that fails does not hide why the
     * scenario did.
     *
     * <p>After {@link #closeTheTerminal()}, which runs first by its higher order: a start still
     * running in the terminal holds its task, and a removal beside it is refused.
     *
     * @param scenario The scenario that ended.
     */
    @After(order = 9000)
    public void removeTheTypedStartsOfAFailedScenario(Scenario scenario) {
        if (!scenario.isFailed()) {
            return;
        }
        for (final String container : typedStarts) {
            try {
                world.machine().run("porelo task remove " + Shell.quote(container) + " --force");
            } catch (final IOException | RuntimeException ex) {
                scenario.log("could not remove " + container + ": " + ex.getMessage());
            }
        }
    }

    /**
     * Reads the container a typed {@code porelo task start NAME --project PROJECT} makes.
     *
     * @param command The command as the scenario types it.
     * @return The container's name, or empty if the command starts no task of a named project.
     */
    static Optional<String> startedContainer(String command) {
        final Matcher start = TASK_START.matcher(command);
        return start.find()
                ? Optional.of(ReadySteps.container(start.group(2), start.group(1)))
                : Optional.empty();
    }

    /** What starts the line a typed start's end prints, followed by its number. */
    private static final String ENDED = "porelo-kit-start-";

    /** A '#' that starts a shell comment: at the line's start or after a blank. */
    private static final Pattern COMMENT = Pattern.compile("(^|\\s)#");

    /**
     * Has a typed line print, once it ends, a line with its exit status, so a wait for the task it
     * starts can tell a start that ended from one still running.
     *
     * <p>Appended to the same line, never typed as a second one: a start that asks a question would
     * read a second line as its answer. The command's text never holds the printed line itself, so
     * an echoing terminal shows no marker before the start has ended.
     *
     * @param line The line as the scenario types it.
     * @param number The start's number in the scenario.
     * @return The line with its end marked, or the line itself where an appended command would not
     *     run after it or would change it.
     */
    static String markingItsEnd(String line, int number) {
        final String command = line.strip();
        // After '&&', '||', '&', '|' or a continuation the appended command would not follow the
        // start's end, and after a '#' it would be part of the comment.
        if (command.endsWith("&")
                || command.endsWith("|")
                || command.endsWith("\\")
                || COMMENT.matcher(command).find()) {
            return line;
        }
        final String complete =
                command.endsWith(";") ? command.substring(0, command.length() - 1) : command;
        return complete + "; printf '\\n" + ENDED + "%s-ended %d\\n' " + number + " \"$?\"";
    }

    /**
     * Reads the exit status a typed start's end printed.
     *
     * @param seen What the terminal has shown.
     * @param number The start's number in the scenario.
     * @return Its exit status, or empty while it has not ended.
     */
    static java.util.OptionalInt endedWith(String seen, int number) {
        final Matcher ended =
                Pattern.compile("(?m)^" + ENDED + number + "-ended (\\d+)\\r?$").matcher(seen);
        return ended.find()
                ? java.util.OptionalInt.of(Integer.parseInt(ended.group(1)))
                : java.util.OptionalInt.empty();
    }

    /**
     * Names the account a failed scenario ran under, in its report.
     *
     * <p>When features run in parallel, each under an account of its own, a failure caused by two
     * accounts meeting - a port, a file under {@code /etc} - reads like one caused by the scenario
     * itself, unless the report says which account it was and a second failure beside it names the
     * other.
     *
     * @param scenario The scenario that ended.
     */
    @After
    public void nameTheAccountOfAFailure(Scenario scenario) {
        if (scenario.isFailed()) {
            scenario.log(
                    "ran as account "
                            + Accounts.forThisThread()
                            + " on thread "
                            + Thread.currentThread().getName());
        }
    }

    /**
     * Closes the run's connections once every scenario has had them.
     *
     * @throws IOException If it cannot be closed.
     */
    @AfterAll
    public static void closeTheConnection() throws IOException {
        try {
            removeTheProjectsTheKitMade();
        } finally {
            Machine.closeShared();
        }
    }

    /**
     * Removes every project the kit made in this run, passed or failed.
     *
     * <p>Here although tearing down is not, because this removes only what the kit itself made: the
     * repository it wrote into the operator's home and its local project file. Once, at the end of
     * the run: a project two scenarios share must outlive the first. Forced removal also clears
     * fixture tasks and unreviewed work, and is best effort.
     */
    static void removeTheProjectsTheKitMade() {
        removeEachAccountsProjects(
                World.takeProjects(),
                account -> {
                    // As the account that made them, named rather than taken from the thread: this
                    // runs on whichever thread ends the run, which need not have held an account.
                    final Machine machine = Machine.forAccount(account);
                    return machine::run;
                });
    }

    /** Opens a way to run commands as one account. */
    @FunctionalInterface
    interface AccountShells {

        /**
         * Opens it.
         *
         * @param account The account.
         * @return What runs a command as that account.
         * @throws IOException If the account cannot be reached.
         */
        AccountShell open(String account) throws IOException;
    }

    /** Runs a command as one account. */
    @FunctionalInterface
    interface AccountShell {

        /**
         * Runs it.
         *
         * @param command The command.
         * @return What it wrote and what it exited with.
         * @throws IOException If it cannot be run.
         */
        Ssh.Output run(String command) throws IOException;
    }

    /**
     * Removes each account's projects, best effort, and returns once every account is done.
     *
     * @param made The projects, by the account that made them.
     * @param shells How each account is reached.
     */
    static void removeEachAccountsProjects(Map<String, List<String>> made, AccountShells shells) {
        // A thread per account, since each account has a connection of its own; closing the
        // executor waits for all, and each command is bounded on the machine.
        try (var removals =
                Executors.newThreadPerTaskExecutor(
                        Thread.ofPlatform().name("remove-projects-", 0).factory())) {
            for (final var account : made.entrySet()) {
                removals.execute(
                        () ->
                                removeOneAccountsProjects(
                                        account.getKey(), account.getValue(), shells));
            }
        }
    }

    /**
     * Removes one account's projects; one that cannot be removed leaves the others to go on.
     *
     * <p>Nothing that fails here leaves another project behind: they were taken from the list
     * already, and nothing else would remove them.
     */
    private static void removeOneAccountsProjects(
            String account, List<String> names, AccountShells shells) {
        final AccountShell shell;
        try {
            shell = shells.open(account);
        } catch (final IOException | RuntimeException ex) {
            System.err.println("could not remove " + names + " as " + account + ": " + ex);
            return;
        }
        for (final String name : names) {
            try {
                removeOneProject(shell, account, name);
            } catch (final IOException | RuntimeException ex) {
                System.err.println(
                        "could not remove the project " + name + " as " + account + ": " + ex);
            }
        }
    }

    private static void removeOneProject(AccountShell shell, String account, String name)
            throws IOException {
        final Ssh.Output removed =
                shell.run("porelo project remove " + Shell.quote(name) + " --force");
        if (removed.status() != 0) {
            System.err.println(
                    "could not remove the project "
                            + name
                            + " as "
                            + account
                            + ": exit "
                            + removed.status()
                            + ": "
                            + removed.all().strip());
        }
        shell.run("rm -rf -- ~/" + Shell.quote(name));
    }

    /**
     * Skips the scenario unless the runner's environment carries a value.
     *
     * <p>For the half of a suite that needs a real credential: a fork or a machine without the
     * secret gets fewer scenarios rather than a red run that says nothing about the product.
     * Skipped, not passed, so the summary shows what was not proved.
     *
     * @param variable The variable's name.
     */
    @Given("the environment variable {string} is set")
    public void theEnvironmentVariableIsSet(String variable) {
        if (!World.isSet(variable)) {
            throw new TestAbortedException(
                    "Skipped: " + variable + " is not set where this suite runs");
        }
    }

    /**
     * Closes the terminal, as a person closing their laptop would.
     *
     * @throws IOException If it cannot be closed.
     */
    @When("I log off")
    public void iLogOff() throws IOException {
        // The channel, not the machine: what is being tested is that the far end does not care.
        world.terminal(null);
    }

    /**
     * Declares what a failed tool call of the scenario's agent shows, so that a wait stops once it
     * has repeated.
     *
     * <p>Once per agent repository, in a feature's background: the wording is the agent's, the
     * counting the kit's.
     *
     * @param marker Text the agent shows with every failed tool call, and only then.
     */
    @Given("a tool failure on the screen looks like {string}")
    public void aToolFailureLooksLike(String marker) {
        world.toolFailure(marker);
    }

    /**
     * Declares the agent's tool-call records for waits on a compact screen.
     *
     * @param directory The directory relative to the agent's home in the container.
     * @param suffix The record files' name ending.
     */
    @Given("the agent records tool calls under {string} in files ending in {string}")
    public void theAgentRecordsToolCalls(String directory, String suffix) {
        world.toolRecords(directory, suffix);
    }

    /**
     * Declares what a call that printed nothing looks like in those records, so a bare call right
     * after a refused one counts as another try.
     *
     * @param emptyCall The literal text, as the record writes it.
     */
    @Given("an empty tool call in its records looks like {string}")
    public void anEmptyToolCallLooksLike(String emptyCall) {
        world.emptyToolCall(emptyCall);
    }

    /**
     * Opens a terminal with a known prompt.
     *
     * @throws IOException If it cannot be opened.
     */
    @Given("a terminal on the machine")
    public void aTerminal() throws IOException {
        final Terminal terminal = world.openTerminal();
        world.terminal(terminal);
        // A prompt of our own, so that what a scenario waits for afterwards is its command's output
        // rather than whatever the login banner happened to say. Both stated rather than inherited:
        // a shell opened over ssh may source no profile, so an unprivileged install in ~/.local/bin
        // would not be found - which is how this suite answered 127 to every command on its first
        // run against a rented machine.
        terminal.type("export PATH=\"$HOME/.local/bin:$PATH\"; export PS1='ready$ '");
        terminal.await("ready$");
    }

    /**
     * Types a command and presses enter.
     *
     * <p>{@code ${NAME}} in the command is replaced from the runner's environment first, for a
     * value CI chooses per run - a model, a version. Never for a credential: that goes through
     * {@link #iTypeTheValueOf}.
     *
     * @param command What to run.
     * @throws IOException If it cannot be sent.
     */
    @When("I run {string}")
    public void iRun(String command) throws IOException {
        final String expanded = World.expand(command);
        final Optional<String> started = startedContainer(expanded);
        started.ifPresent(typedStarts::add);
        world.terminal()
                .type(
                        started.map(
                                        container ->
                                                markingItsEnd(
                                                        expanded, world.typedStart(container)))
                                .orElse(expanded));
        // Not "wait for the prompt": a command that asks a question never reaches one, and waiting
        // for it would hang on exactly the scenarios this module exists for.
        world.terminal().drain();
    }

    /**
     * Types a line, for answering whatever the last command asked.
     *
     * @param line What to type.
     * @throws IOException If it cannot be sent.
     */
    @When("I type {string}")
    public void iType(String line) throws IOException {
        world.terminal().type(line);
        world.terminal().drain();
    }

    /**
     * Types text and presses Enter, for a program that reads the keyboard itself - an agent's own
     * interface, which submits on Enter and takes {@code I type}'s line feed as a new line in its
     * prompt. See {@link Terminal#enter}.
     *
     * @param text What to type.
     * @throws IOException If it cannot be sent.
     */
    @When("I enter {string}")
    public void iEnter(String text) throws IOException {
        world.terminal().enter(text);
        world.terminal().drain();
    }

    /**
     * Presses one key, as the bytes a person's {@code xterm-256color} sends for it.
     *
     * <p>Unlike {@code I type}, nothing follows the key: no line end, no Enter. The keys are those
     * {@link Keys} names - Esc, PageUp, Shift+Enter in both forms, focus in and out - and any other
     * name is refused, naming them.
     *
     * @param key The key.
     * @throws IOException If it cannot be sent.
     */
    @When("I press the key {string}")
    public void iPressTheKey(String key) throws IOException {
        world.terminal().press(Keys.bytes(key));
        world.terminal().drain();
    }

    /**
     * Presses Enter alone, as a person confirming what a program shows.
     *
     * @throws IOException If it cannot be sent.
     */
    @When("I press Enter")
    public void iPressEnter() throws IOException {
        world.terminal().enter("");
        world.terminal().drain();
    }

    /**
     * Types the value of a variable in the runner's environment, as a person pasting a secret.
     *
     * <p>The terminal has echo off, so the value is not expected back - and {@link
     * #theTerminalDoesNotShowTheValueOf} is how a scenario proves the far end did not echo it
     * either. The value is remembered by the variable's name and never printed.
     *
     * @param variable The variable's name.
     * @throws IOException If it cannot be sent.
     */
    @When("I type the value of {string}")
    public void iTypeTheValueOf(String variable) throws IOException {
        world.terminal().type(world.secret(variable));
        world.terminal().drain();
    }

    /**
     * Waits for the task's session prompt after attaching.
     *
     * @throws IOException If the terminal cannot be read.
     */
    @When("I wait for the session inside the container")
    public void iWaitForTheSession() throws IOException {
        // 'task attach' goes through tmux, which does NOT set Porelo's prompt - only the shell that
        // 'task run --attach' opens does. Found by this suite, and it is a real inconsistency: the
        // prompt naming the task is there when you start one and gone when you come back to it.
        // Until that is decided this waits for what the container actually shows rather than for
        // what it ought to.
        world.terminal().await("agent@", Terminal.BUILD_PATIENCE);
    }

    /**
     * Waits for the task's own prompt, which is how a scenario knows it is inside.
     *
     * @throws IOException If the terminal cannot be read.
     */
    @When("I wait for the shell inside the container")
    public void iWaitForTheShellInside() throws IOException {
        // The long patience is here and nowhere else: this is the step behind which an image gets
        // built, and only the first one pays it.
        world.terminal().await("porelo[", Terminal.BUILD_PATIENCE);
    }

    /**
     * Waits for text, with the ordinary patience.
     *
     * @param text What must appear.
     * @throws IOException If the terminal cannot be read.
     */
    @Then("the terminal shows {string}")
    public void theTerminalShows(String text) throws IOException {
        world.terminal().await(text);
        assertThat(world.terminal().seen()).contains(text);
    }

    /**
     * Waits for text, for as long as a scenario says.
     *
     * <p>For the one step behind which a model answers: longer than a prompt, shorter than a build,
     * and stated in the scenario so that a slow expectation is a visible choice.
     *
     * @param seconds How long to allow.
     * @param text What must appear.
     * @throws IOException If the terminal cannot be read.
     */
    @Then("within {int} seconds the terminal shows {string}")
    public void withinSecondsTheTerminalShows(int seconds, String text) throws IOException {
        world.terminal().await(text, Duration.ofSeconds(seconds));
        assertThat(world.terminal().seen()).contains(text);
    }

    /**
     * Asserts text has not appeared.
     *
     * @param text What must be absent.
     * @throws IOException If the terminal cannot be read.
     */
    @Then("the terminal does not show {string}")
    public void theTerminalDoesNotShow(String text) throws IOException {
        world.terminal().drain();
        assertThat(world.terminal().seen()).doesNotContain(text);
    }

    /**
     * Asserts a secret was not echoed, without saying what it is.
     *
     * @param variable The variable the secret came from.
     * @throws IOException If the terminal cannot be read.
     */
    @Then("the terminal does not show the value of {string}")
    public void theTerminalDoesNotShowTheValueOf(String variable) throws IOException {
        world.terminal().drain();
        // A boolean, on purpose: an assertion that fails by printing the expected text would put
        // the credential into the run log and the annotation on the feature file.
        assertThat(world.contains(variable, world.terminal().seen()))
                .as("the terminal showed the value of %s", variable)
                .isFalse();
    }

    /**
     * Creates a small git project on the machine.
     *
     * @param name The project's name and directory.
     * @throws IOException If the machine cannot be reached.
     */
    @Given("a project called {string} with a file in it")
    public void aProject(String name) throws IOException {
        aProjectOfClass(name, "offline");
    }

    /**
     * Creates a small git project on the machine, in a security class the scenario chooses.
     *
     * @param name The project's name and directory.
     * @param securityClass Its class: {@code offline}, {@code guarded} or {@code online}.
     * @throws IOException If the machine cannot be reached.
     */
    @Given("a project called {string} of class {string} with a file in it")
    public void aProjectOfClass(String name, String securityClass) throws IOException {
        aProjectSaying(name, securityClass, "");
    }

    /**
     * Creates a small git project on the machine whose project file says more than its name, class
     * and base image - the egress sets it declares, the lines its image runs.
     *
     * @param name The project's name and directory.
     * @param securityClass Its class: {@code offline}, {@code guarded} or {@code online}.
     * @param more Additional YAML for the project file. A root-level {@code image:} supplies the
     *     image block; otherwise, YAML follows the default {@code from}, so an indented {@code run}
     *     continues that block and an unindented {@code egress} starts its own.
     * @throws IOException If the machine cannot be reached.
     */
    @Given("a project called {string} of class {string} whose project file also says:")
    public void aProjectSaying(String name, String securityClass, String more) throws IOException {
        aProjectSaying(name, securityClass, null, more);
    }

    /**
     * Creates a small git project on the machine of class {@code online}, whose upstream is a bare
     * repository of its own: an online project names one, and a rented machine has no forge to push
     * to. It lives inside the project's {@code .git}, so it is never committed and goes with the
     * project.
     *
     * @param name The project's name and directory.
     * @param more YAML appended to the project file, as for the other project steps.
     * @throws IOException If the machine cannot be reached.
     */
    @Given(
            "an online project called {string} pushing to a repository of its own, whose project file also says:")
    public void anOnlineProjectSaying(String name, String more) throws IOException {
        anOnlineProjectPushingTo(name, null, more);
    }

    /**
     * Creates a small git project on the machine of class {@code online} with a bare repository of
     * its own, as {@link #anOnlineProjectSaying} does, its project file naming that repository by
     * the address a suite's step settles: a forge the scenario serves it from.
     *
     * @param name The project's name and directory.
     * @param address The upstream's address, or {@code null} for the bare repository's own path.
     * @param more YAML appended to the project file, as for the other project steps.
     * @throws IOException If the machine cannot be reached.
     */
    public void anOnlineProjectPushingTo(
            String name, @org.jspecify.annotations.Nullable String address, String more)
            throws IOException {
        final String upstream = projectName(name) + "/.git/upstream.git";
        aProjectSaying(
                name,
                "online",
                address == null ? "file://$HOME/" + upstream : upstreamAddress(address),
                more);
        final Ssh.Output made = world.run("git init -q --bare -b main ~/" + upstream);
        assertThat(made.status()).as("no upstream for %s:%n%s", name, made.all()).isZero();
    }

    /**
     * Creates a small git project on the machine in a security class the scenario chooses, its
     * project file naming an upstream a suite's step settles, such as a forge the scenario started.
     *
     * @param name The project's name and directory.
     * @param securityClass Its class: {@code offline}, {@code guarded} or {@code online}.
     * @param address The upstream's address.
     * @param more YAML appended to the project file, as for the other project steps.
     * @throws IOException If the machine cannot be reached.
     */
    public void aProjectNamingTheUpstream(
            String name, String securityClass, String address, String more) throws IOException {
        aProjectSaying(name, securityClass, upstreamAddress(address), more);
    }

    /**
     * Refuses an upstream's address the shell would read as more than an address, before it goes
     * into the double-quoted line the project file is written with.
     *
     * @param address The address a suite's step settled.
     * @return The same address.
     */
    static String upstreamAddress(String address) {
        if (!UPSTREAM.matcher(address).matches()) {
            throw new IllegalArgumentException(
                    "Not an upstream a step may name: '"
                            + address
                            + "'. An https address without quotes, '$', '`', '\\' or blanks.");
        }
        return address;
    }

    /** An https address with nothing in it the shell reads inside double quotes, nor a blank. */
    private static final Pattern UPSTREAM = Pattern.compile("https://[A-Za-z0-9.:\\[\\]@%_~/+-]+");

    private void aProjectSaying(
            String name,
            String securityClass,
            @org.jspecify.annotations.Nullable String upstream,
            String more)
            throws IOException {
        // The symlink keeps the local project file beside its checkout, including later edits.
        final Ssh.Output owned = world.run(fixtureCheck(projectName(name)));
        if (owned.status() != 0) {
            throw new AssertionError(owned.all().strip());
        }
        final Ssh.Output available =
                world.run(
                        "project=\"${XDG_CONFIG_HOME:-$HOME/.config}/porelo/projects/"
                                + name
                                + "\"; if [ -e \"$project\" ] || [ -L \"$project\" ]; then "
                                + "if [ ! -L \"$project\" ] || [ \"$(readlink -- \"$project\")\" != \"$HOME/"
                                + name
                                + "\" ]; then echo 'refused: the local project is not this kit fixture'; exit 1; fi; fi");
        assertThat(available.status())
                .as("local project %s is not available:%n%s", name, available.all())
                .isZero();
        // Only now: a directory the check refused must not be the cleanup's to delete either.
        world.made(name);
        world.run("rm -rf ~/" + name + " && mkdir -p ~/" + name);
        world.run(
                "cd ~/"
                        + name
                        + " && git init -q -b main . && touch .git/"
                        + FIXTURE
                        + " "
                        + "&& git config user.email t@example.com && git config user.name T "
                        + "&& echo 'the project' > README.md");
        final boolean named = TaskRuntime.namedIn(more);
        if (named) {
            world.namesItsRuntime(name);
        }
        final boolean gvisor = TaskRuntime.gvisor() && !named;
        world.run(projectFile(name, securityClass, gvisor, upstream, more));
        world.run("cd ~/" + name + " && git add -A && git commit -q -m initial");
        final Ssh.Output placed = world.run(placing(name));
        assertThat(placed.status()).as("placing %s failed:%n%s", name, placed.all()).isZero();
    }

    /**
     * Builds the command that places a project in the account's configuration, in folders for the
     * account alone, as Porelo makes them and {@code porelo doctor} asks for.
     *
     * @param name The project's name, already checked.
     * @return The command, which fails when the project's file cannot be reached through it.
     */
    static String placing(String name) {
        return "umask 077; projects=\"${XDG_CONFIG_HOME:-$HOME/.config}/porelo/projects\""
                + " && mkdir -p \"$projects\" && ln -sfnT -- \"$HOME/"
                + name
                + "\" \"$projects/"
                + name
                + "\" && test -f \"$projects/"
                + name
                + "/project.yml\"";
    }

    /**
     * Builds the command that writes a project's file into its directory.
     *
     * @param name The project's name, already checked.
     * @param securityClass Its class.
     * @param gvisor Whether the file asks for gVisor.
     * @param upstream The upstream's address, already checked, or {@code null} for none.
     * @param more The scenario's additional YAML.
     * @return The command.
     */
    static String projectFile(
            String name,
            String securityClass,
            boolean gvisor,
            @org.jspecify.annotations.Nullable String upstream,
            String more) {
        return "cd ~/"
                + name
                + " && printf '%s\\n' "
                + "'project:' '  name: \""
                + name
                + "\"' "
                + Shell.quote("  security_class: \"" + securityClass + "\"")
                + " "
                + (gvisor ? Shell.quote("  runtime: " + TaskRuntime.GVISOR) + " " : "")
                // Double quotes, so the shell puts this account's home into it.
                + (upstream == null ? "" : "\"  upstream: \\\"" + upstream + "\\\"\" ")
                + projectImage(more)
                        .lines()
                        .map(Shell::quote)
                        .collect(java.util.stream.Collectors.joining(" "))
                + " > project.yml";
    }

    /** Builds the project's image block and the scenario's additional YAML. */
    static String projectImage(String more) {
        if (more.lines().anyMatch(line -> line.startsWith("image:"))) {
            return more;
        }
        return "image:\n  from: \"ubuntu:24.04\"\n" + (more.isBlank() ? "" : more);
    }

    /** Left inside a fixture's .git, never committed: what says a directory is one a run made. */
    static final String FIXTURE = "porelo-acceptance-fixture";

    /**
     * Builds the check that stops the step from deleting a directory no acceptance run made.
     *
     * <p>The step used to begin with {@code rm -rf ~/NAME}, so a person's own project that shared a
     * scenario's name was deleted the moment a scenario named it. Asked on 2026-09-27; a leftover
     * of an aborted run still carries the marker and is cleared.
     *
     * @param name The project's name, already checked.
     * @return A command that exits non-zero, saying why, when the directory is somebody else's.
     */
    static String fixtureCheck(String name) {
        final String home = "~/" + Shell.quote(name);
        return "if [ -e "
                + home
                + " ] && [ ! -e "
                + home
                + "/.git/"
                + FIXTURE
                + " ]; then echo 'refused: "
                + name
                + " is in the home and no acceptance run made it - a project of a person is not a fixture';"
                + " exit 1; fi";
    }

    /**
     * Refuses a project name that is not one, before it goes into a path that is deleted.
     *
     * @param name The name a scenario gave.
     * @return The same name.
     */
    static String projectName(String name) {
        final String checked = TaskSteps.aName(name);
        if (checked.chars().allMatch(c -> c == '.')) {
            throw new IllegalArgumentException(
                    "Not a project name: '" + name + "' names a directory, not a project");
        }
        return checked;
    }

    /**
     * Reboots the machine and waits for it to answer again.
     *
     * @throws IOException If it never comes back.
     */
    @When("the machine restarts")
    public void theMachineRestarts() throws IOException {
        world.terminal(null);
        world.machine().restart().restart();
    }

    /**
     * Runs a command with no terminal again until it exits zero, for as long as the scenario says.
     *
     * <p>For an answer that is not on the terminal, such as an agent's reply held for a person. It
     * stops early when an agent repeats a failure, as a wait on the terminal does.
     *
     * @param seconds How long to allow.
     * @param command What to run, with {@code ${NAME}} expanded from the runner's environment.
     * @throws IOException If the machine cannot be reached.
     */
    @Then("within {int} seconds a script running {string} exits zero")
    public void withinSecondsAScriptExitsZero(int seconds, String command) throws IOException {
        final String expanded = World.expand(command);
        world.output(
                Repeated.untilZero(
                        command,
                        () -> world.run(expanded),
                        new TaskHistories(world),
                        java.time.Duration.ofSeconds(seconds),
                        Repeated.EVERY,
                        world::redact));
    }

    /**
     * Runs a script of several lines again until it exits zero, as {@link
     * #withinSecondsAScriptExitsZero} does.
     *
     * @param seconds How long to allow.
     * @param script What to run.
     * @throws IOException If the machine cannot be reached.
     */
    @Then("within {int} seconds this script exits zero:")
    public void withinSecondsThisScriptExitsZero(int seconds, String script) throws IOException {
        final String command = "bash -c " + Shell.quote(World.expand(script));
        world.output(
                Repeated.untilZero(
                        script.lines().findFirst().orElse(""),
                        () -> world.run(command),
                        new TaskHistories(world),
                        java.time.Duration.ofSeconds(seconds),
                        Repeated.EVERY,
                        world::redact));
    }

    /**
     * Runs a script about the task again until it exits zero, or fails the scenario at the limit
     * with what it said last: for what arrives in a task by itself, on a helper's clock.
     *
     * @param seconds How long to wait.
     * @param script Lines naming the task as {@code {task}}, with {@code ${NAME}} expanded from the
     *     runner's environment.
     * @throws IOException If the machine cannot be reached.
     */
    @Then("within {int} seconds this script about the task exits zero:")
    public void withinSecondsThisScriptAboutTheTaskExitsZero(int seconds, String script)
            throws IOException {
        final String command =
                "bash -c " + Shell.quote(World.aboutTask(World.expand(script), world.task()));
        world.output(
                Repeated.untilZero(
                        script.lines().findFirst().orElse(""),
                        () -> world.run(command),
                        new TaskHistories(world),
                        java.time.Duration.ofSeconds(seconds),
                        Repeated.EVERY,
                        world::redact));
    }

    /**
     * Runs a command with no terminal.
     *
     * @param command What to run, with {@code ${NAME}} expanded from the runner's environment.
     * @throws IOException If the machine cannot be reached.
     */
    @When("a script runs {string}")
    public void aScriptRuns(String command) throws IOException {
        world.output(world.run(World.expand(command)));
    }

    /**
     * Runs a command with no terminal about the task this scenario started.
     *
     * @param command What to run, with {@code {task}} where the task's container name goes.
     * @throws IOException If the machine cannot be reached.
     */
    @When("a script runs {string} about the task")
    public void aScriptRunsAboutTheTask(String command) throws IOException {
        world.output(world.run(World.aboutTask(World.expand(command), world.task())));
    }

    /**
     * Runs a script of several lines with no terminal, in {@code bash}.
     *
     * <p>For a check that needs a file made first or two commands compared - which a scenario would
     * otherwise spread over steps that share nothing but the machine. A script that names {@code
     * ask_daemon} or {@code daemon_python} has these functions, which ask the daemon.
     *
     * @param script What to run, with {@code ${NAME}} expanded from the runner's environment.
     * @throws IOException If the machine cannot be reached.
     */
    @When("a script runs:")
    public void aScriptRunsLines(String script) throws IOException {
        world.output(
                world.run("bash -c " + Shell.quote(ScriptFunctions.with(World.expand(script)))));
    }

    /**
     * Runs a script of several lines with no terminal about the task this scenario started.
     *
     * @param script What to run, with {@code {task}} and {@code {state}} where the task's container
     *     name and its state directory go.
     * @throws IOException If the machine cannot be reached.
     */
    @When("a script runs about the task:")
    public void aScriptRunsLinesAboutTheTask(String script) throws IOException {
        world.output(
                world.run(
                        "bash -c "
                                + Shell.quote(
                                        ScriptFunctions.with(
                                                World.aboutTask(
                                                        World.expand(script), world.task())))));
    }

    /**
     * Runs a command with no terminal and a secret on its standard input.
     *
     * <p>How a credential reaches a vault from a script: never on the command line, which every
     * process on the machine can read.
     *
     * @param command What to run.
     * @param variable The variable whose value is fed to it.
     * @throws IOException If the machine cannot be reached.
     */
    @When("a script runs {string} with the value of {string} on standard input")
    public void aScriptRunsWithStdin(String command, String variable) throws IOException {
        world.output(world.run(World.expand(command), world.secret(variable)));
    }

    /**
     * Runs a command and asserts on what it wrote, in one step.
     *
     * @param command What to run.
     * @param text What must be in its output.
     * @throws IOException If the machine cannot be reached.
     */
    @Then("a script running {string} mentions {string}")
    public void aScriptRunningMentions(String command, String text) throws IOException {
        final Ssh.Output output = world.run(World.expand(command));
        world.output(output);
        assertThat(output.all().contains(text))
                .as("running: %s, which said:%n%s", command, world.redact(output.all()))
                .isTrue();
    }

    /** Asserts the last script failed. */
    @Then("it exits non-zero")
    public void itExitsNonZero() {
        assertThat(world.output().status()).isNotZero();
    }

    /** Asserts the last script succeeded. */
    @Then("it exits zero")
    public void itExitsZero() {
        assertThat(world.output().status())
                .as("output was:%n%s", world.redact(world.output().all()))
                .isZero();
    }

    /**
     * Asserts the last script wrote something.
     *
     * @param text What must be there.
     */
    @Then("its output contains {string}")
    public void itsOutputContains(String text) {
        // Not AssertJ's own message: it prints the whole output, and a secret with it.
        assertThat(world.output().all().contains(text))
                .as("'%s' is not in:%n%s", text, world.redact(world.output().all()))
                .isTrue();
    }

    /**
     * Asserts the last script did not write something.
     *
     * @param text What must be absent.
     */
    @Then("its output does not contain {string}")
    public void itsOutputDoesNotContain(String text) {
        assertThat(world.output().all()).doesNotContain(text);
    }

    /**
     * Asserts the last script did not write a secret, without saying what it is.
     *
     * @param variable The variable the secret came from.
     */
    @Then("its output does not contain the value of {string}")
    public void itsOutputDoesNotContainTheValueOf(String variable) {
        assertThat(world.contains(variable, world.output().all()))
                .as("the output contained the value of %s", variable)
                .isFalse();
    }

    /**
     * Asserts the last script wrote one of several honest answers.
     *
     * <p>For a fact with several shapes. Asserting one of them would make the scenario depend on
     * which machine it ran on, which is how a suite teaches people to re-run it.
     *
     * @param alternatives Comma-separated texts, any one of which satisfies the step.
     */
    /**
     * Splits the alternatives of {@code its output mentions one of}, refusing an empty one: every
     * output contains it, so {@code "a,,b"} passed whatever was said.
     *
     * @param alternatives Comma-separated texts.
     * @return The texts.
     */
    static java.util.List<String> alternatives(String alternatives) {
        final java.util.List<String> any =
                java.util.Arrays.stream(alternatives.split(",", -1)).map(String::strip).toList();
        if (any.stream().anyMatch(String::isEmpty)) {
            throw new IllegalArgumentException(
                    "'"
                            + alternatives
                            + "' holds an empty alternative, which any output"
                            + " contains");
        }
        return any;
    }

    @Then("its output mentions one of {string}")
    public void itsOutputMentionsOneOf(String alternatives) {
        final java.util.List<String> any = alternatives(alternatives);
        final String all = world.output().all();
        assertThat(any).as("output was:%n%s", world.redact(all)).anyMatch(all::contains);
    }

    /**
     * Asserts the last script wrote a line that matches a pattern, for a report whose columns are
     * padded to whatever the widest entry was.
     *
     * @param pattern A regular expression one whole line must match.
     */
    @Then("its output has a line matching {string}")
    public void itsOutputHasALineMatching(String pattern) {
        final java.util.regex.Pattern line = java.util.regex.Pattern.compile(pattern);
        final String all = world.output().all();
        assertThat(all.lines().map(String::strip).anyMatch(each -> line.matcher(each).matches()))
                .as("no line matches %s in:%n%s", pattern, world.redact(all))
                .isTrue();
    }

    /** Asserts the last script painted nothing - the other half of every color scenario. */
    @Then("its output contains no escape sequences")
    public void itsOutputHasNoEscapes() {
        // A suite that only ever allocates a pty proves that color appears and never that it stays
        // out of a pipe, a log or a fixture.
        assertThat(world.output().all()).doesNotContain("\033[");
    }

    /**
     * Asserts a program that drew over the screen gave it back: the main screen and the cursor
     * shown again after it last took them, which a person whose shell has no cursor notices at once
     * and no exit code says.
     *
     * @throws IOException If the terminal cannot be read.
     */
    @Then("the terminal is back on its main screen with its cursor shown")
    public void theTerminalIsBackOnItsMainScreen() throws IOException {
        final java.util.Optional<String> wrong = leftAsFound(world.terminal().drain());
        assertThat(wrong).as(wrong.orElse("")).isEmpty();
    }

    /**
     * Says what a program that drew over the screen left changed, judged from what the terminal
     * received.
     *
     * @param seen Everything the terminal received.
     * @return What was left changed, or empty when the screen and the cursor were given back.
     */
    static java.util.Optional<String> leftAsFound(final String seen) {
        final int entered = seen.lastIndexOf("\033[?1049h");
        final int hidden = seen.lastIndexOf("\033[?25l");
        if (entered < 0 || hidden < 0) {
            // Nothing took them, so nothing here proves they were given back.
            return java.util.Optional.of(
                    "nothing drew on the alternate screen with its cursor hidden");
        }
        if (seen.lastIndexOf("\033[?1049l") < entered) {
            return java.util.Optional.of("the alternate screen was never left");
        }
        if (seen.lastIndexOf("\033[?25h") < hidden) {
            return java.util.Optional.of("the cursor was left hidden");
        }
        return java.util.Optional.empty();
    }
}
