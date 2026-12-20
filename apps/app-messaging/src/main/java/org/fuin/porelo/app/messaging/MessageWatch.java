package org.fuin.porelo.app.messaging;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.BackgroundPass;
import org.fuin.porelo.app.kernel.TaskIdentity;
import org.fuin.porelo.app.mailbox.FilterDirectory;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.mailbox.TransportDirectory;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.ProjectInventory;
import org.fuin.porelo.app.model.ProjectSummary;
import org.fuin.porelo.app.model.TrustMark;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.core.project.Mail;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.jspecify.annotations.Nullable;

/**
 * Moves every mailbox on this machine along, on a schedule.
 *
 * <p><strong>Why a timer at all.</strong> The daemon binds no network interface, in this
 * arrangement as in every other, so nothing can be pushed to it: a message arrives because this
 * goes and looks. Until it existed, a message waited in an outbox until a person ran {@code porelo
 * talk pass}, which is fine for a demonstration and not for two agents holding a conversation.
 *
 * <p><strong>Every mailbox, not every running task.</strong> A mailbox outlives its container, so a
 * task that is stopped still has messages delivered into it - and finds them when it comes back.
 * That is the whole reason the mailbox is not in the runtime directory.
 *
 * <p><strong>And a timer is not the only thing that starts a pass.</strong> Where both halves of a
 * conversation are on one machine - which is the ordinary case for somebody running several agents
 * on their laptop - waiting up to a minute for an answer that is already lying in a directory is a
 * delay with no cause. So the mailboxes are also watched, and a message that lands is noticed at
 * once. The timer stays, because a watch can miss things and a transport that fetches from
 * elsewhere still has to be gone and asked.
 *
 * <p><strong>One mailbox's failure is not another's.</strong> A project file that has been deleted,
 * a filter that will not start, a transport whose destination is gone: each stops that mailbox's
 * pass and no other, and the next tick tries again.
 */
public final class MessageWatch implements AutoCloseable {
    private final MailboxWatcher mailboxWatcher;
    private final WatchPeers watchPeers;

    /** How often to look, when nothing says otherwise. */
    public static final Duration DEFAULT_INTERVAL = Duration.ofSeconds(60);

    /** Seconds between passes. {@code 0} turns the passes off entirely. */
    public static final String INTERVAL_VARIABLE = "PORELO_MESSAGE_SECONDS";

    private final Parts parts;

    private final Duration interval;

    private volatile boolean running = true;

    // One pass at a time. The timer and the watch would otherwise walk the same mailbox at once,
    // and two passes moving the same file is a race that ends with a message in neither place.
    private final Object passing = new Object();

    /**
     * Whether a move waits for its turn at {@link MailboxWatcher#moving()}. A move asked meanwhile
     * is merged into it: that one starts after it was asked, so it moves what the second would
     * have, and a second move behind it found nothing left.
     */
    private final java.util.concurrent.atomic.AtomicBoolean waitingToMove =
            new java.util.concurrent.atomic.AtomicBoolean();

    /**
     * Returns a watch made of the given parts, with no review assembly. Package-private, so main
     * code of another module cannot hand it a stand-in vault, cache or reader.
     *
     * @param parts The parts, fakes in a test.
     * @param interval How often to look.
     * @return The watch.
     */
    static MessageWatch of(final Parts parts, final Duration interval) {
        return new MessageWatch(parts, interval, IDLE, UNWIRED, MessagePass.UNTOLD, null);
    }

    /** Creates a command's watch. */
    public MessageWatch(final PoreloContext context, final Duration interval) {
        this(Parts.of(context), interval, IDLE, UNWIRED, MessagePass.UNTOLD, null);
    }

    /** Creates a watch with the assembly's review reply handler. */
    public MessageWatch(
            final PoreloContext context, final Duration interval, final ReviewReplies replies) {
        this(context, interval, replies, MessagePass.UNTOLD);
    }

    /** Creates a watch with the assembly's review handlers. */
    public MessageWatch(
            final PoreloContext context,
            final Duration interval,
            final ReviewReplies replies,
            final ReviewerComments comments) {
        this(Parts.of(context), interval, IDLE, replies, comments, null);
    }

    /** Creates the daemon's watch with its one set of feature needs. */
    public MessageWatch(
            final PoreloContext context,
            final Duration interval,
            final ReviewReplies replies,
            final ReviewerComments comments,
            final org.fuin.porelo.core.feature.FeatureNeeds needs) {
        this(Parts.of(context), interval, IDLE, replies, comments, new FeatureUse(needs));
    }

    /** Creates a watch with an explicit rest between non-waiting polls. */
    public MessageWatch(final PoreloContext context, final Duration interval, final Duration rest) {
        this(Parts.of(context), interval, rest, UNWIRED, MessagePass.UNTOLD, null);
    }

    private MessageWatch(
            final Parts parts,
            final Duration interval,
            final Duration rest,
            final ReviewReplies replies,
            final ReviewerComments comments,
            final @Nullable FeatureUse features) {
        this.parts = java.util.Objects.requireNonNull(parts, "parts");
        this.interval = interval;
        this.rest = rest;
        this.replies = java.util.Objects.requireNonNull(replies, "replies");
        this.comments = java.util.Objects.requireNonNull(comments, "comments");
        this.features = features;
        this.watchPeers = new WatchPeers(parts);
        this.mailboxWatcher = new MailboxWatcher(parts, interval, this);
    }

    /** Announces both newly delivered messages and files through the task's existing wake path. */
    @FunctionalInterface
    public interface Wake {
        /** Announces what arrived, using the verified project when it is known. */
        void announce(Mailbox mailbox, String container, @Nullable String project);
    }

    /** Reads settings with the placed project's current admission checks. */
    @FunctionalInterface
    public interface Settings {
        /** Returns the transport's settings, refusing an unreadable placed project. */
        java.util.Map<String, Object> of(Project project, String scheme)
                throws org.fuin.porelo.app.model.ProjectMembers.Withheld;
    }

