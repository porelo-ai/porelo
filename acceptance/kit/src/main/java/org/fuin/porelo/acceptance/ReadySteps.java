package org.fuin.porelo.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.machines.Ssh;
import org.jspecify.annotations.Nullable;

/**
 * Whether an agent reached work without being asked anything, attached and unattended.
 *
 * <p><strong>The check is "reached work, and nothing came first"</strong>, not "the dialogs we know
 * about are absent": the second passes the day a release adds a question, which is the day it
 * exists for. So the agent declares what reaching work looks like - a line of text and how long it
 * may take - and the step waits for it without typing anything. A question blocks the text; the
 * step fails and shows the screen. <strong>No step here names an agent</strong>: what an agent
 * shows is read from the agent itself, through its own {@code definition} mode.
 */
public class ReadySteps {

    /** How long an agent that declares no bound of its own may take to reach work. */
    static final Duration DEFAULT_BOUND = Duration.ofSeconds(120);

    /**
     * The most an agent may declare for reaching work, counted from its session existing: about
     * four times the slowest measured. Measured on 2026-10-17 at most 31.0 s (a shipped agent, on a
     * rented two-CPU machine) and 36.1 s (the stub, on a rented eight-CPU one); 300 s let five
     * stuck scenarios fill a 30-minute step. A bound that grew is refused here, not waited out.
     */
    static final Duration READY_CAP = Duration.ofSeconds(120);

    /**
     * The most an unattended run may be given to end: about four times the slowest measured, 28.1 s
     * (a shipped agent, two CPUs) and 32.2 s (the stub, eight CPUs), both on 2026-10-17.
     */
    static final int UNATTENDED_CAP = 120;

    private final World world;

    /**
     * Constructor with the scenario's state.
     *
     * @param world What the scenario holds.
     */
    public ReadySteps(World world) {
        this.world = world;
    }

    /**
     * What an agent declares it shows once it has reached work.
     *
     * @param text The text.
     * @param bound How long reaching it may take.
     */
    record Ready(String text, Duration bound) {}

    /**
     * How long the marker has to stay on the screen: a prompt drawn and then covered by a dialog is
     * not work.
     */
    static final Duration STEADY = Duration.ofSeconds(3);

    /** How often the screen is read. */
    private static final Duration POLL = Duration.ofMillis(500);

    /** The last screen read, for a failure to show and for the step that expects one. */
    private String screen = "";

    /**
     * Asserts that the agent attached in a task reached work with nothing asked first.
     *
     * <p><strong>Read from the screen tmux renders in the task, not from the stream.</strong> An
     * agent that draws its prompt and then a dialog over it leaves the prompt's text in the stream
     * while the screen shows only the dialog - measured with a real agent, whose setup wizard
     * passed a stream check. So the pane is read as tmux draws it, and the marker has to
     * <em>stay</em> there for {@link #STEADY}: seen once, between the prompt being drawn and the
     * dialog covering it, it would pass the same way.
     *
     * <p>Types nothing. An agent that declares no marker makes this fail saying it cannot tell - a
     * check that passed without knowing what to look for would be the quiet kind of wrong this
     * exists to end.
     *
     * @param agent The agent, as a scenario names it.
     * @param task The task it was started in.
     * @param project The task's project.
     * @throws IOException If the machine cannot be reached.
     */
    @Then(
            "the {string} agent in task {string} of {string} reaches work without being asked anything")
    public void theAgentReachesWork(String agent, String task, String project) throws IOException {
        theAgentInContainerReachesWork(agent, container(project, task));
    }

