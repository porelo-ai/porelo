package org.fuin.porelo.core.process;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * The step log of this process: one line when a step begins and one when it ends, with how long it
 * took, for finding where time goes, and one line when something of a task changed.
 *
 * <p>A line holds the task's name and fixed words, and nothing else a person or a program wrote.
 * Only a program's own entry point installs one that writes; until then nothing is written, so a
 * test leaves the journal of whoever runs it alone.
 */
public final class StepLog {

    /** What a step is called. Never made from a value: a line may be read by others. */
    public enum Name {
        /** The whole start, from its request until its task is up. */
        START_TASK,
        /** What a start does before the first of its other steps. */
        START_REQUEST,
        /** Adds one repository to a new checkout. */
        START_CHECKOUT,
        /** Reads the project and its source. */
        START_SOURCE,
        /** Checks the machine, the egress and the upstream. */
        START_CHECKS,
        /** Opens the vault and the task's credentials. */
        START_CREDENTIALS,
        /** Brings the gate's mirror up to its upstream. */
        START_WORKSPACE,
        /** Joins the conversation the start names. */
        START_CONVERSATION,
        /** Prepares and builds the task's image. */
        START_IMAGE,
        /** Within the image: all a start does in its step before the image is asked for. */
        IMAGE_PREPARE,
        /** Within the image: takes the base image, loading what is missing. */
        IMAGE_BASE,
        /** Within the image: adds the packages and settings every task needs. */
        IMAGE_PACKAGES,
        /** Within the image: adds what the agent brings. */
        IMAGE_AGENT,
        /** Within the image: runs what the project or its ecosystem adapter names. */
        IMAGE_PROJECT,
        /** Within the image: labels and writes it. */
        IMAGE_END,
        /** Within the image: what belongs to no part that is known. */
        IMAGE_OTHER,
        /** Creates and starts the container. */
        START_CONTAINER,
        /** Places the tool settings and the agent's files in the container. */
        START_FILES,
        /** Starts the task's gate, credential proxy and helpers. */
        START_HELPERS,
        /** Runs the agent. */
        START_AGENT,
        /** Waits for a person's answer to a question. */
        WAIT_QUESTION,
        /** Waits for a person to type a passphrase. */
        WAIT_PASSPHRASE,
        /** Waits for a person to type a token, a key or another secret. */
        WAIT_SECRET,
        /** Waits for a person to allow or deny a blocked connection. */
        WAIT_CLEARANCE,
        /** Waits for a person to sign in at a service or with an agent. */
        WAIT_SIGN_IN,
        /** Waits for a certificate from a person's own computer. */
        WAIT_CERTIFICATE,
        /** Reads the project and weighs the machine's memory and host, before a start. */
        CHECK_MACHINE,
        /** Settles the agent, its provider and the credentials, before a start. */
        CHECK_CREDENTIALS,
        /** Asks the repository's host and upstream, before a start. */
        CHECK_UPSTREAM,
        /** Asks one repository for its branches, before a start. */
        CHECK_SOURCE_BRANCHES,
        /** Asks one repository whether it holds the commit kept for it, before a start. */
        CHECK_SOURCE_HISTORY,
        /** Asks one repository whether it takes a push, before a start. */
        CHECK_SOURCE_PUSH;

        private final String word = name().toLowerCase(Locale.ROOT).replace('_', '-');

        /**
         * Returns the word a line holds.
         *
         * @return Lower-case words joined by hyphens.
         */
        public String word() {
            return word;
        }
    }

    /** How a step ended. */
    public enum Result {
        /** It did what it was for. */
        OK,
        /** It did not. */
        FAILED,
        /** It was called off, or begins again. */
        CANCELED
    }

    /** How much of what a step does came from a cache. */
    public enum Cache {
        /** All of it. */
        ALL,
        /** Some of it. */
        SOME,
        /** Nothing of it. */
        NONE
    }

    /** What of a task an event line tells. */
    public enum Event {
        /** What its agent is doing. */
        AGENT_ACTIVITY,
        /** Whether its agent's screen asks the person. */
        AGENT_QUESTION
    }

    private static final Pattern STATE = Pattern.compile("[a-z]+( [a-z]+)*");

    /** What stands for a task no step can name yet. */
    static final String NO_TASK = "-";

