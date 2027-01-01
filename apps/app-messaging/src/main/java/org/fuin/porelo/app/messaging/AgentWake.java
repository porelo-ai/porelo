package org.fuin.porelo.app.messaging;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.agent.api.AgentDefinition;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.mailbox.TransportDirectory;
import org.fuin.porelo.app.model.HandIns;
import org.fuin.porelo.app.model.Rest;
import org.fuin.porelo.app.taskstate.TaskGuide;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.wire.Directories;

/**
 * Wakes an agent at rest at its prompt when a message for it arrived: one fixed line, handed over
 * by the agent's own command, or typed into its terminal where it declares none.
 *
 * <p>A person writes in the project's conversation and nothing else (2026-10-04), so an agent
 * waiting at its prompt has to learn that a message for it is there. Typed only where its agent
 * declares what its screen shows at rest and shows it now, and never where a question to a person
 * is open: the line and its Enter would answer it (2026-10-04). The line is Porelo's own and the
 * same every time; what was written reaches the agent only as the file the host put into its inbox.
 */
public final class AgentWake {

    /** What is typed. */
    public static final String LINE =
            "A message for you waits in "
                    + Mailbox.MOUNT
                    + "/inbox/new - read it and answer"
                    + " as "
                    + Mailbox.GUIDE
                    + " says.";

    private final PoreloContext context;

    /** How long between two looks at the screen: before typing, and after it. */
    static final java.time.Duration LOOK = Rest.LOOK;

    private final java.time.Duration look;

    private final Terminal terminal;

    /**
     * What the wake does with a task's terminal: read its screen, type a line with Enter, press
     * Enter alone.
     */
    public interface Terminal {

        /**
         * Reads the screen.
         *
         * @param container The task.
         * @return What it shows.
         */
        org.fuin.porelo.runtime.container.Screen screen(String container);

        /**
         * Types a line, then Enter.
         *
         * @param container The task.
         * @param line The line.
         * @return Whether it reached the session.
         */
        boolean type(String container, String line);

        /**
         * Presses Enter alone.
         *
         * @param container The task.
         * @return Whether it reached the session.
         */
        boolean enter(String container);
    }

    /**
     * Constructor.
     *
     * @param context The machine.
     */
    public AgentWake(final PoreloContext context) {
        this(
                context,
                LOOK,
                new Terminal() {
                    @Override
                    public org.fuin.porelo.runtime.container.Screen screen(final String container) {
                        return context.sessions().screen(container, 20, false);
                    }

                    @Override
                    public boolean type(final String container, final String line) {
                        return context.sessions().type(container, line);
                    }

                    @Override
                    public boolean enter(final String container) {
                        return context.sessions().enter(container);
                    }
                });
    }

    /**
     * Constructor.
     *
     * @param context The machine.
     * @param look How long between two looks at the screen, before the polling factor.
     * @param terminal What reads and types into a task's terminal.
     */
    public AgentWake(
            final PoreloContext context, final java.time.Duration look, final Terminal terminal) {
        this.context = context;
        this.look = look;
        this.terminal = terminal;
    }

    /**
     * Says whether a message in a task's inbox is for that task's agent to act on: it names the
     * task, or is a note Porelo wrote to it. Every other message there is the room's conversation,
     * read when the agent next looks.
     *
     * @param message The message, in the inbox.
     * @param container The task.
     * @param task Its verified logical name.
     * @param answers Where the host keeps its own copy of each filter answer it delivered.
     * @return {@code true} when it names it.
     */
    public static boolean namesIt(
            final Path message,
            final String container,
            final @org.jspecify.annotations.Nullable String task,
            final Path answers) {
        final byte[] bytes;
        try {
            // The task writes its inbox: what is read there is a regular file of a message's size.
            bytes = MessageIntake.taskWritten(message);
        } catch (final IOException ex) {
            return false;
        }
        return namesIt(
                message,
                bytes,
                container,
                task,
                answers,
                TaskRecipients.displays(task, container, Map.of()));
    }