    /**
     * The same check for a task whose container a release before this one named, which no rule of
     * this release's naming gives back.
     *
     * @param agent The agent, as a scenario names it.
     * @param container The task's container, as it was made.
     * @throws IOException If the machine cannot be reached.
     */
    @Then("the {string} agent in container {string} reaches work without being asked anything")
    public void theAgentInContainerReachesWork(String agent, String container) throws IOException {
        final Ready ready =
                declared(agent)
                        .orElseThrow(
                                () ->
                                        new AssertionError(
                                                "The "
                                                        + agent
                                                        + " agent declares no ready marker, so whether it reached work without being asked cannot be told."
                                                        + " It declares one as 'session: ready_marker:' in its manifest."));
        reachesWork(agent, container, ready, () -> capture(container));
    }

    /** Reads a task's screen, or nothing while it has no session. */
    @FunctionalInterface
    interface Pane {

        /**
         * Reads the screen once.
         *
         * @return The screen, or empty while there is no session to read yet.
         * @throws IOException If the machine cannot be reached.
         */
        Optional<String> read() throws IOException;
    }

    /**
     * Waits for an agent's ready marker to stay on its task's screen.
     *
     * @param agent The agent.
     * @param container The task's container.
     * @param ready What the agent declares.
     * @param panes Reads the task's screen.
     * @throws IOException If the machine or the terminal cannot be reached.
     */
    void reachesWork(String agent, String container, Ready ready, Pane panes) throws IOException {
        final Steady steady = new Steady(ready.text(), STEADY);
        // The agent's bound counts from its session existing, not from the step: before that the
        // task is still being built and started, which the agent has no say in - measured, a first
        // image build took most of a 30-second bound. Until then a start may take what any start
        // may.
        java.time.Instant deadline =
                java.time.Instant.now().plusSeconds(LiveTaskSteps.START_SECONDS);
        boolean session = false;
        while (true) {
            final java.util.Optional<String> pane = panes.read();
            if (pane.isPresent() && !session) {
                session = true;
                deadline = java.time.Instant.now().plus(ready.bound());
            }
            screen = pane.orElse("");
            if (steady.seen(screen, java.time.Instant.now())) {
                return;
            }
            if (!session) {
                final java.util.OptionalInt failed = failedExit(container);
                // A session made just before the start's end is read once more before failing.
                if (failed.isPresent() && panes.read().isEmpty()) {
                    throw startEnded(container, failed.getAsInt());
                }
            }
            if (java.time.Instant.now().isAfter(deadline)) {
                throw new AssertionError(
                        !session
                                ? noSession(
                                        container, world.hasTerminal() ? world.terminal() : null)
                                : "The "
                                        + agent
                                        + " agent did not show \""
                                        + ready.text()
                                        + "\" for "
                                        + STEADY.toSeconds()
                                        + "s on end within "
                                        + ready.bound().toSeconds()
                                        + "s of its session starting."
                                        + " The screen in "
                                        + container
                                        + ":\n"
                                        + screen);
            }
            pause();
        }
    }

    /** How many of the terminal's last lines a failure shows. */
    static final int TAIL = 40;

    /**
     * Reads how the start typed for a container ended, when it ended with an error.
     *
     * <p>Exit 0 is waited past: a detached start ends at once, before its session may exist.
     *
     * @param container The task's container.
     * @return Its non-zero exit, or empty while it runs, after exit 0, or with no start typed.
     * @throws IOException If the terminal cannot be read.
     */
    private java.util.OptionalInt failedExit(String container) throws IOException {
        final java.util.OptionalInt number = world.typedStartOf(container);
        if (number.isEmpty() || !world.hasTerminal()) {
            return java.util.OptionalInt.empty();
        }
        final java.util.OptionalInt exit =
                TerminalSteps.endedWith(world.terminal().drain(), number.getAsInt());
        return exit.isPresent() && exit.getAsInt() != 0 ? exit : java.util.OptionalInt.empty();
    }

    /**
     * Says that the start typed for a container ended with an error and left no session: what it
     * printed is in the terminal now, and waiting out the bound adds nothing.
     *
     * @param container The task's container.
     * @param exit Its exit.
     * @return The failure.
     * @throws IOException If the terminal cannot be read.
     */
    private AssertionError startEnded(String container, int exit) throws IOException {
        return new AssertionError(
                "The start typed for "
                        + container
                        + " ended with exit "
                        + exit
                        + " and no session. The terminal's last lines:\n"
                        + lastLines(world.terminal().shownSoFar()));
    }