    /** The characters a container's name may have: neither a space nor a line break. */
    private static final Pattern TASK = Pattern.compile("[a-zA-Z0-9][a-zA-Z0-9_.-]*");

    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT)
                    .withZone(ZoneOffset.UTC);

    private static final StepLog NONE = new StepLog("", 0, null, Clock.systemUTC(), () -> 0);

    private static final AtomicReference<StepLog> CURRENT = new AtomicReference<>(NONE);

    private final String prefix;

    private final @Nullable Consumer<String> lines;

    private final Clock clock;

    private final LongSupplier nanos;

    private final AtomicLong number = new AtomicLong();

    /**
     * Creates a step log.
     *
     * @param program The program's name.
     * @param pid Its process id.
     * @param lines Takes each whole line, or {@code null} to write none.
     * @param clock What time it is.
     * @param nanos A clock that never goes back, in nanoseconds.
     */
    StepLog(
            final String program,
            final long pid,
            final @Nullable Consumer<String> lines,
            final Clock clock,
            final LongSupplier nanos) {
        this.prefix = " " + program + "[" + pid + "] ";
        this.lines = lines;
        this.clock = clock;
        this.nanos = nanos;
    }

    /**
     * Creates the step log of this process.
     *
     * @param program The program's name, as its lines say it.
     * @param lines Takes each whole line.
     * @return The log.
     */
    public static StepLog of(final String program, final Consumer<String> lines) {
        return new StepLog(
                program,
                ProcessHandle.current().pid(),
                Objects.requireNonNull(lines, "lines"),
                Clock.systemUTC(),
                System::nanoTime);
    }

    /**
     * Returns the step log in use.
     *
     * @return One that writes nothing unless the program's entry point installed its own.
     */
    public static StepLog current() {
        return Objects.requireNonNull(CURRENT.get(), "never set to null");
    }

    /**
     * Puts a step log in place, as a program does at its start and a test does around itself.
     *
     * @param log The log.
     * @return Puts the earlier one back when it is closed.
     */
    public static Installed install(final StepLog log) {
        final StepLog before =
                Objects.requireNonNull(
                        CURRENT.getAndSet(Objects.requireNonNull(log, "log")), "never set to null");
        return () -> CURRENT.set(before);
    }

    /** A step log in place, until it is closed. */
    @FunctionalInterface
    public interface Installed extends AutoCloseable {

        /** Puts the earlier step log back. */
        @Override
        void close();
    }

    /**
     * Writes that a step begins.
     *
     * @param name The step.
     * @param task Names the task as {@code task status --json} does, asked again for each line: a
     *     start can learn or change its task's name on the way.
     * @return The step, to be ended.
     */
    public Step started(final Name name, final Supplier<@Nullable String> task) {
        final long step = number.incrementAndGet();
        write(step, name, task, "start");
        // Taken after the line is written, so what writing it costs is not the step's.
        return new Step(name, task, step, nanos.getAsLong());
    }

    /**
     * Writes that something of a task changed.
     *
     * @param event What.
     * @param task The task's name as {@code task status --json} says it.
     * @param state What it is now: lower-case words.
     */
    public void changed(final Event event, final String task, final String state) {
        if (!STATE.matcher(state).matches()) {
            throw new IllegalArgumentException("not a state's words");
        }
        final Consumer<String> to = lines;
        if (to != null) {
            to.accept(
                    TIME.format(clock.instant())
                            + prefix
                            + "event="
                            + event.name().toLowerCase(Locale.ROOT).replace('_', '-')
                            + " task="
                            + named(() -> task)
                            + " "
                            + state);
        }
    }

    /** A read has one summary, written to the same destination as the other steps. */
    void read(final ReadTimings.Summary summary) {
        if (!summary.command().matches("[a-z0-9][a-z0-9-]*( [a-z0-9][a-z0-9-]*)*")) {
            throw new IllegalArgumentException("not a fixed command name");
        }
        final Consumer<String> to = lines;
        if (to != null) {
            to.accept(
                    TIME.format(clock.instant())
                            + prefix
                            + "read="
                            + number.incrementAndGet()
                            + " "
                            + summary.fields());
        }
    }

    /** A step that has begun. */
    public final class Step {

        private final Name name;

        private final Supplier<@Nullable String> task;

        private final long number;

        private final long since;

        private final AtomicBoolean ended = new AtomicBoolean();

        private Step(
                final Name name,
                final Supplier<@Nullable String> task,
                final long number,
                final long since) {
            this.name = name;
            this.task = task;
            this.number = number;
            this.since = since;
        }

        /**
         * Writes that the step ended; a second end writes nothing.
         *
         * @param result How.
         */
        public void ended(final Result result) {
            ended(result, null);
        }

        /**
         * Writes that the step ended and what came from a cache; a second end writes nothing.
         *
         * @param result How.
         * @param cache How much came from a cache, or {@code null} to say nothing of it.
         */
        public void ended(final Result result, final @Nullable Cache cache) {
            if (!ended.compareAndSet(false, true)) {
                return;
            }
            final long took = Duration.ofNanos(nanos.getAsLong() - since).toMillis();
            write(
                    number,
                    name,
                    task,
                    "end result="
                            + result.name().toLowerCase(Locale.ROOT)
                            + (cache == null
                                    ? ""
                                    : " cache=" + cache.name().toLowerCase(Locale.ROOT))
                            + " ms="
                            + took);
        }
    }

    private void write(
            final long step,
            final Name name,
            final Supplier<@Nullable String> task,
            final String what) {
        final Consumer<String> to = lines;
        if (to == null) {
            return;
        }
        final Instant now = clock.instant();
        to.accept(
                TIME.format(now)
                        + prefix
                        + "step="
                        + step
                        + " task="
                        + named(task)
                        + " "
                        + name.word()
                        + " "
                        + what);
    }

    /** The task's name where it is one word of a container's name, so no value can forge a line. */
    private static String named(final Supplier<@Nullable String> task) {
        final String name;
        try {
            name = task.get();
        } catch (final RuntimeException ex) {
            // A name that cannot be told ends no step.
            return NO_TASK;
        }
        return name != null && TASK.matcher(name).matches() ? name : NO_TASK;
    }
}
