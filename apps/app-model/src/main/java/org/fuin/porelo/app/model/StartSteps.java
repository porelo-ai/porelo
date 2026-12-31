package org.fuin.porelo.app.model;

import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.core.process.ProgramLog;
import org.fuin.porelo.core.process.StepLog;
import org.fuin.porelo.runtime.container.ImageCache;
import org.fuin.porelo.runtime.container.ImagePart;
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

    /** What writes the steps of a start to the step log, while one runs. */
    private @Nullable Lines lines;

    /** The start these are the steps of, where it is followed as a whole. */
    private @Nullable Whole whole;

    /** Who judges how far the start is. */
    private @Nullable Judge judge;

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
        final Listed to = listed();
        if (to != null) {
            to.container(name);
        }
    }

    /**
     * Returns what names the start these are the steps of.
     *
     * @return The id of its record, or {@code null} when it has none.
     */
    public @Nullable String startId() {
        final Listed to = listed();
        return to == null ? null : to.id();
    }

    /**
     * Says the name the start's task got, where it had none when the start was accepted.
     *
     * @param task The task's own name.
     */
    public void named(final String task) {
        final Listed to = listed();
        if (to != null) {
            to.named(task);
        }
    }

    private @Nullable Listed listed() {
        final Whole of = whole;
        return of == null ? null : of.listed;
    }

    private void told(final StartStep event) {
        final Listed to = listed();
        if (to != null) {
            to.step(event);
        }
    }

    /**
     * Says that the task is handed to its session or its run, which is the start's good end and
     * cannot be undone.
     *
     * @return {@code false} when the start was called off before, so that nothing may be handed on.
     */
    public boolean handedOver() {
        final Listed to = listed();
        return to == null || to.handedOver();
    }

    /**
     * Says whether somebody asked that this start ends.
     *
     * @return Whether they did.
     */
    public boolean calledOff() {
        final Listed to = listed();
        return to != null && to.calledOff();
    }

    /**
     * Lets nobody interrupt this start any more, and ends the interrupt of one who did.
     *
     * @return Whether somebody called the start off.
     */
    public boolean settle() {
        final Listed to = listed();
        return to != null && to.settle();
    }

    /**
     * Runs what an interrupt must not cut short; the start can be called off after it as before.
     *
     * @param run What runs.
     */
    public void uninterrupted(final Runnable run) {
        final Listed to = listed();
        if (to == null || to.settled()) {
            run.run();
            return;
        }
        to.settle();
        try {
            run.run();
        } finally {
            to.reopen();
        }
    }

    /** Says that a launch begins, which can be called off again. */
    public void reopen() {
        final Listed to = listed();
        if (to != null) {
            to.reopen();
        }
    }

    /** Says that the start ends because somebody stopped it or its task. */
    public void stopped() {
        final Listed to = listed();
        if (to != null) {
            to.stopped();
        }
    }

    /**
     * Says what a start that was stopped could not take away.
     *
     * @param what What is left, for a person.
     */
    public void leftOver(final String what) {
        final Listed to = listed();
        if (to != null) {
            to.leftOver(what);
        }
    }

    /**
     * Keeps why the start fails.
     *
     * @param reason The contract's word.
     * @param exitCode Its exit code.
     * @param detail The lines that say why.
     */
    public void failedFor(
            final String reason, final int exitCode, final java.util.List<String> detail) {
        final Listed to = listed();
        if (to != null) {
            to.failed(reason, exitCode, detail);
        }
    }

    /**
     * Writes every step from here on to the step log, until {@link #unlogged}. A start asks for it;
     * a task brought back uses the same steps and writes none.
     *
     * @param task Names the task, asked for each line; {@code null} while no name is known.
     */
    public void logged(final Supplier<@Nullable String> task) {
        lines = new Lines(task);
        final Whole of = whole;
        if (of != null) {
            of.of(task);
        }
    }

    /**
     * Says which start these are the steps of: they say its task's name, when its first step begins
     * and how it ends.
     *
     * @param whole The start.
     * @return This.
     */
    public StartSteps within(final Whole whole) {
        this.whole = whole;
        return this;
    }

    /**
     * Says what is told of every step from here on, and of every repository counted, to judge how
     * far the start is.
     *
     * @param judge Who is told.
     * @return This.
     */
    public StartSteps judgedBy(final Judge judge) {
        this.judge = judge;
        return this;
    }

    /**
     * Says which repositories the start fetches next, before the first count.
     *
     * @param names Their names, each once and in order.
     */
    public void reading(final java.util.List<String> names) {
        final Judge to = judge;
        if (to != null) {
            to.reading(names);
        }
    }

    /**
     * One repository a start is done with, fetched or left out.
     *
     * @param repository Its name.
     * @param took How long it took by itself, whatever ran beside it.
     */
    public record Fetched(String repository, java.time.Duration took) {}

    /**
     * Says how many of the repositories the start fetches are done, fetched or left out: once with
     * none before the first, and after each one, in whatever order they end.
     *
     * @param done How many are done.
     * @param of How many there are.
     * @param last The one that ended last, or {@code null} for the first count.
     */
    public void counted(final int done, final int of, final @Nullable Fetched last) {
        final Judge to = judge;
        if (to != null) {
            to.counted(done, of, last);
        }
        final Listed at = listed();
        if (at != null) {
            at.counted(done, of);
        }
        measured();
    }

    private void tell(final StartStep event) {
        final Judge to = judge;
        if (to != null) {
            to.step(event);
        }
        told(event);
        measured();
        consumer.accept(event);
    }

    /** Lists how far the start is, as judged by what ended so far. */
    private void measured() {
        final Judge by = judge;
        final Listed to = listed();
        if (by != null && to != null) {
            to.measured(by.share(), by.secondsLeft(), by.laterSeconds());
        }
    }

    /** Says that the start is done: its task is up, whatever runs in it from here on. */
    public void taskUp() {
        final Whole of = whole;
        if (of != null) {
            of.done();
        }
    }

    /** Begins, in the step log alone, the time the container's files are placed in. */
    public void placingFiles() {
        final Lines to = lines;
        if (to != null) {
            to.placingFiles();
            entered();
        }
    }

    private void entered() {
        final Whole of = whole;
        if (of != null) {
            of.entered();
        }
    }

    /**
     * Ends what is still open in the step log as failed, or as canceled where that was said: for a
     * start that ended, before what it made is cleaned up.
     */
    public void logEnded() {
        final Lines to = lines;
        if (to != null) {
            to.close();
        }
        final Whole of = whole;
        if (to != null && of != null) {
            of.logEnded();
        }
    }

    /** Ends what is still open in the step log and writes no step to it from here on. */
    public void unlogged() {
        logEnded();
        lines = null;
    }

    /** Says that the step that ends next is called off: the step log says so and not failed. */
    public void canceled() {
        final Lines to = lines;
        if (to != null) {
            to.canceled();
        }
        final Whole of = whole;
        if (of != null) {
            of.canceled();
        }
    }

    /**
     * As {@link #canceled()} where the failure comes of an interrupted wait or command.
     *
     * @param failure What ends the step.
     */
    public void canceledBy(final Throwable failure) {
        if (calledOff(failure)) {
            canceled();
        }
    }

    private static boolean calledOff(final Throwable failure) {
        for (Throwable each = failure; each != null; each = each.getCause()) {
            if (each instanceof InterruptedException) {
                return true;
            }
        }
        return false;
    }

    /**
     * Begins a stage.
     *
     * @param step The stage.
     */
    public void started(StartStep.Step step) {
        if (at(step)) {
            return;
        }
        begin(step);
        final Lines to = lines;
        if (to != null && step == StartStep.Step.IMAGE) {
            to.preparing();
        }
    }

    private boolean at(final StartStep.Step step) {
        return current != null && current.step() == step;
    }

    private void begin(final StartStep.Step step) {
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
        log(StartStep.Step.CHECKOUT, state);
        tell(event);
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
        if (at(StartStep.Step.IMAGE)) {
            // What came before the image in its step is over; the build tells its own parts.
            partEnded(null, null);
        } else {
            begin(StartStep.Step.IMAGE);
        }
        waiting(StartStep.Step.IMAGE, "podman build");
    }

    /** {@inheritDoc} */
    @Override
    public void imageDone() {
        done(StartStep.Step.IMAGE);
    }

    /** {@inheritDoc} In the step log alone, within the image's own step. */
    @Override
    public void partBegan(final ImagePart part) {
        final Lines to = lines;
        if (to != null) {
            to.partBegan(part);
        }
    }

    /** {@inheritDoc} */
    @Override
    public void partEnded(final @Nullable ImageCache cache, final @Nullable Throwable failure) {
        final Lines to = lines;
        if (to != null) {
            to.partEnded(cache, failure);
        }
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
        // A stage that is only named, as a start without a conversation does, is no step taken.
        if (step != StartStep.Step.CONVERSATION || without.isEmpty()) {
            log(step, state);
        }
        tell(event);
    }

    private void log(final StartStep.Step step, final StartStep.State state) {
        final Lines to = lines;
        if (to == null) {
            return;
        }
        switch (state) {
            case STARTED -> {
                to.begun(step);
                entered();
            }
            case DONE -> to.ended(step, true);
            case FAILED -> to.ended(step, false);
            case WAITING -> {}
        }
    }

    /**
     * Writes the steps of one start to the step log, each with one line when it begins and one when
     * it ends. It is told the step and how it ended, never what a step says of itself.
     */
    private static final class Lines {

        private final Supplier<@Nullable String> task;

        private StepLog.@Nullable Step open;

        private StartStep.@Nullable Step step;

        private boolean canceled;

        /** The part of the image that is built, within the step that is open. */
        private StepLog.@Nullable Step part;

        /**
         * Creates it.
         *
         * @param task Names the task, or answers {@code null} while no name is known.
         */
        Lines(final Supplier<@Nullable String> task) {
            this.task = task;
        }

        /** Begins a step; one still open went well, since the start went on. */
        void begun(final StartStep.Step now) {
            end(StepLog.Result.OK);
            step = now;
            open = StepLog.current().started(name(now), task);
        }

        /** Begins the placing of files, which is a step of the log and none a person is shown. */
        void placingFiles() {
            end(StepLog.Result.OK);
            open = StepLog.current().started(StepLog.Name.START_FILES, task);
        }

        /** Begins what a start does in the image's step before the image is asked for. */
        void preparing() {
            part = StepLog.current().started(StepLog.Name.IMAGE_PREPARE, task);
        }

        /** Begins a part of the image, which leaves the image's own step open. */
        void partBegan(final ImagePart which) {
            part = StepLog.current().started(name(which), task);
        }

        /** Ends the part of the image that is open. */
        void partEnded(final @Nullable ImageCache cache, final @Nullable Throwable failure) {
            final StepLog.Step ending = part;
            part = null;
            if (ending == null) {
                return;
            }
            final StepLog.Result result;
            if (failure == null) {
                result = StepLog.Result.OK;
            } else {
                result = calledOff(failure) ? StepLog.Result.CANCELED : failed();
            }
            ending.ended(result, cache == null ? null : said(cache));
        }

        /**
         * Ends a step that is open. A step that never began has no line, and another one still open
         * went well, since the start went on to this one.
         */
        void ended(final StartStep.Step which, final boolean well) {
            end(well || which != step ? StepLog.Result.OK : failed());
        }

        /** Says that what ends the open step is that it was called off, not that it failed. */
        void canceled() {
            canceled = true;
        }

        /** Ends what is still open: the start ended without saying so. */
        void close() {
            end(failed());
        }

        /** A thread called off can end a wait in an error that does not say so. */
        private StepLog.Result failed() {
            return canceled || Thread.currentThread().isInterrupted()
                    ? StepLog.Result.CANCELED
                    : StepLog.Result.FAILED;
        }

        private void end(final StepLog.Result result) {
            final StepLog.Step within = part;
            part = null;
            if (within != null) {
                within.ended(result);
            }
            final StepLog.Step ending = open;
            open = null;
            step = null;
            canceled = false;
            if (ending != null) {
                ending.ended(result);
            }
        }

        private static StepLog.Cache said(final ImageCache cache) {
            return switch (cache) {
                case ALL -> StepLog.Cache.ALL;
                case SOME -> StepLog.Cache.SOME;
                case NONE -> StepLog.Cache.NONE;
            };
        }

        private static StepLog.Name name(final ImagePart part) {
            return switch (part) {
                case BASE -> StepLog.Name.IMAGE_BASE;
                case PACKAGES -> StepLog.Name.IMAGE_PACKAGES;
                case AGENT -> StepLog.Name.IMAGE_AGENT;
                case PROJECT -> StepLog.Name.IMAGE_PROJECT;
                case END -> StepLog.Name.IMAGE_END;
                case OTHER -> StepLog.Name.IMAGE_OTHER;
            };
        }

        private static StepLog.Name name(final StartStep.Step step) {
            return switch (step) {
                case CHECKOUT -> StepLog.Name.START_CHECKOUT;
                case SOURCE -> StepLog.Name.START_SOURCE;
                case CHECKS -> StepLog.Name.START_CHECKS;
                case CREDENTIALS -> StepLog.Name.START_CREDENTIALS;
                case WORKSPACE -> StepLog.Name.START_WORKSPACE;
                case CONVERSATION -> StepLog.Name.START_CONVERSATION;
                case IMAGE -> StepLog.Name.START_IMAGE;
                case CONTAINER -> StepLog.Name.START_CONTAINER;
                case HELPERS -> StepLog.Name.START_HELPERS;
                case AGENT -> StepLog.Name.START_AGENT;
            };
        }
    }

    /**
     * Where a start is listed for every process of the account while it goes on, whether or not its
     * steps are logged. It ends once, by the hand-over or by who began it, and nothing said after
     * that changes it.
     */
    public interface Listed {

        /**
         * Returns what names the start.
         *
         * @return The id of its record.
         */
        String id();

        /**
         * Says the step it is at.
         *
         * @param step The step.
         */
        void step(StartStep step);

        /**
         * Says how many repositories are fetched, while they are; the next step ends it.
         *
         * @param done How many.
         * @param of Of how many.
         */
        void counted(int done, int of);

        /**
         * Says how far the start is.
         *
         * @param share How much is done, from 0 to 1; a smaller one than before changes nothing.
         * @param secondsLeft How long it probably still takes, or {@code null} when nothing was
         *     measured.
         * @param laterSeconds How much of it is after what goes on now, which does not pass by
         *     waiting.
         */
        void measured(double share, @Nullable Long secondsLeft, long laterSeconds);

        /**
         * Says the name its task got.
         *
         * @param task The task's own name.
         */
        void named(String task);

        /**
         * Says that the task's container exists.
         *
         * @param name Its name.
         */
        void container(String name);

        /**
         * Keeps why the start fails, for its end.
         *
         * @param reason The contract's word.
         * @param exitCode Its exit code.
         * @param detail The lines that say why.
         */
        void failed(String reason, int exitCode, java.util.List<String> detail);

        /**
         * Ends it well, unless it was called off.
         *
         * @return Whether it ended well.
         */
        boolean handedOver();

        /**
         * Says whether somebody called it off.
         *
         * @return Whether they did.
         */
        boolean calledOff();

        /**
         * Takes no interrupt from here on, and ends the one of a call that came first.
         *
         * @return Whether somebody called it off.
         */
        boolean settle();

        /**
         * Says whether it takes no interrupt now.
         *
         * @return Whether it does not.
         */
        boolean settled();

        /** Can be interrupted again, unless it was called off. */
        void reopen();

        /** Keeps that it ends because somebody stopped it or its task. */
        void stopped();

        /**
         * Keeps what a start that was stopped could not take away.
         *
         * @param what What is left.
         */
        void leftOver(String what);
    }

    /**
     * One start in the step log, from the moment it is asked for until its task is up or it has
     * failed: the step around all its others, whose end says that the start is done. Within it
     * stands the time before the first of them. Used by one thread at a time.
     */
    public static final class Whole implements AutoCloseable {

        private final StepLog.Step whole;

        private final StepLog.Step request;

        private @Nullable Supplier<@Nullable String> task;

        private boolean canceled;

        /** Where the start is listed, or {@code null} for one that is not. */
        private @Nullable Listed listed;

        private Whole() {
            whole = StepLog.current().started(StepLog.Name.START_TASK, this::named);
            request = StepLog.current().started(StepLog.Name.START_REQUEST, this::named);
        }

        /**
         * Begins it.
         *
         * @return The start, whose end the caller owes.
         */
        public static Whole begin() {
            return new Whole();
        }

        /**
         * Says where the start is listed; its end in the log is not its end in the list.
         *
         * @param listed Where it is listed, or {@code null} for a dry run.
         * @return This.
         */
        public Whole listedAt(final @Nullable Listed listed) {
            this.listed = listed;
            return this;
        }

        private @Nullable String named() {
            final Supplier<@Nullable String> from = task;
            return from == null ? null : from.get();
        }

        /**
         * Says how its task is called from here on.
         *
         * @param task Names the task, or answers {@code null} while no name is known.
         */
        void of(final Supplier<@Nullable String> task) {
            this.task = task;
        }

        /**
         * Says that a task that exists already is meant.
         *
         * @param container The task's container.
         */
        public void found(final String container) {
            of(() -> container);
        }

        /** Says that the first of its steps begins. */
        void entered() {
            request.ended(StepLog.Result.OK);
        }

        /** Says that what ends it next is that it was called off, not that it failed. */
        void canceled() {
            canceled = true;
        }

        /** Ends it well: its task is up. */
        public void done() {
            end(StepLog.Result.OK);
        }

        /** Ends it where nothing said that it went well; writes nothing for one that has ended. */
        @Override
        public void close() {
            logEnded();
        }

        private void logEnded() {
            end(
                    canceled || Thread.currentThread().isInterrupted()
                            ? StepLog.Result.CANCELED
                            : StepLog.Result.FAILED);
        }

        private void end(final StepLog.Result result) {
            request.ended(result);
            whole.ended(result);
        }
    }

    /** Who judges from a start's steps how far it is. */
    public interface Judge {

        /**
         * Says that a step began or ended.
         *
         * @param step The step.
         */
        void step(StartStep step);

        /**
         * Says which repositories the start fetches next.
         *
         * @param names Their names, each once and in order.
         */
        void reading(java.util.List<String> names);

        /**
         * Says how many of them are done.
         *
         * @param done How many are done.
         * @param of How many there are.
         * @param last The one that ended last, or {@code null} for the first count.
         */
        void counted(int done, int of, @Nullable Fetched last);

        /**
         * Returns the part of the start that is done.
         *
         * @return From 0 to 1, never less than before.
         */
        double share();

        /**
         * Returns how long the start probably still takes.
         *
         * @return Whole seconds, or {@code null} where nothing was measured.
         */
        @Nullable Long secondsLeft();

        /**
         * Returns how long what comes after the step or the repository under way takes.
         *
         * @return Whole seconds, 0 where nothing was measured.
         */
        long laterSeconds();
    }
}