    /**
     * Keeps the last lines of what a terminal showed.
     *
     * @param shown What it showed.
     * @return Its last {@link #TAIL} lines.
     */
    static String lastLines(String shown) {
        final java.util.List<String> lines = shown.lines().toList();
        return String.join("\n", lines.subList(Math.max(0, lines.size() - TAIL), lines.size()));
    }

    /**
     * Says that no session appeared in a task's container, and what the scenario's terminal showed.
     *
     * <p>A {@code task start} refused at once prints why and exits; without that text the failure
     * says only that a wait ran out. It passes through the terminal's own redaction, as every
     * failure that shows the terminal does.
     *
     * @param container The task's container.
     * @param terminal The scenario's terminal, or {@code null} if none is open.
     * @return The failure.
     * @throws IOException If the terminal cannot be read.
     */
    static String noSession(String container, @Nullable Terminal terminal) throws IOException {
        final String waited =
                "No session to read appeared in "
                        + container
                        + " within "
                        + LiveTaskSteps.START_SECONDS
                        + "s";
        return terminal == null
                ? waited + "; no terminal was open to show what the start said."
                : waited + ". The terminal's last lines:\n" + lastLines(terminal.shownSoFar());
    }

    /**
     * Asserts that waiting for an agent to reach work fails, and that the screen shows what stopped
     * it.
     *
     * <p>For proving the check itself, with an agent that asks something first: a check that has
     * never failed is not known to notice anything.
     *
     * @param agent The agent.
     * @param task The task it was started in.
     * @param project The task's project.
     * @param shown What the screen must show instead - the question.
     * @throws IOException If the machine cannot be reached.
     */
    @Then(
            "waiting for the {string} agent in task {string} of {string} to reach work fails, and the screen shows {string}")
    public void waitingForTheAgentFails(String agent, String task, String project, String shown)
            throws IOException {
        try {
            theAgentReachesWork(agent, task, project);
        } catch (AssertionError expected) {
            assertThat(screen).as("what stopped the agent").contains(shown);
            return;
        }
        throw new AssertionError(
                "The "
                        + agent
                        + " agent reached work, although it was expected to ask \""
                        + shown
                        + "\" first");
    }

    /**
     * Names a task's container, as Porelo names it.
     *
     * @param project The project.
     * @param task The task.
     * @return The container's name.
     */
    static String container(String project, String task) {
        return beginning(project) + TaskSteps.aName(task);
    }

    /**
     * Names what every container of a project's tasks begins with.
     *
     * @param project The project.
     * @return The beginning, its task's name follows.
     */
    static String beginning(String project) {
        final String checkedProject = TaskSteps.aName(project);
        // Project porelo's name and Porelo's are one word, said once.
        return checkedProject.equals("porelo") ? "porelo_" : "porelo-" + checkedProject + "_";
    }

    /**
     * Reads the screen tmux draws in a task, as text: joined lines, no colour, spaces as spaces.
     *
     * @param container The task's container.
     * @return The screen, or empty while there is no session to read yet.
     * @throws IOException If the machine cannot be reached.
     */
    private java.util.Optional<String> capture(String container) throws IOException {
        final Ssh.Output pane =
                world.run(
                        "podman exec --user root "
                                + Shell.quote(container)
                                + " tmux -S /run/porelo-tmux/tmux capture-pane -p -J");
        return pane.status() == 0 ? java.util.Optional.of(pane.out()) : java.util.Optional.empty();
    }

    private static void pause() {
        try {
            Thread.sleep(POLL.toMillis());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError("interrupted while waiting for the agent", ex);
        }
    }

    /** Whether a text has stayed on the screen for long enough. */
    static final class Steady {