    /** The readers and actions shared by the watch, its peers and its mailbox watcher. */
    public record Parts(
            java.util.function.Supplier<org.fuin.porelo.app.kernel.PoreloPaths> paths,
            org.fuin.porelo.core.process.CommandRunner runner,
            java.util.function.Supplier<org.fuin.porelo.wire.LimitFactors> limits,
            java.util.function.Supplier<TransportLifecycle.Parts> lifecycle,
            java.util.function.Supplier<TransportConversations.Parts> conversations,
            java.util.function.BooleanSupplier vaultOpen,
            org.fuin.porelo.app.base.VaultEntries cache,
            java.util.function.Supplier<List<ProjectSummary>> projects,
            java.util.function.Supplier<org.fuin.porelo.app.messaging.ProjectNames.Read> labels,
            java.util.function.Supplier<List<org.fuin.porelo.runtime.ContainerSummary>> tasks,
            java.util.function.Supplier<List<org.fuin.porelo.runtime.ContainerSummary>> candidates,
            TransportLifecycle.Recipients recipients,
            java.util.function.Supplier<TaskReservations> reservations,
            java.util.function.BiFunction<Project, @Nullable Chat, Moderation> moderation,
            java.util.function.BiFunction<String, @Nullable Project, MessageSigners> signers,
            java.util.function.BiFunction<String, @Nullable String, MessageSigners> nobody,
            java.util.function.Function<
                            org.fuin.porelo.runtime.ContainerSummary,
                            org.fuin.porelo.app.taskstate.TaskIdentities.Result>
                    identities,
            java.util.function.BiFunction<Project, Chat, java.util.Map<String, String>> members,
            java.util.function.Predicate<String> reading,
            java.util.function.Supplier<String> vaultWait,
            Wake wake,
            java.util.function.Supplier<java.util.Optional<java.util.Set<String>>> forgeTokens,
            Settings settings,
            java.util.function.Supplier<ProjectReader> projectReader) {

        /** Requires every reader and action at the composition boundary. */
        public Parts {
            java.util.Objects.requireNonNull(paths, "paths");
            java.util.Objects.requireNonNull(runner, "runner");
            java.util.Objects.requireNonNull(limits, "limits");
            java.util.Objects.requireNonNull(lifecycle, "lifecycle");
            java.util.Objects.requireNonNull(conversations, "conversations");
            java.util.Objects.requireNonNull(vaultOpen, "vaultOpen");
            java.util.Objects.requireNonNull(cache, "cache");
            java.util.Objects.requireNonNull(projects, "projects");
            java.util.Objects.requireNonNull(labels, "labels");
            java.util.Objects.requireNonNull(tasks, "tasks");
            java.util.Objects.requireNonNull(candidates, "candidates");
            java.util.Objects.requireNonNull(recipients, "recipients");
            java.util.Objects.requireNonNull(reservations, "reservations");
            java.util.Objects.requireNonNull(moderation, "moderation");
            java.util.Objects.requireNonNull(signers, "signers");
            java.util.Objects.requireNonNull(nobody, "nobody");
            java.util.Objects.requireNonNull(identities, "identities");
            java.util.Objects.requireNonNull(members, "members");
            java.util.Objects.requireNonNull(reading, "reading");
            java.util.Objects.requireNonNull(vaultWait, "vaultWait");
            java.util.Objects.requireNonNull(wake, "wake");
            java.util.Objects.requireNonNull(forgeTokens, "forgeTokens");
            java.util.Objects.requireNonNull(settings, "settings");
            java.util.Objects.requireNonNull(projectReader, "projectReader");
        }

        /**
         * Reads the machine's dependencies, every transport reader sharing the context's cache of
         * decrypted entries.
         */
        public static Parts of(final PoreloContext context) {
            return new Parts(
                    context::paths,
                    context.runner(),
                    context::limits,
                    () -> TransportLifecycle.Parts.of(context),
                    () -> TransportConversations.Parts.of(context),
                    () ->
                            new org.fuin.porelo.vault.VaultFile(context.paths().vault().vaultFile())
                                            .exists()
                                    && context.opener().isPresent(),
                    context.vaultEntries(),
                    () -> new ProjectInventory(context).projects(),
                    () -> org.fuin.porelo.app.messaging.ProjectNames.read(context),
                    () -> context.containers().poreloTasks(),
                    () -> context.containers().taskCandidates(),
                    (container, project) -> TaskRecipients.lookup(context, container, project),
                    () -> new TaskReservations(context),
                    (project, chat) -> Moderation.of(context, project, chat),
                    (container, project) -> MessageSigners.of(context, container, project),
                    (container, owner) -> MessageSigners.believingNobody(context, container, owner),
                    task -> new org.fuin.porelo.app.taskstate.TaskIdentities(context).read(task),
                    (project, chat) -> Conversations.members(context, project, chat),
                    container -> ReadingTasks.readsAnothersWork(context, container),
                    () -> Conversations.vaultWait(context),
                    (mailbox, container, project) -> {
                        final AgentWake wake = new AgentWake(context);
                        wake.announce(mailbox, container, project);
                        wake.announceFiles(container);
                    },
                    () -> new org.fuin.porelo.app.model.TaskSecrets(context).withForgeToken(),
                    (project, scheme) -> TaskChats.settings(context, project, scheme),
                    context::projectReader);
        }

        /** Supplies the current vault state while retaining the same readers and cache. */
        Parts withVaultOpen(final java.util.function.BooleanSupplier open) {
            return new Parts(
                    paths,
                    runner,
                    limits,
                    lifecycle,
                    conversations,
                    open,
                    cache,
                    projects,
                    labels,
                    tasks,
                    candidates,
                    recipients,
                    reservations,
                    moderation,
                    signers,
                    nobody,
                    identities,
                    members,
                    reading,
                    vaultWait,
                    wake,
                    forgeTokens,
                    settings,
                    projectReader);
        }
    }

    /**
     * A watch made without the review's parts refuses every reply in words the task can read; only
     * the daemon's and a pass by hand move replies, and both are given the parts.
     */
    private static final ReviewReplies UNWIRED =
            (task, thread, text) -> java.util.Optional.of("review replies are not taken here");

    private final ReviewReplies replies;

    private final ReviewerComments comments;

    private final @Nullable FeatureUse features;

