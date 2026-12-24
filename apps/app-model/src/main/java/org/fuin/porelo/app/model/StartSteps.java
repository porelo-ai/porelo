package org.fuin.porelo.app.model;

import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.function.Consumer;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.core.process.ProgramLog;
import org.jspecify.annotations.Nullable;

/** The words and transitions of a task's start, shared by every surface. */
public final class StartSteps implements TaskRunner.StartProgress {
    private final Consumer<StartStep> consumer;
    private final StartStepFile recording;
    private @Nullable StartStep current;
    private @Nullable Path directory;
    private String scheme = "";
    private String without = "";
    private String refusal = "";

    /** The task's container once it exists; every later step names it. */
    private String container = "";

    /**
     * Creates a listener.
     *
     * @param consumer Where transitions go.
     */
    public StartSteps(Consumer<StartStep> consumer) {
        this(consumer, ProgramLog.writer("the step of a start could not be recorded"));
    }

    /**
     * Creates a listener with a destination for best-effort progress warnings.
     *
     * @param consumer Where transitions go.
     * @param warnings Where the first persistence failure is reported.
     */
    public StartSteps(Consumer<StartStep> consumer, PrintWriter warnings) {
        this.consumer = consumer;
        this.recording = new StartStepFile(warnings);
    }

    /**
     * Says the task's container exists: every step from here on names it, so a client that stops
     * reading the start still finds the task.
     *
     * @param name The container's name.
     */
    public void at(String name) {
        this.container = name;
    }

    /**
     * Begins a stage.
     *
     * @param step The stage.
     */
    public void started(StartStep.Step step) {
        if (current != null && current.step() == step) {
            return;
        }
        if (current != null) {
            done(current.step());
        }
        refusal = "";
        publish(step, StartStep.State.STARTED, "", "");
    }

    /**
     * Reports one source of a new checkout: each is begun, then done or failed on its own.
     *
     * @param state What it is doing.
     * @param directory The source's directory.
     * @param cause With a failure, why.
     */
    public void checkout(final StartStep.State state, final String directory, final String cause) {
        final String shown = StartStep.cleanWaitingOn(directory);
        final StartStep event =
                new StartStep(
                        StartStep.Step.CHECKOUT,
                        state,
                        "Adding '" + shown + "' to the checkout",
                        "",
                        StartStep.cleanCause(cause),
                        container,
                        directory);
        refusal = "";
        // A source that is added or failed ended its own step: nothing is left for the next stage.
        current = state == StartStep.State.STARTED ? event : null;
        consumer.accept(event);
    }

    /**
     * Begins enrollment on a transport.
     *
     * @param scheme The transport scheme.
     */
    public void conversation(String scheme) {
        this.scheme = scheme;
        this.without = "";
        started(StartStep.Step.CONVERSATION);
    }

    /**
     * Says once that a start takes part in no conversation, as the normal case of its project, and
     * completes the stage: nothing failed and nothing waits.
     *
     * @param why The words every surface shows for the stage.
     */
    public void noConversation(String why) {
        this.without = why;
        started(StartStep.Step.CONVERSATION);
        done(StartStep.Step.CONVERSATION);
        this.without = "";
    }

    /**
     * Reports an outside wait.
     *
     * @param step The stage.
     * @param waitingOn The dependency.
     */
    public void waiting(StartStep.Step step, String waitingOn) {
        publish(step, StartStep.State.WAITING, StartStep.cleanWaitingOn(waitingOn), "");
    }

    /**
     * Completes a stage.
     *
     * @param step The stage.
     */
    public void done(StartStep.Step step) {
        publish(step, StartStep.State.DONE, "", "");
        current = null;
        if (step == StartStep.Step.HELPERS || step == StartStep.Step.AGENT) {
            clear();
        }
    }

    /**
     * Refuses a stage.
     *
     * @param step The stage.
     * @param cause Why it failed.
     */
    public void failed(StartStep.Step step, String cause) {
        publish(step, StartStep.State.FAILED, "", StartStep.cleanCause(cause));
        current = null;
        clear();
    }