        private final String text;

        private final Duration duration;

        private java.time.@Nullable Instant since;

        /**
         * Constructor.
         *
         * @param text What has to stay.
         * @param duration For how long.
         */
        Steady(String text, Duration duration) {
            this.text = text;
            this.duration = duration;
        }

        /**
         * Takes one reading of the screen.
         *
         * @param screen What the screen shows now.
         * @param now When it was read.
         * @return {@code true} once the text has been on every reading for the whole duration.
         */
        boolean seen(String screen, java.time.Instant now) {
            if (!screen.contains(text)) {
                since = null;
                return false;
            }
            if (since == null) {
                since = now;
            }
            return !now.isBefore(since.plus(duration));
        }
    }

    /**
     * Starts an unattended task that has to end within a bound the scenario states.
     *
     * <p>A run parked at a question is one that does not end; waiting it out is how a suite hangs
     * for an hour and reports nothing. So it is stopped at the bound and fails, saying so.
     *
     * @param project Project directory in the operator's home.
     * @param agent Which agent to run.
     * @param seconds How long the whole run may take.
     * @throws IOException If the machine cannot be reached.
     */
    @When(
            "a task nobody is watching is started in {string} for the {string} agent and ends within {int} seconds")
    public void anUnattendedTaskEndsWithin(String project, String agent, int seconds)
            throws IOException {
        endsWithin(boundedCommand(project, agent, seconds), seconds);
    }

    /**
     * Starts an unattended task, served by a provider the scenario names, that has to end within a
     * bound.
     *
     * <p>For an agent whose default provider the suite holds no key for: a run that ends at once on
     * a refused credential passes any bound and proves nothing about a question.
     *
     * @param project Project directory in the operator's home.
     * @param agent Which agent to run.
     * @param provider Which provider serves it.
     * @param seconds How long the whole run may take.
     * @throws IOException If the machine cannot be reached.
     */
    @When(
            "a task nobody is watching is started in {string} for the {string} agent through {string} and ends within {int} seconds")
    public void anUnattendedTaskThroughEndsWithin(
            String project, String agent, String provider, int seconds) throws IOException {
        endsWithin(
                boundedCommand(project, agent, seconds)
                        + " --provider "
                        + Shell.quote(TaskSteps.aName(provider)),
                seconds);
    }

    private void endsWithin(String command, int seconds) throws IOException {
        final Ssh.Output output = world.run(command);
        world.output(output);
        final String why = whyNotEnded(output.status(), seconds);
        assertThat(why).as("%s; it said:%n%s", why, world.redact(output.all())).isNull();
    }

    /**
     * Says why a bounded unattended run did not end within its bound, or {@code null} when it did.
     *
     * <p>Ended means finished: a run refused at once ends within any bound and proves nothing about
     * an agent that asks nothing, so only exit 0 is an end.
     *
     * @param status What {@code timeout} and the start exited with.
     * @param seconds The bound.
     * @return Why not, or {@code null}.
     */
    static @org.jspecify.annotations.Nullable String whyNotEnded(int status, int seconds) {
        if (status == TIMED_OUT || status == KILLED) {
            return "the run did not end within "
                    + seconds
                    + "s - an agent waiting on a question looks exactly like this";
        }
        return status == 0
                ? null
                : "the run ended within "
                        + seconds
                        + "s but did not finish: exit "
                        + status
                        + ", a start refused or a run that failed";
    }

    /** What {@code timeout} exits with when it had to stop the command. */
    static final int TIMED_OUT = 124;

    /** What {@code timeout -k} exits with when the command had to be killed after the stop. */
    static final int KILLED = 137;

    /**
     * Builds the command that starts an unattended task under a bound.
     *
     * @param project Project directory in the operator's home.
     * @param agent Which agent to run.
     * @param seconds The bound.
     * @return The command.
     */
    static String boundedCommand(String project, String agent, int seconds) {
        return bounded(TaskSteps.startCommand(project, agent), checked(seconds));
    }