    /** The feature each conversation's settings named at the last pass that could ask. */
    private final java.util.Map<String, String> conversationFeatures =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** How long a loop on a transport rests when the transport did not wait. */
    private final Duration rest;

    /** Whether the last pass found the conversations waiting for the vault. */
    private volatile boolean waitedForTheVault;

    /** Whether the vault was open at the last look; shut until the first. */
    private volatile boolean wasOpen;

    /** What the log says, once while the vault is shut, about the messages that wait for it. */
    static final String VAULT_WAIT =
            "messages wait for the Vault-Passphrase; 'porelo vault unlock' sends them";

    /** Whether the log said, since the vault last shut, that messages wait for it. */
    private volatile boolean saidShut;

    /**
     * Tells whether the vault opened since the last look - the first look after the daemon started
     * counts when it is open then. A message written while it was shut waited for the first timed
     * pass, a minute after the start.
     *
     * @return {@code true} once for each time it opened.
     */
    boolean opened() {
        final boolean open = parts.vaultOpen().getAsBoolean();
        if (!open) {
            // Shut: what the conversations held of it goes now, not at their next read.
            parts.cache().drop();
        }
        final boolean now = open && !wasOpen;
        wasOpen = open;
        return now;
    }

    /** How often a pass's wait looks whether the vault opened for messages that wait for it. */
    static final Duration VAULT_LOOK = Duration.ofSeconds(2);

    /** Notes that a pass found the conversations waiting for the vault. */
    void waitedForTheVault() {
        waitedForTheVault = true;
    }

    /**
     * Passes now when the last pass waited for the vault and it is open: left to the next pass,
     * messages waited up to a minute after it was opened.
     *
     * @param pass What a pass is.
     * @return Whether it passed.
     */
    boolean afterTheVault(final Runnable pass) {
        if (!waitedForTheVault || !parts.vaultOpen().getAsBoolean()) {
            return false;
        }
        waitedForTheVault = false;
        pass.run();
        return true;
    }

    /**
     * Returns how often to look on this machine.
     *
     * <p>Switchable off, because a machine whose tasks exchange no messages should not be walking
     * its mailboxes every minute, and because an operator is entitled to refuse a background
     * activity they did not ask for.
     *
     * @param environment Reads an environment variable.
     * @return The interval, or {@link Duration#ZERO} when it is turned off.
     */
    public static Duration interval(final UnaryOperator<String> environment) {
        final String said = environment.apply(INTERVAL_VARIABLE);
        if (said == null || said.isBlank()) {
            return DEFAULT_INTERVAL;
        }
        try {
            return Duration.ofSeconds(Long.parseLong(said.strip()));
        } catch (final NumberFormatException ex) {
            // A misspelt variable falls back to the default rather than turning messages off
            // silently, which would be found weeks later as "nothing ever arrives".
            return DEFAULT_INTERVAL;
        }
    }

    /**
     * Runs one pass over every mailbox on this machine.
     *
     * <p>What one mailbox cannot do does not stop the rest. Projects and tasks that cannot be read
     * stop the whole pass, which the caller's loop says and tries again.
     *
     * @return How many mailboxes were moved along.
     */
    public int passOnce() {
        synchronized (passing) {
            final List<Path> mailboxes = mailboxes();
            if (mailboxes.isEmpty()) {
                // Its tasks removed, a conversation's poll still asked every five seconds for
                // nobody.
                waiting(TransportDirectory.of(parts.paths().get().messaging()), List.of());
                keepFeatures(mailboxes, List.of());
                return 0;
            }
            final Moving prepared = prepared(mailboxes);
            final long started = System.nanoTime();
            // One read for both steps: what the conversations step found is what the move acts on.
            return watchPeers.readOnce(
                    () -> {
                        // The tasks in each conversation, found once for the conversations and
                        // for what the daemon holds for them.
                        final java.util.Map<String, String> projects =
                                new java.util.LinkedHashMap<>();
                        final List<TransportConversations.Member> members =
                                members(mailboxes, projects, null);
                        say(conversations(prepared.pass(), members, projects));
                        keepFeatures(mailboxes, members);
                        final long conversed = System.nanoTime();
                        synchronized (mailboxWatcher.moving()) {
                            final int moved = move(prepared, mailboxes);
                            timed(
                                    "the timed pass, its conversation step "
                                            + millis(started, conversed)
                                            + " ms",
                                    conversed,
                                    moved);
                            return moved;
                        }
                    });
        }
    }

    /**
     * Moves what waits in every mailbox - filter, send, delivery - and nothing else: no
     * conversation is asked anything. What a written message, a file a long-poll handed in, and the
     * vault opening run.
     *
     * @return How many mailboxes were moved along.
     */
    public int moveOnce() {
        return moveOnce("asked");
    }

    /**
     * Moves what waits, as {@link #moveOnce()}, saying in the journal what started it and how long
     * it took.
     *
     * @param why What started it: a notice, a long-poll's answer, the vault opening.
     * @return How many mailboxes were moved along.
     */
    int moveOnce(final String why) {
        final long asked = System.nanoTime();
        if (!waitingToMove.compareAndSet(false, true)) {
            said("messages  merged " + why + " into the move that waits its turn");
            return 0;
        }
        synchronized (mailboxWatcher.moving()) {
            // Cleared before the mailboxes are looked at: what arrives after this needs a move of
            // its own.
            waitingToMove.set(false);
            final long started = System.nanoTime();
            final List<Path> mailboxes = mailboxes();
            if (mailboxes.isEmpty()) {
                return 0;
            }
            final Moving prepared = prepared(mailboxes);
            final int moved = watchPeers.readOnce(() -> actingThenMove(prepared, mailboxes));
            timed(
                    why
                            + (started - asked > 50_000_000L
                                    ? ", after waiting "
                                            + millis(asked, started)
                                            + " ms for the move before it"
                                    : ""),
                    started,
                    moved);
            return moved;
        }
    }

