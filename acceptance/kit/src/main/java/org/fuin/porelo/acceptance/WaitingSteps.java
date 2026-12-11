package org.fuin.porelo.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.fuin.porelo.machines.Ssh;
import org.jspecify.annotations.Nullable;

/**
 * Whether Porelo shows an agent waiting for a person - the reading its declaration gives, asked of
 * Porelo itself.
 *
 * <p><strong>These steps read what Porelo says, never the screen.</strong> An agent repository
 * proves its own declaration at the version it pins by driving its agent to a question and asking
 * whether Porelo now shows it waiting - so a declaration that stopped matching fails that
 * repository's leg, where the version was moved. A step that matched the screen itself would prove
 * the step, not the product. <strong>No step here names an agent's wording</strong>: that is in the
 * agent's own declaration and nowhere else.
 */
public class WaitingSteps {

    /**
     * How long an agent may take to draw its first screen once its task exists: the start's cost,
     * which is the machine's, bounded apart from what a scenario asks.
     */
    static final Duration STARTS_WITHIN = Duration.ofSeconds(60);

    /**
     * How long a reading may take to show, from the agent's first screen: a screen is read every
     * few seconds.
     */
    static final Duration SHOWS_WITHIN = Duration.ofSeconds(60);

    /**
     * How long "not waiting" has to hold: a check that looked once would pass between two redraws.
     */
    static final Duration HOLDS_FOR = Duration.ofSeconds(8);

    private static final Duration POLL = Duration.ofSeconds(1);

    /** The screen read as waiting for a person. */
    static final String WAITING = "WAITING";

    /** The screen read as not waiting. */
    static final String NOT_WAITING = "NOT_WAITING";

    /** The state {@code task status --json} answers for no such task, with exit zero. */
    private static final String ABSENT = "absent";

    private static final ShownWithin.Clock CLOCK =
            new ShownWithin.Clock() {
                @Override
                public Instant now() {
                    return Instant.now();
                }

                @Override
                public void pause() {
                    WaitingSteps.pause();
                }
            };

    private final World world;

    /**
     * Constructor with the scenario's state.
     *
     * @param world What the scenario holds.
     */
    public WaitingSteps(World world) {
        this.world = world;
    }

    /**
     * Asserts that Porelo shows an attached agent waiting for a person.
     *
     * @param agent The agent, as a scenario names it.
     * @param task The task.
     * @param project The task's project.
     * @throws IOException If the machine cannot be reached.
     */
    @Then("porelo shows the {string} agent in task {string} of {string} waiting for a person")
    public void showsWaiting(String agent, String task, String project) throws IOException {
        shown(
                project,
                task,
                () -> new ShownWithin.Look(status(project, task), null),
                look -> WAITING.equals(screen(look.status())),
                Duration.ZERO,
                "the " + agent + " agent shown waiting",
                "If its screen shows a question, the agent's waiting declaration no longer fits it.");
    }

    /**
     * Asserts that Porelo shows an attached agent not waiting, and keeps showing that.
     *
     * @param agent The agent.
     * @param task The task.
     * @param project The task's project.
     * @throws IOException If the machine cannot be reached.
     */
    @Then("porelo shows the {string} agent in task {string} of {string} not waiting for a person")
    public void showsNotWaiting(String agent, String task, String project) throws IOException {
        shown(
                project,
                task,
                () -> new ShownWithin.Look(status(project, task), null),
                look -> {
                    final String screen = screen(look.status());
                    assertThat(screen)
                            .as(
                                    "the %s agent read as waiting when it asks nothing:%n%s",
                                    agent, look.report())
                            .isNotEqualTo(WAITING);
                    return NOT_WAITING.equals(screen);
                },
                HOLDS_FOR,
                "the "
                        + agent
                        + " agent shown not waiting for "
                        + HOLDS_FOR.toSeconds()
                        + "s unbroken",
                "'cannot say' is not 'not waiting'.");
    }

    /**
     * Asserts that Porelo says an attached agent is at rest, by its declaration of rest: in {@code
     * task status} and on the task's row of {@code task list}, and that it keeps saying so.
     *
     * @param agent The agent.
     * @param task The task.
     * @param project The task's project.
     * @throws IOException If the machine cannot be reached.
     */
    @Then("porelo shows the {string} agent in task {string} of {string} at rest")
    public void showsAtRest(String agent, String task, String project) throws IOException {
        showsActivity(agent, task, project, "AT_REST");
    }