    private static boolean namesIt(
            final Path message,
            final byte @org.jspecify.annotations.Nullable [] bytes,
            final String container,
            final @org.jspecify.annotations.Nullable String task,
            final Path answers,
            final List<String> displays) {
        try {
            if (bytes == null
                    || !(Json.parse(new String(bytes, StandardCharsets.UTF_8))
                            instanceof Map<?, ?> document)) {
                return false;
            }
            // A filter answer whose message id the detectors flagged may carry no metadata at all.
            final Map<?, ?> metadata =
                    document.get("metadata") instanceof Map<?, ?> given ? given : Map.of();
            // Only a host note in a person's role, or a person writing to everybody in the room:
            // a task cannot write a person's role, so its message marked so wakes nobody it does
            // not name.
            final boolean person = MessageSay.ROLE.equals(document.get("role"));
            if (person && PersonsWords.VIA_HOST.equals(metadata.get("via"))) {
                return true;
            }
            if ((metadata.get("inReplyToMessageId") != null || decided(document))
                    && delivered(message, bytes, answers)) {
                // The filter's answer to the agent's own message: worth waking for only when it
                // refused it or would have, never for a receipt. Known by its decision too, because
                // an id the detectors flagged is not repeated in the answer. Only the host's own
                // delivery counts: a task writes its message's shape itself, so a peer's message
                // shaped like a refusal is the room's talk and wakes only the task it names.
                return refused(document);
            }
            if (person
                    && Boolean.TRUE.equals(metadata.get(PersonsWords.ALL))
                    && PersonsWords.VIA_ROOM.equals(metadata.get("via"))) {
                // A person's line to all agents wakes every task. Only a person's: a task cannot
                // write a person's role, so it cannot wake them all.
                return true;
            }
            final Object to = metadata.get("to");
            final List<?> named =
                    to instanceof List<?> list ? list : to == null ? List.of() : List.of(to);
            if (person && named.isEmpty() && PersonsWords.VIA_ROOM.equals(metadata.get("via"))) {
                // A person asking the room without naming anybody asks every task in it (the
                // operator, walk 10: "Wer ist da?" and nobody answered). A task's word to nobody
                // stays the room's talk.
                return true;
            }
            // Only a name in words counts, and never the empty one a task of no known project has.
            return named.stream()
                    .filter(String.class::isInstance)
                    .map(String.class::cast)
                    .anyMatch(name -> TaskRecipients.names(container, task, displays, name));
        } catch (final IOException | RuntimeException ex) {
            return false;
        }
    }

    private static byte @org.jspecify.annotations.Nullable [] pinnedRead(
            final Mailbox mailbox, final Path message) {
        try {
            return mailbox.readDelivered(message, MessageIntake.MAX_BYTES);
        } catch (final IOException ex) {
            return null;
        }
    }