    /**
     * Returns the journal's line for a conversation's long-poll that answered: one line, so a
     * search for the lines that begin with {@code messages} finds each - the key holds a line break
     * between its scheme and its name.
     */
    static String answered(final String key, final long millis, final int messages) {
        return "messages  "
                + key.replace('\n', ' ')
                + " answered after "
                + millis
                + " ms with "
                + messages
                + " message(s)";
    }

    private static long millis(final long from, final long to) {
        return (to - from) / 1_000_000L;
    }

    /**
     * Says in the daemon's journal how long a move took and what it read: where the seconds of a
     * message go is then measured, not guessed.
     */
    private void timed(final String why, final long started, final int mailboxes) {
        said(
                "messages  moved "
                        + mailboxes
                        + " mailbox(es) in "
                        + millis(started, System.nanoTime())
                        + " ms ("
                        + why
                        + "; "
                        + parts.cache().counted()
                        + ")");
    }

    /** One line in the daemon's journal; a watch a command or a test made says nothing. */
    void said(final String line) {
        if (interval.isZero() || interval.isNegative()) {
            return;
        }
        System.out.println(line);
        System.out.flush();
    }

    /**
     * Returns a pass as the daemon makes one: this machine's filter and transports, and each
     * sending task's mark. A pass by hand is made here too, so the two cannot mark differently.
     *
     * @return The pass.
     */
    public MessagePass pass() {
        final MessagePass pass =
                new MessagePass(
                        parts.runner(),
                        FilterDirectory.messageFilter(parts.paths().get().messaging()),
                        TransportDirectory.of(parts.paths().get().messaging()),
                        parts.limits().get());
        pass.marking(marks());
        pass.replying(replies, this::taskOf);
        pass.commenting(comments);
        pass.reading(container -> parts.reading().test(container));
        return pass;
    }

    /**
     * Returns the task a mailbox belongs to, by what this machine recorded for its container.
     *
     * @param container The mailbox's own name.
     * @return The task as this machine recorded it, or {@code null} when no task of this machine
     *     owns it.
     */
    private @org.jspecify.annotations.Nullable TaskIdentity taskOf(final String container) {
        return parts.recipients().identity(container, watchPeers.projectOf(container));
    }

    /**
     * Returns what this machine marks a sending task as.
     *
     * @return Each sending task's mark.
     */
    TransportSend.Marks marks() {
        // A sending task signs, or its message never reaches a transport; what is left to mark is
        // a project nothing here verified.
        // By what the task's start recorded, as its own row says it, never by the project's source
        // now: a placement made later must not take the mark away, nor a removed one add it.
        return container -> {
            final String project = watchPeers.projectOf(container);
            return project == null
                            || TrustMark.verified(
                                    project, watchPeers.read().commits().get(container))
                    ? ""
                    : TrustMark.UNVERIFIED;
        };
    }

    /** What a pass moves with: its filter and its transports. */
    private record Moving(MessagePass pass) {}

    private Moving prepared(final List<Path> mailboxes) {
        final MessagePass pass = pass();
        // Each pass, every mailbox again: one made after the watch started announced its directory
        // before its outbox existed, so the watch on it failed then and was never tried again - and
        // its agent's answers waited for this timer, a minute. Registering a directory twice is the
        // same watch.
        mailboxWatcher.watch(mailboxes);
        return new Moving(pass);
    }

    /** Lets the pass act in each mailbox's conversation, then moves; within one read. */
    private int actingThenMove(final Moving prepared, final List<Path> mailboxes) {
        final TransportConversations conversations =
                new TransportConversations(
                        parts.conversations().get(), prepared.pass().transports());
        final java.util.Map<String, String> projects = new java.util.LinkedHashMap<>();
        for (final Path mailbox : mailboxes) {
            final String project = watchPeers.projectOf(mailbox.getFileName().toString());
            if (project != null) {
                projects.put(mailbox.getFileName().toString(), project);
            }
        }
        prepared.pass()
                .acting(
                        (transport, container) ->
                                acting(
                                        conversations,
                                        transport,
                                        projects.get(container),
                                        container));
        return move(prepared, mailboxes);
    }

    private int move(final Moving prepared, final List<Path> mailboxes) {
        return watchPeers.readOnce(() -> moveEach(prepared, mailboxes));
    }

    private int moveEach(final Moving prepared, final List<Path> mailboxes) {
        int moved = 0;
        for (final Path mailbox : mailboxes) {
            try {
                final String container = mailbox.getFileName().toString();
                // A mailbox whose project is gone has no peers to send to, so nothing it decides is
                // read; its own name keeps it from reading another project's holds.
                final Mail reachable = watchPeers.peersOf(container);
                // Whom it can reach changes as its project's tasks come and go; the guide beside it
                // does not.
                MailboxGuide.write(
                        new Mailbox(mailbox),
                        reachable,
                        watchPeers.self(container, watchPeers.projectOf(container)));
                final MessageSigners keys = watchPeers.keysOf(container);
                final MessagePass.Report report =
                        prepared.pass()
                                .run(
                                        new Mailbox(mailbox),
                                        reachable,
                                        keys::own,
                                        keys,
                                        watchPeers.moderationOf(container));
                woken(container, new Mailbox(mailbox), report);
                InboxPlants.note(new Mailbox(mailbox));
                moved++;
            } catch (final IOException | RuntimeException ex) {
                continue;
            }
        }
        sayWhileShut(mailboxes);
        return moved;
    }

    /**
     * Says that messages wait for the Vault-Passphrase, once for each time the vault went shut with
     * a message left in a mailbox; the next saying needs the vault to open first.
     */
    private void sayWhileShut(final List<Path> mailboxes) {
        if (parts.vaultOpen().getAsBoolean()) {
            saidShut = false;
            return;
        }
        if (saidShut) {
            return;
        }
        for (final Path mailbox : mailboxes) {
            try {
                if (MessageIntake.waiting(new Mailbox(mailbox)) > 0) {
                    saidShut = true;
                    System.err.println("porelod: " + VAULT_WAIT);
                    return;
                }
            } catch (final IOException | RuntimeException ex) {
                continue;
            }
        }
    }

    /**
     * Starts the passes, on a thread of its own.
     *
     * <p>The first pass waits one interval: a daemon that came up and immediately ran every filter
     * on the machine would make starting it expensive, and nothing is waiting for a message that
     * early.
     */
    public void start() {
        mailboxWatcher.start();
    }