    /**
     * Asserts that Porelo says an attached agent is working, by its declaration of rest, and keeps
     * saying so.
     *
     * @param agent The agent.
     * @param task The task.
     * @param project The task's project.
     * @throws IOException If the machine cannot be reached.
     */
    @Then("porelo shows the {string} agent in task {string} of {string} working")
    public void showsWorking(String agent, String task, String project) throws IOException {
        showsActivity(agent, task, project, "WORKING");
    }

    private void showsActivity(String agent, String task, String project, String activity)
            throws IOException {
        shown(
                project,
                task,
                () -> new ShownWithin.Look(status(project, task), listed(project, task)),
                look -> {
                    final JsonAnswer row = look.row();
                    return activity.equals(activity(look.status()))
                            && row != null
                            && activity.equals(row.text("activity"));
                },
                HOLDS_FOR,
                "the "
                        + agent
                        + " agent shown "
                        + activity
                        + " for "
                        + HOLDS_FOR.toSeconds()
                        + "s unbroken in its status and its row",
                "If its screen shows it so, the agent's at_rest no longer fits it.");
    }

    private void shown(
            String project,
            String task,
            ShownWithin.Status look,
            java.util.function.Predicate<ShownWithin.Look> shown,
            Duration holds,
            String what,
            String hint)
            throws IOException {
        existsBy(project, task);
        final ShownWithin.Took took =
                new ShownWithin(CLOCK, STARTS_WITHIN, SHOWS_WITHIN)
                        .waitFor(look, shown, holds, what, hint);
        // The suite log keeps what each part cost, which is what any change to a bound is read by.
        System.out.println(
                "task "
                        + task
                        + " of "
                        + project
                        + ": first screen "
                        + took.start().toMillis()
                        + " ms after the step found the task, then "
                        + took.state().toMillis()
                        + " ms to "
                        + what);
    }

    /**
     * Starts a named unattended task that has to end within a bound.
     *
     * @param task The task's name.
     * @param project Project directory in the operator's home.
     * @param agent Which agent to run.
     * @param seconds How long the whole run may take.
     * @throws IOException If the machine cannot be reached.
     */
    @When(
            "a task called {string} nobody is watching is started in {string} for the {string} agent and ends within {int} seconds")
    public void aNamedUnattendedTask(String task, String project, String agent, int seconds)
            throws IOException {
        final Ssh.Output output = world.run(namedCommand(task, project, agent, seconds));
        world.output(output);
        final String why = ReadySteps.whyNotEnded(output.status(), seconds);
        assertThat(why).as("%s; it said:%n%s", why, world.redact(output.all())).isNull();
    }

    /**
     * Builds the command that starts a named unattended task under a bound.
     *
     * @param task The task's name.
     * @param project Project directory in the operator's home.
     * @param agent Which agent to run.
     * @param seconds The bound.
     * @return The command.
     */
    static String namedCommand(String task, String project, String agent, int seconds) {
        return ReadySteps.bounded(
                TaskSteps.startCommand(project, agent)
                        .replaceFirst(
                                "^porelo task start ",
                                "porelo task start " + Shell.quote(TaskSteps.aName(task)) + " "),
                seconds);
    }

    /**
     * Asserts what Porelo says a task's last run said last.
     *
     * @param task The task.
     * @param project The task's project.
     * @param said What it must have said.
     * @throws IOException If the machine cannot be reached.
     */
    @Then("porelo says task {string} of {string} last said {string}")
    public void lastSaid(String task, String project, String said) throws IOException {
        final JsonAnswer status = status(project, task);
        assertThat(status.text("lastMessage"))
                .as("the lastMessage of 'porelo task status --json':%n%s", status.shown())
                .isEqualTo(said);
    }

    /**
     * Waits for a task typed at a terminal to exist.
     *
     * <p>The step's own bounds count from then: before it, the task's image is still being built,
     * which the agent has no say in - measured, a scenario asked about a task that did not exist
     * yet.
     *
     * @param project The task's project.
     * @param task The task.
     * @throws IOException If the machine cannot be reached.
     */
    private void existsBy(String project, String task) throws IOException {
        final Instant deadline = Instant.now().plusSeconds(LiveTaskSteps.START_SECONDS);
        while (true) {
            final Ssh.Output output = world.run(statusCommand(project, task));
            if (output.status() == 0
                    && exists(
                            JsonAnswer.parse(
                                    statusCommand(project, task), output.out(), world::redact))) {
                return;
            }
            if (Instant.now().isAfter(deadline)) {
                throw new AssertionError(
                        "task "
                                + task
                                + " of "
                                + project
                                + " did not appear within "
                                + LiveTaskSteps.START_SECONDS
                                + "s:\n"
                                + output.all());
            }
            pause();
        }
    }