    /**
     * Says whether the host delivered this message as a filter answer: it keeps a copy of every
     * answer it moves into a task's inbox, under the task's record, where the task cannot write.
     */
    private static boolean delivered(final Path message, final byte[] bytes, final Path answers)
            throws IOException {
        final Path copy = answers.resolve(message.getFileName().toString());
        return Files.isRegularFile(copy, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                && Files.size(copy) == bytes.length
                && java.util.Arrays.equals(Files.readAllBytes(copy), bytes);
    }

    private static boolean decided(final Map<?, ?> document) {
        return document.get("parts") instanceof List<?> parts
                && parts.stream()
                        .anyMatch(
                                part ->
                                        part instanceof Map<?, ?> each
                                                && each.get("data") instanceof Map<?, ?> data
                                                && data.get("decision") != null);
    }

    private static boolean refused(final Map<?, ?> document) {
        return FilterAnswer.of(document).stream()
                .anyMatch(
                        each ->
                                switch (each) {
                                    case FilterAnswer.Judged(var said) ->
                                            "rejected".equalsIgnoreCase(said.decision())
                                                    || Boolean.TRUE.equals(said.wouldReject());
                                    case FilterAnswer.Unprocessable _ -> true;
                                    // It may be a refusal, and its agent would wait for good.
                                    case FilterAnswer.Unreadable _ -> true;
                                    case FilterAnswer.Own _ -> false;
                                });
    }

    /** Beside a mailbox's record: messages its agent was told are there, one file name per line. */
    static final String ANNOUNCED = "wake-announced";

    /**
     * Tells a task's agent at rest about every message in its inbox that names it and it was not
     * told about yet.
     *
     * <p><strong>Tried at every pass until it lands or the message is read</strong> (2026-10-04): a
     * word that arrived while the agent worked found it busy, the one try was spent, and it went to
     * rest with mail it was never told of. Each message is announced once; one line covers all that
     * wait.
     *
     * @param mailbox The task's mailbox.
     * @param container The task.
     * @param project Its project's name, or {@code null} when it is not known: then only a host
     *     note counts.
     * @return Whether the line was typed.
     */
    public boolean announce(
            final Mailbox mailbox,
            final String container,
            final @org.jspecify.annotations.Nullable String project) {
        return announce(mailbox, container, project, () -> wake(container));
    }

    /**
     * Tells an agent about what waits, waking it the given way.
     *
     * @param mailbox The task's mailbox.
     * @param container The task.
     * @param project Its project's name, or {@code null}.
     * @param waking What wakes it, and says whether it did.
     * @return Whether it was woken.
     */
    public boolean announce(
            final Mailbox mailbox,
            final String container,
            final @org.jspecify.annotations.Nullable String project,
            final java.util.function.BooleanSupplier waking) {
        try {
            // One at a time per task, across the daemon's passes and a person's 'talk tell' in
            // another process: two paths that found the same message at the same moment of rest
            // typed it twice, and the second Enter broke into the turn the first had started
            // (2026-10-04).
            mailbox.ensure(mailbox.record());
            return FileLocks.holdingInside(
                    mailbox.record().resolve(".wake.lock"),
                    () -> announceHeld(mailbox, container, project, waking));
        } catch (final IOException | RuntimeException ex) {
            return false;
        }
    }

    /**
     * After a line was typed, how long nothing more is typed into the task, whatever its screen
     * still shows.
     */
    static final java.time.Duration QUIET = java.time.Duration.ofSeconds(10);

    /** Beside a mailbox's record: when its agent was last woken. */
    public static final String LAST = "wake-last";

    private boolean announceHeld(
            final Mailbox mailbox,
            final String container,
            final @org.jspecify.annotations.Nullable String project,
            final java.util.function.BooleanSupplier waking) {
        try {
            if (quiet(mailbox.record())) {
                return false;
            }
            final java.util.Set<String> told = new java.util.HashSet<>();
            final Path record = mailbox.record().resolve(ANNOUNCED);
            if (Files.isRegularFile(record)) {
                told.addAll(Files.readAllLines(record, StandardCharsets.UTF_8));
            }
            final List<String> waiting = new java.util.ArrayList<>();
            final String knownProject = project == null ? "" : project;
            final List<String> displays =
                    new TransportLifecycle(
                                    context, TransportDirectory.of(context.paths().messaging()))
                            .displayNames(
                                    knownProject,
                                    project == null
                                            ? null
                                            : TaskChats.of(context, project, container),
                                    container);
            if (Files.isDirectory(mailbox.inboxNew())) {
                try (java.util.stream.Stream<Path> listed = Files.list(mailbox.inboxNew())) {
                    listed.filter(path -> path.getFileName().toString().endsWith(".json"))
                            .filter(path -> !told.contains(path.getFileName().toString()))
                            .filter(
                                    path ->
                                            namesIt(
                                                    path,
                                                    // Anything in the container can write here;
                                                    // only what Porelo delivered wakes it.
                                                    pinnedRead(mailbox, path),
                                                    container,
                                                    TaskRecipients.task(
                                                            context, container, knownProject),
                                                    MessageLookup.answers(mailbox),
                                                    displays))
                            .forEach(path -> waiting.add(path.getFileName().toString()));
                }
            }
            if (waiting.isEmpty() || !waking.getAsBoolean()) {
                return false;
            }
            Files.writeString(
                    record,
                    String.join("\n", waiting) + "\n",
                    StandardCharsets.UTF_8,
                    java.nio.file.StandardOpenOption.CREATE,
                    java.nio.file.StandardOpenOption.APPEND);
            woke(mailbox.record());
            return true;
        } catch (final IOException | RuntimeException ex) {
            return false;
        }
    }

    /**
     * Returns whether a line was typed within {@link #QUIET}: the screen still reads "at rest" for
     * a moment after it, until the agent starts its turn, and what arrives then is announced at a
     * later pass, never typed into the turn.
     */
    private static boolean quiet(final Path records) throws IOException {
        final Path last = records.resolve(LAST);
        return Files.isRegularFile(last)
                && Files.getLastModifiedTime(last)
                        .toInstant()
                        .isAfter(java.time.Instant.now().minus(QUIET));
    }

    private static void woke(final Path records) throws IOException {
        Files.writeString(
                records.resolve(LAST), java.time.Instant.now() + "\n", StandardCharsets.UTF_8);
    }

    /** What is typed when files arrived, before their names. */
    public static final String FILES =
            "arrived in " + org.fuin.porelo.runtime.Containerfile.HAND_IN_FILES + ": ";

    /** How many names one line gives; the rest are counted. */
    static final int NAMED = 5;

    /**
     * Beside the wake's record: the files in /porelo/files its agent was told of, a name and its
     * sha256 per line.
     */
    static final String FILES_ANNOUNCED = "wake-files";

    /**
     * Returns the line typed for files that arrived. A fetched one is counted and never named: its
     * name comes from outside, and what is typed is a turn the agent acts on.
     *
     * @param names The names in {@code /porelo/files} of those a person or Porelo handed in, in the
     *     order they arrived.
     * @param fetched How many the task's own porelo-mcp fetched.
     * @return One line.
     */
    public static String filesLine(final List<String> names, final int fetched) {
        final String counted = fetched + (fetched == 1 ? " fetched file" : " fetched files");
        final String read = "read " + TaskGuide.GUIDE + " if you do not know what ";
        if (names.isEmpty()) {
            return counted + " " + FILES + read + (fetched == 1 ? "it is for." : "they are for.");
        }
        final String named =
                String.join(", ", names.subList(0, Math.min(NAMED, names.size())))
                        + (names.size() > NAMED ? " and " + (names.size() - NAMED) + " more" : "");
        return (names.size() + fetched == 1 ? "A file " : "Files ")
                + FILES
                + named
                + (fetched == 0 ? "" : " and " + counted)
                + " - "
                + read
                + (fetched == 0 ? "it is for." : "they are for.");
    }

    /**
     * Tells a task's agent at rest about every file in {@code /porelo/files} it was not told about
     * yet: handed in by a person, or a build's verdict and its logs, a file replaced by one of
     * other content as a new one.
     *
     * <p>Tried at every pass, as a message is, until it lands; under the same lock and the same
     * quiet as a message's line, so the two never break into each other's turn.
     *
     * @param container The task.
     * @return Whether the line was typed.
     */
    public boolean announceFiles(final String container) {
        return announceFiles(container, line -> wake(container, line));
    }

    /**
     * Tells an agent about files that arrived, waking it the given way.
     *
     * @param container The task.
     * @param waking Types a line, and says whether it did.
     * @return Whether it was woken.
     */
    public boolean announceFiles(
            final String container, final java.util.function.Predicate<String> waking) {
        try {
            final Mailbox mailbox = new Mailbox(context.paths().messaging().mailbox(container));
            // The mailbox's record where there is one, so the lock and the quiet are the message's
            // too.
            final Path records =
                    mailbox.exists()
                            ? mailbox.record()
                            : context.paths().tasks().taskRecord(container);
            if (records.equals(mailbox.record())) {
                // Never the mailbox again, if its task was removed meanwhile.
                mailbox.ensure(records);
            } else if (!Files.isDirectory(records, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                    && !Files.isDirectory(context.paths().tasks().containerState(container))) {
                // Its removal took its records: a late wake for a removed task makes none again,
                // and has nobody to wake.
                return false;
            } else {
                Directories.create(records);
            }
            return FileLocks.holdingInside(
                    records.resolve(".wake.lock"),
                    () -> {
                        try {
                            if (quiet(records)) {
                                return false;
                            }
                            final Path record = records.resolve(FILES_ANNOUNCED);
                            final java.util.Set<String> told =
                                    new java.util.HashSet<>(
                                            Files.isRegularFile(record)
                                                    ? Files.readAllLines(
                                                            record, StandardCharsets.UTF_8)
                                                    : List.of());
                            final List<HandIns.HandedFile> arrived =
                                    HandIns.of(context).summary(container).files().stream()
                                            .filter(
                                                    file ->
                                                            !told.contains(
                                                                    file.name()
                                                                            + " "
                                                                            + file.sha256()))
                                            .toList();
                            final List<String> named =
                                    arrived.stream()
                                            .filter(file -> file.from() == null)
                                            .map(HandIns.HandedFile::name)
                                            .toList();
                            if (arrived.isEmpty()
                                    || !waking.test(
                                            filesLine(named, arrived.size() - named.size()))) {
                                return false;
                            }
                            Files.writeString(
                                    record,
                                    String.join(
                                                    "\n",
                                                    arrived.stream()
                                                            .map(
                                                                    file ->
                                                                            file.name()
                                                                                    + " "
                                                                                    + file.sha256())
                                                            .toList())
                                            + "\n",
                                    StandardCharsets.UTF_8,
                                    java.nio.file.StandardOpenOption.CREATE,
                                    java.nio.file.StandardOpenOption.APPEND);
                            woke(records);
                            return true;
                        } catch (final IOException | RuntimeException ex) {
                            return false;
                        }
                    });
        } catch (final IOException | RuntimeException ex) {
            return false;
        }
    }

    /**
     * Wakes a task's own agent, as its task's record names it, when it is at rest.
     *
     * <p>Never fails: an agent not woken finds the message in its inbox when it next looks.
     *
     * @param container The task.
     * @return Whether the line was typed.
     */
    public boolean wake(final String container) {
        return wake(container, LINE);
    }

    /**
     * Wakes a task's own agent with a line of Porelo's when it is at rest.
     *
     * @param container The task.
     * @param line What is typed.
     * @return Whether it was typed.
     */
    boolean wake(final String container, final String line) {
        try {
            final org.fuin.porelo.wire.TaskProfile profile =
                    org.fuin.porelo.wire.TaskProfile.readFrom(
                            context.paths().tasks().containerState(container));
            final String agent = profile == null ? null : profile.agent();
            if (agent == null) {
                return false;
            }
            try (org.fuin.porelo.agent.api.InstalledAgents agents = context.agents()) {
                return agents.find(agent)
                        .map(found -> wake(container, found.definition(), line))
                        .orElse(false);
            }
        } catch (final RuntimeException ex) {
            return false;
        }
    }

    /**
     * Types the line into a task's terminal when its agent is at rest there.
     *
     * @param container The task.
     * @param definition Its agent.
     * @return Whether it was typed.
     */
    public boolean wake(final String container, final AgentDefinition definition) {
        return wake(container, definition, LINE);
    }

    /**
     * Hands a line to a task's agent when it is at rest and no question to a person is open: by the
     * agent's own command, so that nothing of it reaches the input a person may be writing in, and
     * typed into its terminal only where the agent declares none.
     *
     * @param container The task.
     * @param definition Its agent.
     * @param line What is typed.
     * @return Whether it was typed.
     */
    boolean wake(final String container, final AgentDefinition definition, final String line) {
        // Both, or never: an agent whose screen does not tell a question it put from its rest would
        // take the line and its Enter as the answer to a question nobody can see is open. A waiting
        // declaration that only says where a run's last message is declares no screen.
        if (!Rest.readable(definition)) {
            return false;
        }
        final List<String> handing = definition.wakeCommandFor(line);
        // Rest that holds over two looks: an agent's work line comes and goes between its tool
        // calls, and one look that fell into such a gap typed into a turn that was still running.
        if (!rests(container, definition) || !pause() || !rests(container, definition)) {
            return false;
        }
        // Last, since it may end while the two looks wait.
        if (certificateEnded(container)) {
            return false;
        }
        if (handing != null) {
            return handed(container, handing);
        }
        final Path stuck = context.paths().tasks().containerState(container).resolve(STUCK);
        // A line of ours that stood in the box last time is there still: Enter alone, never the
        // line a second time.
        final boolean standing = Files.isRegularFile(stuck);
        if (!(standing ? terminal.enter(container) : terminal.type(container, line))) {
            return false;
        }
        // An agent that took the line works, and its screen says so. One that still rests left the
        // line standing in its input box: it took the Enter while it drew something.
        if (!pause() || !rests(container, definition)) {
            return taken(stuck);
        }
        System.out.println(
                "wake      "
                        + container
                        + ": pressed Enter again - the line stood in the input box");
        System.out.flush();
        terminal.enter(container);
        if (!pause() || !rests(container, definition)) {
            return taken(stuck);
        }
        try {
            Directories.create(stuck.getParent());
            Files.writeString(stuck, java.time.Instant.now() + "\n", StandardCharsets.UTF_8);
        } catch (final IOException ex) {
            // Next time the line is typed again rather than only submitted: worse, not wrong.
        }
        System.out.println(
                "wake      "
                        + container
                        + ": the line still stands in the input box - not delivered");
        System.out.flush();
        return false;
    }

    /**
     * Beside a task's state: a line of Porelo's that stood in the agent's input box when it was
     * last woken.
     */
    static final String STUCK = "wake-stuck";

    private static boolean taken(final Path stuck) {
        try {
            Files.deleteIfExists(stuck);
        } catch (final IOException ex) {
            // A stale mark only makes the next wake press Enter alone, which an empty box ignores.
        }
        return true;
    }

    /**
     * Whether the task's certificate ended: its gate would refuse what the woken agent makes. The
     * line is handed over at the first pass after the task is certified anew.
     */
    private boolean certificateEnded(final String container) {
        final String ended =
                new org.fuin.porelo.app.model.TaskState(context).certificateEnd(container);
        if (ended == null) {
            return false;
        }
        final String why =
                "its certificate ended at "
                        + ended
                        + "; certify it anew with 'porelo task certify "
                        + container
                        + "'";
        if (said(context.paths().tasks().containerState(container).resolve(REFUSED), why)) {
            System.out.println("wake      " + container + ": not woken - " + why);
            System.out.flush();
        }
        return true;
    }

    /** How long an agent's own command may take to hand a line over. */
    static final java.time.Duration HANDING = java.time.Duration.ofSeconds(10);

    /** Beside a task's state: why it was last not handed a line, so that it is said once. */
    static final String REFUSED = "wake-refused";

    /**
     * Hands a line over by the agent's own command. Never typed when that fails: the agent said how
     * it takes a line, and a later pass tries again.
     */
    private boolean handed(final String container, final List<String> command) {
        final Path refused = context.paths().tasks().containerState(container).resolve(REFUSED);
        String failed;
        try {
            // Nothing it printed is repeated: it runs beside the agent and can read its tokens.
            final int exit =
                    context.commands()
                            .askAsRun(container, command, context.limits().machines(HANDING))
                            .exitCode();
            if (exit == 0) {
                return taken(refused);
            }
            failed = "ended with exit code " + exit;
        } catch (final org.fuin.porelo.core.process.CommandException ex) {
            failed = "gave no answer";
        }
        if (said(refused, failed)) {
            System.out.println(
                    "wake      "
                            + container
                            + ": the agent's own command to take a line "
                            + failed
                            + " - not delivered, tried again");
            System.out.flush();
        }
        return false;
    }

    /** Notes why no line was handed over; {@code false} when it was the same last time. */
    private static boolean said(final Path refused, final String failed) {
        try {
            if (Files.isRegularFile(refused)
                    && Files.readString(refused, StandardCharsets.UTF_8).equals(failed)) {
                return false;
            }
            Directories.create(refused.getParent());
            Files.writeString(refused, failed, StandardCharsets.UTF_8);
        } catch (final IOException ex) {
            // Then it is said again at the next pass.
        }
        return true;
    }

    /** Whether the agent's screen shows it at rest, with no question to a person open. */
    private boolean rests(final String container, final AgentDefinition definition) {
        final org.fuin.porelo.runtime.container.Screen screen = terminal.screen(container);
        if (!screen.live()) {
            return false;
        }
        return Rest.shows(
                String.join("\n", screen.lines()), definition.waiting(), definition.atRest());
    }

    /**
     * Waits between two looks; {@code false} when interrupted, so nothing is typed into a daemon
     * that is stopping.
     */
    private boolean pause() {
        if (look.isZero()) {
            return true;
        }
        try {
            Thread.sleep(context.limits().polling(look));
            return true;
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