    /**
     * Refuses a bound an unattended run may not be given.
     *
     * @param seconds The bound.
     * @return The same bound.
     */
    static int checked(int seconds) {
        if (seconds < 1) {
            throw new IllegalArgumentException("A bound is at least one second, not " + seconds);
        }
        if (seconds > UNATTENDED_CAP) {
            throw new IllegalArgumentException(
                    "An unattended run may be given at most "
                            + UNATTENDED_CAP
                            + " s, not "
                            + seconds
                            + ": about four times the slowest run measured");
        }
        return seconds;
    }

    /**
     * Puts a shell command under a bound: stopped at it, and killed ten seconds later if the stop
     * is not heeded.
     *
     * <p>A bound that only stops waits for the command to end; a start that did not end on the stop
     * held a leg's step until the kit's own limit, with no word of why.
     *
     * @param command The command.
     * @param seconds The bound.
     * @return The bounded command.
     */
    static String bounded(String command, int seconds) {
        checked(seconds);
        return "timeout -k 10 " + seconds + " " + command;
    }

    /**
     * Reads what an installed agent declares, from its own definition.
     *
     * @param agent The agent.
     * @return What it shows once at work, or empty when it declares nothing.
     * @throws IOException If the machine cannot be reached.
     */
    private Optional<Ready> declared(String agent) throws IOException {
        // An agent built before its definition mode, as a package upgrade's predecessor runs it,
        // answers its describe with the definition inside.
        final Ssh.Output described =
                world.run(definitionCommand(executable(AgentsAnswer.ask(world, agent))));
        assertThat(described.status())
                .as("the %s agent could not print its definition:%n%s", agent, described.all())
                .isZero();
        return ready(described.out());
    }

    /**
     * Reads where an installed agent's executable lies.
     *
     * @param agent The agent's entry of {@code porelo agents --json}.
     * @return Its {@code found_by}, which is the executable's path.
     */
    static String executable(JsonAnswer agent) {
        return agent.text("found_by");
    }

    /**
     * Builds the command that prints an agent's definition, from its executable.
     *
     * @param executable The executable's path.
     * @return The command.
     */
    static String definitionCommand(String executable) {
        final String quoted = Shell.quote(executable);
        return quoted + " definition 2>/dev/null || " + quoted + " describe";
    }

    /**
     * Reads the ready marker out of an agent's definition.
     *
     * @param describe What the agent's {@code definition} mode printed.
     * @return The marker and its bound, or empty when the agent declares none.
     */
    static Optional<Ready> ready(String describe) {
        final Object parsed = Json.parseExact(describe);
        if (!(parsed instanceof Map<?, ?> root)) {
            throw new AssertionError("An agent's description is a JSON object, not: " + describe);
        }
        final Map<?, ?> definition =
                root.get("definition") instanceof Map<?, ?> inner ? inner : root;
        final @Nullable Object text = definition.get("readyMarker");
        if (text == null || String.valueOf(text).isBlank()) {
            return Optional.empty();
        }
        final Object given = definition.get("readyWithinSeconds");
        final Duration bound;
        if (given == null) {
            bound = DEFAULT_BOUND;
        } else if (org.fuin.porelo.wire.WholeNumbers.whole(given).isPresent()) {
            bound = Duration.ofSeconds(org.fuin.porelo.wire.WholeNumbers.whole(given).getAsLong());
        } else {
            throw new AssertionError(
                    "readyWithinSeconds is no whole number of seconds in an agent's description: "
                            + given);
        }
        if (bound.compareTo(READY_CAP) > 0) {
            throw new AssertionError(
                    "The agent declares "
                            + bound.toSeconds()
                            + " s to reach work, above the kit's cap of "
                            + READY_CAP.toSeconds()
                            + " s: about four times the slowest agent measured");
        }
        return Optional.of(new Ready(String.valueOf(text), bound));
    }
}