    /**
     * Starts noticing, on a thread of its own.
     *
     * <p>What is watched is the two directories a message appears in without anybody being told:
     * the agent's outbox, and the inbound directory a local transport delivers into. The mail root
     * is watched too, so a mailbox made after this started is picked up rather than being the one
     * that stays slow.
     *
     * @return {@code true} when the machine can watch directories at all. A machine that cannot
     *     still has the timer, which is why this reports rather than throws.
     */
    public boolean startNotices() {
        return mailboxWatcher.startNotices();
    }

    /**
     * Tells whether the notice thread still runs.
     *
     * @return {@code true} while it does.
     */
    boolean noticing() {
        return mailboxWatcher.noticing();
    }

    /**
     * Replaces what the notice loop does for a mailbox that appeared.
     *
     * @param action Called with the new mailbox's directory.
     */
    void onNewMailbox(final java.util.function.Consumer<Path> action) {
        mailboxWatcher.onNewMailbox(action);
    }

    /**
     * Returns the directories the kernel would not watch, and why.
     *
     * @return By directory, the reason.
     */
    java.util.Map<Path, String> unwatched() {
        return mailboxWatcher.unwatched();
    }

    @Override
    public void close() {
        running = false;
        mailboxWatcher.close();
    }

    /**
     * Returns how long closing waits for a running pass.
     *
     * @return The file watch's closing wait, including the services factor.
     */
    Duration closing() {
        return mailboxWatcher.closing();
    }

    /**
     * Returns the name of the project a task's container belongs to, or {@code null}.
     *
     * @param container The container.
     * @return Its project's name.
     */
    /**
     * Runs every project's conversation once, so what arrived there is in each task's inbound
     * before that task's pass delivers, and lets the pass send as each task.
     *
     * @param pass The pass that follows.
     * @param mailboxes The mailboxes it moves along.
     * @return What the conversations could not do.
     */
    List<String> conversations(final MessagePass pass, final List<Path> mailboxes) {
        return conversations(pass, mailboxes, null);
    }

    /**
     * Runs the conversations as {@link #conversations(MessagePass, List)} does, for the mailboxes
     * of one project that was named, never one derived again from a container's name.
     *
     * @param pass The pass that follows.
     * @param mailboxes The mailboxes it moves along, each of a task of {@code given}.
     * @param given Their project, or {@code null} to take each one's from its container.
     * @return What the conversations could not do.
     */
    List<String> conversations(
            final MessagePass pass, final List<Path> mailboxes, final @Nullable Project given) {
        final java.util.Map<String, String> projects = new java.util.LinkedHashMap<>();
        return conversations(pass, members(mailboxes, projects, given), projects);
    }

    /** Runs the conversations for the tasks found in them, each with its project. */
    private List<String> conversations(
            final MessagePass pass,
            final List<TransportConversations.Member> members,
            final java.util.Map<String, String> projects) {
        final TransportConversations conversations =
                new TransportConversations(parts.conversations().get(), pass.transports());
        waiting(pass.transports(), members);
        final List<String> failures = new ArrayList<>(conversations.pass(members).failures());
        // Said, once while it lasts: a locked vault stopped every conversation without a word.
        final String waits = members.isEmpty() ? "" : parts.vaultWait().get();
        if (!waits.isEmpty()) {
            failures.add("messages wait: " + waits);
            waitedForTheVault();
        }
        pass.acting(
                (transport, container) ->
                        acting(conversations, transport, projects.get(container), container));
        return failures;
    }

    /** What a task sends with, or {@code null} for one that takes part in no conversation. */
    private TransportSend.@Nullable Acting acting(
            final TransportConversations conversations,
            final String transport,
            final @Nullable String project,
            final String container)
            throws java.io.IOException {
        final Chat chat = project == null ? null : watchPeers.chatOf(project, container);
        return chat == null ? null : conversations.acting(transport, chat, container);
    }

    /**
     * Returns the tasks on this machine that take part in a conversation, with their projects.
     *
     * @param mailboxes The mailboxes a pass moves.
     * @param projects Filled with each of those tasks' project.
     * @return Each task once per conversation it takes part in.
     */
    private List<TransportConversations.Member> members(
            final List<Path> mailboxes,
            final java.util.Map<String, String> projects,
            final @Nullable Project given) {
        final List<TransportConversations.Member> members = new ArrayList<>();
        final java.util.Set<String> named = new java.util.HashSet<>();
        for (final Path mailbox : mailboxes) {
            final String container = mailbox.getFileName().toString();
            final String project = watchPeers.projectOf(container);
            if (given != null && !given.name().equals(project)) {
                continue;
            }
            if (given != null) {
                named.add(container);
            }
            if (project != null) {
                projects.put(container, project);
            }
        }
        // Every task of those projects on this machine takes part, not only the ones this pass
        // moves: what arrives in a conversation is for whichever task it names. A pass for one task
        // handed out to that task alone, so a message for its peer named nobody here and was
        // deleted - lost after the transport had delivered it.
        final java.util.Set<Path> taking = new java.util.LinkedHashSet<>(mailboxes);
        final Path all = parts.paths().get().messaging().mailbox("porelo-x-x").getParent();
        if (all != null && Files.isDirectory(all)) {
            try (java.util.stream.Stream<Path> found = Files.list(all)) {
                found.filter(Files::isDirectory)
                        .filter(
                                each ->
                                        projects.containsValue(
                                                watchPeers.projectOf(
                                                        each.getFileName().toString())))
                        .forEach(taking::add);
            } catch (final java.io.IOException ex) {
                // The ones asked for still take part.
            }
        }
        for (final Path mailbox : taking) {
            final String container = mailbox.getFileName().toString();
            final Project own = given != null && named.contains(container) ? given : null;
            final String project = watchPeers.projectOf(container);
            if (project == null || parts.reading().test(container)) {
                // A task that reads another task's work is in no conversation, whatever its
                // mailbox: never enrolled, it is no member a pass acts for.
                continue;
            }
            final Mail peers =
                    own != null
                            ? watchPeers.withSiblings(own, container)
                            : watchPeers.peersOf(container);
            final Chat chat = watchPeers.chatOf(project, container);
            if (chat == null) {
                // Started without a conversation: nothing is polled for it.
                continue;
            }
            for (final String scheme : peers.conversations()) {
                members.add(
                        new TransportConversations.Member(
                                container, new Mailbox(mailbox), chat, scheme));
            }
        }
        return members;
    }