    /**
     * Asserts that Porelo has recorded a session for a task, which its next start continues.
     *
     * @param task The task.
     * @param project The task's project.
     * @throws IOException If the machine cannot be reached.
     */
    @Then("porelo says task {string} of {string} has a session to continue")
    public void hasASession(String task, String project) throws IOException {
        final JsonAnswer status = status(project, task);
        assertThat(status.text("session"))
                .as("the session of 'porelo task status --json':%n%s", status.shown())
                .isNotBlank();
    }

    /**
     * Asserts what the screen tmux draws in a task shows, within a bound.
     *
     * <p>For a suite that knows its agent's wording - the stub's - and never for a step an agent
     * repository reuses: those ask Porelo.
     *
     * @param task The task.
     * @param project The task's project.
     * @param shown What the screen must show.
     * @throws IOException If the machine cannot be reached.
     */
    @Then("the screen of task {string} of {string} shows {string}")
    public void theScreenShows(String task, String project, String shown) throws IOException {
        final String container = ReadySteps.container(project, task);
        final Instant deadline = Instant.now().plusSeconds(LiveTaskSteps.START_SECONDS);
        String screen = "";
        while (Instant.now().isBefore(deadline)) {
            final Ssh.Output pane =
                    world.run(
                            "podman exec --user root "
                                    + Shell.quote(container)
                                    + " tmux -S /run/porelo-tmux/tmux capture-pane -p -J");
            screen = pane.out();
            if (pane.status() == 0 && screen.contains(shown)) {
                return;
            }
            pause();
        }
        throw new AssertionError(
                "The screen in " + container + " did not show \"" + shown + "\":\n" + screen);
    }

    private JsonAnswer status(String project, String task) throws IOException {
        return present(JsonAnswer.ask(world, statusCommand(project, task)));
    }

    private static String statusCommand(String project, String task) {
        return "porelo task status " + Shell.quote(ReadySteps.container(project, task)) + " --json";
    }

    private @Nullable JsonAnswer listed(String project, String task) throws IOException {
        return row(JsonAnswer.ask(world, "porelo task list --json"), project, task).orElse(null);
    }

    /**
     * Says whether {@code porelo task status --json} answered a task, which it answers with exit
     * zero and the state {@code absent} when there is none.
     *
     * @param status Its answer.
     * @return Whether the task exists.
     */
    static boolean exists(JsonAnswer status) {
        return !ABSENT.equals(status.text("state"));
    }

    /**
     * Requires {@code porelo task status --json} to have answered a task, so that an absent one
     * fails as absent rather than as a field it does not carry.
     *
     * @param status Its answer.
     * @return The same answer.
     */
    static JsonAnswer present(JsonAnswer status) {
        if (!exists(status)) {
            throw new AssertionError(
                    "task absent: 'porelo task status --json' answered no task called "
                            + status.text("name")
                            + ":\n"
                            + status.shown());
        }
        return status;
    }

    /**
     * Finds a task's row in what {@code porelo task list --json} answered, by its container and its
     * project: a task of the same name in another project - one a failed scenario left dead - is
     * not this one.
     *
     * @param list The list's answer.
     * @param project The task's project.
     * @param task The task's name.
     * @return The row, or empty if none is listed.
     */
    static Optional<JsonAnswer> row(JsonAnswer list, String project, String task) {
        final String container = ReadySteps.container(project, task);
        for (final JsonAnswer row : list.entries("tasks")) {
            // Both read before either is compared, so a row that lost one fails naming it.
            final String name = row.text("name");
            final String of = row.text("project");
            if (name.equals(container) && of.equals(project)) {
                return Optional.of(row);
            }
        }
        return Optional.empty();
    }

    /**
     * Reads a task's activity, the enum name its printed word is made from ({@code AT_REST}, {@code
     * WORKING}, ...).
     *
     * @param status What {@code porelo task status --json} answered.
     * @return The activity.
     */
    static String activity(JsonAnswer status) {
        return present(status).text("activity");
    }

    /**
     * Reads how Porelo reads the agent's screen ({@code WAITING}, {@code NOT_WAITING}, {@code
     * UNDECLARED}, {@code UNSEEN}).
     *
     * @param status What {@code porelo task status --json} answered.
     * @return The reading.
     */
    static String screen(JsonAnswer status) {
        return present(status).text("screen");
    }

    private static void pause() {
        try {
            Thread.sleep(POLL.toMillis());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError("interrupted while asking Porelo", ex);
        }
    }
}