    /**
     * Keeps the first reason's detail of this stage as its cause, in the words the refusal is said
     * in, without Porelo's prefix: for a start that ended for a reason it knows.
     *
     * @param detail The lines the refusal says, in order; the first is the cause.
     */
    public void reasoned(java.util.List<String> detail) {
        if (!detail.isEmpty()) {
            refusal(detail.getFirst());
        }
    }

    /**
     * Keeps the first printed refusal of this stage: for text a collaborator printed, until those
     * print notices; a start that ended for a reason it knows uses {@link #reasoned}.
     *
     * @param line The original error line.
     */
    public void refusal(String line) {
        if (refusal.isEmpty()) {
            refusal = StartStep.cleanCause(line.lines().findFirst().orElse(""));
        }
    }

    /**
     * Refuses an active dependency stage before its wrapper can hide the last error line.
     *
     * @param step The stage that uses the dependency.
     * @param error The dependency's stderr.
     */
    public void dependencyFailed(StartStep.Step step, String error) {
        if (current != null && current.step() == step) {
            dependencyFailed(error);
        }
    }

    /**
     * Refuses the current step with the dependency's last diagnostic.
     *
     * @param stderr The dependency's stderr.
     */
    public void dependencyFailed(String stderr) {
        if (current != null) {
            failed(current.step(), stderr);
        }
    }

    /**
     * Ends a launch's active stage.
     *
     * @param code Its exit code.
     */
    public void finish(int code) {
        if (current != null) {
            if (code == 0) {
                done(current.step());
            } else {
                failed(current.step(), refusal);
            }
        }
        clear();
    }

    /**
     * Starts recording after the task's state exists.
     *
     * @param directory The existing state directory.
     */
    public void recordIn(Path directory) {
        this.directory = directory;
        if (current != null) {
            recording.write(directory, current);
        }
    }

    /** Removes a phase when the launch ends. */
    public void clear() {
        final Path state = directory;
        if (state != null) {
            recording.clear(state);
        }
    }

    /** {@inheritDoc} */
    @Override
    public void imageStarted() {
        started(StartStep.Step.IMAGE);
        waiting(StartStep.Step.IMAGE, "podman build");
    }

    /** {@inheritDoc} */
    @Override
    public void imageDone() {
        done(StartStep.Step.IMAGE);
    }

    /** {@inheritDoc} */
    @Override
    public void containerStarted() {
        started(StartStep.Step.CONTAINER);
    }

    /** {@inheritDoc} */
    @Override
    public void containerDone() {
        done(StartStep.Step.CONTAINER);
    }

    /**
     * Renders one transition.
     *
     * @param out The terminal.
     * @param step The transition.
     */
    public static void render(PrintWriter out, StartStep step) {
        switch (step.state()) {
            case STARTED -> out.println("step      " + step.text());
            case WAITING -> out.println("waiting   " + step.waitingOn());
            case FAILED ->
                    out.println(
                            "failed    "
                                    + step.text()
                                    + (step.cause().isEmpty() ? "" : ": " + step.cause()));
            case DONE -> {}
        }
        out.flush();
    }

    private void publish(
            StartStep.Step step, StartStep.State state, String waitingOn, String cause) {
        final String text =
                switch (step) {
                    case CHECKOUT -> "Making the checkout";
                    case SOURCE -> "Reading the project and its source";
                    case CHECKS -> "Checking the machine, the egress and the upstream";
                    case CREDENTIALS -> "Opening the vault and the task's credentials";
                    case WORKSPACE -> "Bringing the gate's mirror up to its upstream";
                    case CONVERSATION ->
                            without.isEmpty()
                                    ? "Joining the project's conversation"
                                            + (scheme.isEmpty() ? "" : " on " + scheme)
                                    : without;
                    case IMAGE -> "Preparing and building the task's image";
                    case CONTAINER -> "Creating and starting the container";
                    case HELPERS -> "Starting the task's gate, credential proxy and helpers";
                    case AGENT -> "Running the agent";
                };
        final StartStep event = new StartStep(step, state, text, waitingOn, cause, container);
        current = event;
        final Path path = directory;
        if (path != null) {
            recording.write(path, event);
        }
        consumer.accept(event);
    }
}