    /**
     * Says what a conversation could not do, once per sentence: a transport that is misconfigured
     * stays so until somebody fixes it, and saying it every minute buries everything else.
     *
     * @param failures What went wrong this pass.
     */
    /** Each conversation's tasks as the last pass found them, for its waiting poll. */
    private final java.util.Map<String, List<TransportConversations.Member>> conversing =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** The direct chats whose loops are kept, by {@link TransportConversations#key}. */
    private final java.util.Set<String> waitable =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * Returns the direct chats a loop may wait on: those of a running task with an account. An
     * exited task that was never removed kept a thread that woke every few seconds, for as long as
     * the daemon ran; what is said to it waits for the timed pass, which delivers to it stopped.
     *
     * @param transports Where the adapters are.
     * @param members The tasks in a conversation.
     * @return Their keys, each a transport and a task.
     */
    private java.util.Set<String> reachable(
            final TransportDirectory transports,
            final List<TransportConversations.Member> members) {
        final java.util.Set<String> up = new java.util.HashSet<>();
        if (!members.isEmpty()) {
            try {
                parts.tasks().get().stream()
                        .filter(org.fuin.porelo.runtime.ContainerSummary::running)
                        .forEach(task -> up.add(task.name()));
            } catch (final RuntimeException ex) {
                // Nothing said which tasks run: no loop waits, and the timed pass asks for them.
                up.clear();
            }
        }
        final java.util.Set<String> keys = new java.util.HashSet<>();
        for (final TransportConversations.Member member : members) {
            if (up.contains(member.container()) && hasAccount(transports, member)) {
                keys.add(TransportConversations.key(member.scheme(), member.container()));
            }
        }
        return keys;
    }

    /** Whether the runtime says a task's container runs; when it cannot say, it is taken to. */
    private boolean runs(final String container) {
        try {
            return parts.tasks().get().stream()
                    .anyMatch(task -> task.name().equals(container) && task.running());
        } catch (final RuntimeException ex) {
            return true;
        }
    }

    /**
     * Tells whether a task can be asked with an account of its own here now: none in the vault, or
     * the vault shut, and its wait came back at once with nothing.
     */
    private boolean hasAccount(
            final TransportDirectory transports, final TransportConversations.Member member) {
        return !TransportLifecycle.of(parts.lifecycle().get(), transports)
                .secrets(member.scheme(), "task/" + member.container())
                .isEmpty();
    }

    /**
     * Keeps a poll waiting on the server for each conversation whose transport can wait, so a
     * person's word reaches the task in seconds rather than at the next minute's pass (walk 10,
     * 2026-10-04).
     */
    private void waiting(
            final TransportDirectory transports,
            final List<TransportConversations.Member> members) {
        if (interval.isZero() || interval.isNegative()) {
            // A pass by hand, never a daemon: nothing keeps a loop running after it.
            return;
        }
        final java.util.Set<String> reachable = reachable(transports, members);
        final java.util.Map<String, List<TransportConversations.Member>> groups =
                waitingGroups(members, reachable);
        waitingDirect(transports, members, reachable);
        waitingConversations(transports, groups);
    }

    private java.util.Map<String, List<TransportConversations.Member>> waitingGroups(
            final List<TransportConversations.Member> members,
            final java.util.Set<String> reachable) {
        waitable.retainAll(reachable);
        waitable.addAll(reachable);
        // Every task of a conversation is handed what its poll brings, a stopped one too; the poll
        // waits only while one of them runs and can be asked with an account.
        final java.util.Map<String, List<TransportConversations.Member>> groups =
                new java.util.LinkedHashMap<>();
        members.forEach(
                member ->
                        groups.computeIfAbsent(
                                        TransportConversations.key(member.scheme(), member.chat()),
                                        key -> new ArrayList<>())
                                .add(member));
        groups.values()
                .removeIf(
                        group ->
                                group.stream()
                                        .noneMatch(
                                                member ->
                                                        reachable.contains(
                                                                TransportConversations.key(
                                                                        member.scheme(),
                                                                        member.container()))));
        conversing.keySet().retainAll(groups.keySet());
        conversing.putAll(groups);

        return groups;
    }

    private void waitingDirect(
            final TransportDirectory transports,
            final List<TransportConversations.Member> members,
            final java.util.Set<String> reachable) {
        // And each task's direct chats, in a loop of its own, so no other poll of its account runs
        // beside it.
        for (final TransportConversations.Member member : members) {
            final Path adapter = transports.find(member.scheme());
            final String key = TransportConversations.key(member.scheme(), member.container());
            if (adapter == null || !reachable.contains(key)) {
                continue;
            }
            final TransportDescription described =
                    TransportDescription.of(parts.runner(), adapter, parts.limits().get());
            if (!described.takes(TransportConversations.WAITS)
                    || !described.takes(TransportConversations.DIRECT)
                    || !TransportConversations.WAITING.add(key)) {
                continue;
            }
            BackgroundPass.start(
                    "porelo-direct-" + member.container(),
                    () -> {
                        try {
                            while (running
                                    && waitable.contains(key)
                                    && hasAccount(transports, member)) {
                                final long asked = System.nanoTime();
                                final TransportConversations conversations =
                                        new TransportConversations(
                                                parts.conversations().get(), transports);
                                final TransportConversations.Outcome got =
                                        conversations.waitDirect(member);
                                if (!got.failures().isEmpty() && !runs(member.container())) {
                                    // Its task stopped while the poll waited, and the account's
                                    // token went with the stop: the refusal says nothing of the
                                    // transport. The timed pass delivers to the stopped task.
                                    break;
                                }
                                say(got.failures());
                                if (!got.handed().isEmpty() && running) {
                                    // Delivered now, then marked read: no conversation step stands
                                    // in between.
                                    System.out.println(
                                            "messages  "
                                                    + member.container()
                                                    + "'s direct chat answered after "
                                                    + millis(asked, System.nanoTime())
                                                    + " ms with "
                                                    + got.handed().size()
                                                    + " message(s)");
                                    moveOnce("a direct chat's answer");
                                    say(conversations.confirm(List.of(member)));
                                }
                                Thread.sleep(
                                        pause(
                                                        got,
                                                        Duration.ofNanos(System.nanoTime() - asked),
                                                        rested())
                                                .toMillis());
                            }
                        } catch (final InterruptedException ex) {
                            Thread.currentThread().interrupt();
                        } finally {
                            TransportConversations.WAITING.remove(key);
                        }
                    });
        }
    }

    private void waitingConversations(
            final TransportDirectory transports,
            final java.util.Map<String, List<TransportConversations.Member>> groups) {
        groups.forEach(
                (key, group) -> {
                    final Path adapter = transports.find(group.getFirst().scheme());
                    if (adapter == null
                            || !TransportDescription.of(
                                            parts.runner(), adapter, parts.limits().get())
                                    .takes(TransportConversations.WAITS)
                            || !TransportConversations.WAITING.add(key)) {
                        return;
                    }
                    BackgroundPass.start(
                            "porelo-conversation-"
                                    + group.getFirst().project()
                                    + "-"
                                    + group.getFirst().chat().name(),
                            () -> {
                                try {
                                    while (running) {
                                        final List<TransportConversations.Member> now =
                                                conversing.get(key);
                                        if (now == null || now.isEmpty()) {
                                            return;
                                        }
                                        final long asked = System.nanoTime();
                                        final TransportConversations conversations =
                                                new TransportConversations(
                                                        parts.conversations().get(), transports);
                                        final TransportConversations.Outcome got =
                                                conversations.waitOnce(now);
                                        say(got.failures());
                                        if (!got.handed().isEmpty() && running) {
                                            System.out.println(
                                                    answered(
                                                            key,
                                                            millis(asked, System.nanoTime()),
                                                            got.handed().size()));
                                            moveOnce("a conversation's answer");
                                            say(conversations.confirm(now));
                                        }
                                        Thread.sleep(
                                                pause(
                                                                got,
                                                                Duration.ofNanos(
                                                                        System.nanoTime() - asked),
                                                                rest)
                                                        .toMillis());
                                    }
                                } catch (final InterruptedException ex) {
                                    Thread.currentThread().interrupt();
                                } finally {
                                    TransportConversations.WAITING.remove(key);
                                }
                            });
                });
    }

    /** How long a loop that waits on a transport rests when the transport did not wait. */
    public static final Duration IDLE = Duration.ofSeconds(5);

    /**
     * Returns how long a loop on a transport rests when its transport did not wait.
     *
     * @return The rest it was made with times the retries factor.
     */
    Duration rested() {
        return parts.limits().get().retryPause(rest);
    }

    /** Shorter than this, a wait that brought nothing did not wait. */
    static final Duration WAITED = Duration.ofSeconds(2);

    /**
     * Returns how long a loop rests before it waits on its transport again: not at all after
     * something came or after a wait that waited, {@code rest} after a failure or a wait that came
     * back at once with nothing. Without a vault entry for an account, or with the vault shut, a
     * wait returns at once, and two such loops turned two cores for hours.
     *
     * @param got What the wait brought.
     * @param took How long it took.
     * @param rest The rest after a failure or a wait that did not wait; {@link #IDLE} in the
     *     daemon.
     * @return The rest.
     */
    static Duration pause(
            final TransportConversations.Outcome got, final Duration took, final Duration rest) {
        if (!got.failures().isEmpty()) {
            return rest;
        }
        return got.handed().isEmpty() && took.compareTo(WAITED) < 0 ? rest : Duration.ZERO;
    }

    private void say(final List<String> failures) {
        for (final String failure : failures) {
            if (reported.add(failure)) {
                System.err.println("porelod: " + failure);
            }
        }
        reported.retainAll(failures);
    }

    private final java.util.Set<String> reported =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * Wakes a task's agent at rest when what this pass gave it names it: {@code @agentname}, or a
     * direct chat. Once a pass, however many arrived; never for the room's other talk, which it
     * reads when it next looks.
     */
    private void woken(
            final String container, final Mailbox mailbox, final MessagePass.Report report) {
        parts.wake().announce(mailbox, container, watchPeers.projectOf(container));
    }

    /**
     * Returns how a task's messages are watched: by its project's file, and held by a person.
     *
     * @param container The task.
     * @return Its project's moderation; for a mailbox whose project or its file is gone, one where
     *     every peer waits for a person, under the project's name or else the task's own.
     */
    Moderation moderationOf(final String container) {
        return watchPeers.moderationOf(container);
    }

    /**
     * Returns a task's own key and whom it believes what arrives from: the task keys its project's
     * certifiers certified.
     *
     * @param container The task.
     * @return Its keys; for a mailbox whose project, or its file, cannot be read, keys that believe
     *     nobody: the certifier of a task without a project is no certifier of a named one.
     */
    public MessageSigners keysOf(final String container) {
        return watchPeers.keysOf(container);
    }

    /**
     * Returns the names a task is reached by in a message's {@code metadata.to}, as a message is
     * handed out to it and as it is woken for one.
     *
     * @param container The task.
     * @param project Its project; {@code null} when none is known.
     * @return Its short task name, room display names and container name.
     * @throws IOException The task's reservation cannot be read.
     */
    public MailboxGuide.Self self(final String container, final @Nullable String project)
            throws IOException {
        return watchPeers.self(container, project);
    }

    Mail peersOf(final String container) {
        return watchPeers.peersOf(container);
    }

    java.util.Optional<MessageRelease.ProjectPeers> projectPeersOf(final String container) {
        // One read of the projects and the runtime's labels for both, so the owner named and the
        // peers listed are the same project's.
        return watchPeers.readOnce(
                () -> java.util.Optional.ofNullable(watchPeers.projectPeersOf(container)));
    }

    /**
     * Returns the project's written peers with its own other tasks added.
     *
     * <p><strong>Nobody writes these down.</strong> A project is a unit of work over one or more
     * repositories and a task works on exactly one of them, so coordination between repositories
     * happens between tasks - and a peer list somebody has to maintain for tasks this machine
     * starts and stops by itself would be wrong most of the time. The tasks of one project are
     * peers because they are tasks of one project.
     *
     * <p><strong>A written peer of the same name wins.</strong> That is how an exception stays
     * possible and stays explicit: naming a task in {@code mail.peers} sends to what the file says
     * rather than to the task next door.
     *
     * <p><strong>Vouched, because this machine wrote them.</strong> Both mailboxes belong to this
     * installation and this Unix user; a message between them was checked where it was written.
     *
     * @param project The project both tasks belong to.
     * @param container The task asking, which is never its own peer.
     * @return The peers this task may address.
     */
    public Mail withSiblings(final Project project, final String container) {
        return watchPeers.withSiblings(project, container);
    }

    /** Holds the installation's features for what runs now, outside a timed pass. */
    void keepFeaturesNow() {
        if (features == null) {
            return;
        }
        synchronized (passing) {
            final List<Path> mailboxes = mailboxes();
            watchPeers.readOnce(
                    () -> {
                        keepFeatures(
                                mailboxes,
                                mailboxes.isEmpty()
                                        ? List.of()
                                        : members(
                                                mailboxes, new java.util.LinkedHashMap<>(), null));
                        return Boolean.TRUE;
                    });
        }
    }

    /**
     * Holds the installation's features for what this pass found, through the daemon's needs; a
     * watch without them holds nothing. What cannot be read now leaves what is held as it is.
     *
     * @param mailboxes The mailboxes the pass moves, whose messages the filter screens.
     * @param members The tasks in each conversation the pass polls.
     */
    private void keepFeatures(
            final List<Path> mailboxes, final List<TransportConversations.Member> members) {
        final FeatureUse use = features;
        if (use == null) {
            return;
        }
        final java.util.Set<String> running = new java.util.HashSet<>();
        try {
            final List<org.fuin.porelo.runtime.ContainerSummary> listed = watchPeers.tasks();
            (listed != null ? listed : parts.tasks().get())
                    .stream()
                            .filter(org.fuin.porelo.runtime.ContainerSummary::running)
                            .forEach(task -> running.add(task.name()));
        } catch (final RuntimeException ex) {
            // Nothing said which tasks run: what is held stays held until a pass can say.
            return;
        }
        final java.util.Set<String> screened = new java.util.HashSet<>();
        mailboxes.forEach(mailbox -> screened.add(mailbox.getFileName().toString()));
        final java.util.Map<String, String> conversations = new java.util.LinkedHashMap<>();
        final TransportLifecycle lifecycle =
                TransportLifecycle.of(
                        parts.lifecycle().get(),
                        TransportDirectory.of(parts.paths().get().messaging()));
        // Each conversation's transport asked once a pass, however many of its tasks run and
        // whether it names a feature or not.
        final java.util.Set<String> asked = new java.util.HashSet<>();
        for (final TransportConversations.Member member : members) {
            final String key = TransportConversations.key(member.scheme(), member.chat());
            if (!asked.add(key)) {
                continue;
            }
            final String feature = conversationFeature(lifecycle, member, key);
            if (feature != null) {
                conversations.put(key, feature);
            }
        }
        conversationFeatures.keySet().retainAll(conversations.keySet());
        try {
            use.keep(running, screened, parts.forgeTokens().get(), conversations);
        } catch (final RuntimeException ex) {
            said("the installation's features could not be held: " + ex.getMessage());
        }
    }

    /**
     * The feature a conversation's transport names in its settings answer, or {@code null} for
     * none; when it cannot be asked now, the one it named at the last pass that could.
     */
    private @Nullable String conversationFeature(
            final TransportLifecycle lifecycle,
            final TransportConversations.Member member,
            final String key) {
        try {
            final Project project = projectNamed(member.project());
            if (project == null) {
                return conversationFeatures.get(key);
            }
            final TransportSettingsCheck.SettingsCheck said =
                    lifecycle.settings(
                            member.scheme(), parts.settings().of(project, member.scheme()));
            final String feature = said == null ? null : said.feature();
            if (feature == null) {
                conversationFeatures.remove(key);
            } else {
                conversationFeatures.put(key, feature);
            }
            return feature;
        } catch (final TransportLifecycle.Refused
                | org.fuin.porelo.app.model.ProjectMembers.Withheld
                | RuntimeException ex) {
            return conversationFeatures.get(key);
        }
    }

    /** A project of this machine by its name, or {@code null} when its file cannot be read. */
    private @Nullable Project projectNamed(final String name) {
        for (final ProjectSummary summary : watchPeers.projects()) {
            if (summary.file() != null && summary.name().equals(name)) {
                return GateSupport.project(parts.projectReader().get(), Path.of(summary.file()));
            }
        }
        return null;
    }

    List<Path> mailboxes() {
        final Path root = parts.paths().get().messaging().mailboxes();
        if (!Files.isDirectory(root)) {
            return List.of();
        }
        final TaskReservations claims = parts.reservations().get();
        try (Stream<Path> entries = Files.list(root)) {
            final List<Path> found =
                    new ArrayList<>(
                            entries.filter(Files::isDirectory)
                                    // What a removal could not delete is a leftover, no task's: a
                                    // pass writing into it raced the delete and piled up files.
                                    .filter(
                                            mailbox ->
                                                    !claims.removed(
                                                            mailbox.getFileName().toString()))
                                    .toList());
            found.sort(Comparator.comparing(path -> path.getFileName().toString()));
            return found;
        } catch (final IOException ex) {
            return List.of();
        }
    }

    MailboxWatcher mailboxWatcher() {
        return mailboxWatcher;
    }

    boolean running() {
        return running;
    }

    void startConversations() {
        waiting(
                TransportDirectory.of(parts.paths().get().messaging()),
                members(mailboxes(), new java.util.LinkedHashMap<>(), null));
    }
}
