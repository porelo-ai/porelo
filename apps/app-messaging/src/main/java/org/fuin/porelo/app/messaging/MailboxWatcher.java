package org.fuin.porelo.app.messaging;

import static org.fuin.porelo.app.messaging.MessageWatch.VAULT_LOOK;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.fuin.porelo.app.kernel.BackgroundPass;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.core.process.ProgramLog;
import org.fuin.porelo.wire.Directories;
import org.jspecify.annotations.Nullable;

/** Starts message passes and watches mailbox directories through one shared service. */
final class MailboxWatcher implements AutoCloseable {
    private final MessageWatch.Parts parts;
    private final Duration interval;
    private final MessageWatch passes;

    MailboxWatcher(MessageWatch.Parts parts, Duration interval, MessageWatch passes) {
        this.parts = parts;
        this.interval = interval;
        this.passes = passes;
    }

    /** How long to wait after a change, so a burst of files becomes one pass rather than ten. */
    private static final Duration SETTLE = Duration.ofMillis(250);

    /**
     * How long closing waits for a notice pass that is moving: one pass, with room. Under the
     * services factor, as the long-poll's hold a pass may be in is, so the two keep their ratio.
     */
    private static final Duration CLOSING = Duration.ofSeconds(10);

    private volatile @Nullable Thread noticing;

    /**
     * Held while messages are moved, and only then: a written message, or a file a long-poll handed
     * in, waits for no conversation step, which asks every conversation's transport and took
     * seconds.
     */
    private final Object moving = new Object();

    private java.nio.file.@org.jspecify.annotations.Nullable WatchService watcher;

    /** The directories the kernel would not watch, and why: the timed pass alone reaches them. */
    private final java.util.Map<Path, String> unwatched =
            new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Starts the passes, on a thread of its own.
     *
     * <p>The first pass waits one interval: a daemon that came up and immediately ran every filter
     * on the machine would make starting it expensive, and nothing is waiting for a message that
     * early.
     */
    public void start() {
        if (interval.isZero() || interval.isNegative()) {
            return;
        }
        // Only the daemon's conversations hold what they read of the vault; a command reads it each
        // time.
        parts.cache().hold();
        // The waiting polls at once, without a pass: started by the first pass, which waits an
        // interval on purpose, a person's first word after the daemon came up waited for it too
        // (2026-10-04).
        BackgroundPass.start(
                "porelo-conversations",
                () -> {
                    try {
                        Thread.sleep(SETTLE);
                        if (passes.running()) {
                            passes.startConversations();
                        }
                    } catch (final InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    } catch (final RuntimeException ex) {
                        // The first pass starts them.
                    }
                });
        BackgroundPass.start(
                "porelo-messages",
                () -> {
                    final long look = parts.limits().get().polling(VAULT_LOOK).toMillis();
                    // Apart, so the pass that goes through does not make a look's lasting fault
                    // new.
                    final RoundFaults lookFaults = new RoundFaults();
                    final RoundFaults passFaults = new RoundFaults();
                    try {
                        // Held from the start: the first timed pass is an interval away, and a
                        // removal before it would take out what running tasks use.
                        passes.keepFeaturesNow();
                    } catch (final RuntimeException ex) {
                        passFaults.failed(ex);
                    }
                    while (passes.running()) {
                        // The pass's wait in short steps, each looking whether the vault opened for
                        // what waits for it.
                        final long round = System.nanoTime() + interval.toNanos();
                        boolean passed = false;
                        while (passes.running() && !passed && System.nanoTime() < round) {
                            try {
                                Thread.sleep(
                                        Math.min(
                                                look,
                                                Math.max(
                                                        1,
                                                        (round - System.nanoTime()) / 1_000_000)));
                            } catch (final InterruptedException ex) {
                                Thread.currentThread().interrupt();
                                return;
                            }
                            try {
                                if (passes.running() && passes.opened()) {
                                    // What waited for the vault leaves once it opens, not at the
                                    // first pass a minute on.
                                    passes.moveOnce("the vault open");
                                }
                                passed = passes.running() && passes.afterTheVault(passes::passOnce);
                                lookFaults.cleared();
                            } catch (final RuntimeException ex) {
                                lookFaults.failed(ex);
                            }
                        }
                        if (passes.running() && !passed) {
                            try {
                                passes.passOnce();
                                passFaults.cleared();
                            } catch (final RuntimeException ex) {
                                passFaults.failed(ex);
                            }
                        }
                    }
                });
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
        final Path root = parts.paths().get().messaging().mailboxes();
        if (root == null) {
            return false;
        }
        try {
            // Made here when it is not there yet: on a fresh account it came with the first task,
            // after the daemon's start, and nothing was ever noticed - every message waited for the
            // timed pass.
            Directories.create(root);
            watcher = root.getFileSystem().newWatchService();
            register(root);
            for (final Path mailbox : passes.mailboxes()) {
                watch(mailbox);
            }
        } catch (final IOException | RuntimeException ex) {
            watcher = null;
            notWatched(root, ex);
            return false;
        }
        noticing = BackgroundPass.start("porelo-message-notices", this::notices);
        return true;
    }

    /**
     * Tells whether the notice thread still runs.
     *
     * @return {@code true} while it does.
     */
    boolean noticing() {
        final Thread thread = noticing;
        return thread != null && thread.isAlive();
    }

    private void notices() {
        final java.nio.file.WatchService service = watcher;
        if (service == null) {
            return;
        }
        final RoundFaults faults = new RoundFaults();
        while (passes.running()) {
            final java.nio.file.WatchKey key;
            try {
                key = service.take();
            } catch (final InterruptedException | java.nio.file.ClosedWatchServiceException ex) {
                Thread.currentThread().interrupt();
                return;
            }
            // A new mailbox brings two more directories to watch, and nothing else here would ever
            // look at it again.
            boolean failed = false;
            for (final java.nio.file.WatchEvent<?> event : key.pollEvents()) {
                try {
                    if (key.watchable() instanceof Path directory
                            && event.context() instanceof Path name
                            && Files.isDirectory(directory.resolve(name))) {
                        newMailbox.accept(directory.resolve(name));
                    }
                } catch (final RuntimeException ex) {
                    failed = true;
                    faults.failed(ex);
                }
            }
            key.reset();
            try {
                // Let the rest of a burst arrive: an agent writing five messages should cause one
                // pass, not five, and a file being renamed into place arrives as two events.
                Thread.sleep(SETTLE);
            } catch (final InterruptedException ex) {
                Thread.currentThread().interrupt();
                return;
            }
            if (passes.running()) {
                // Only the moving: a written message leaves now, not after every conversation was
                // asked.
                try {
                    passes.moveOnce("a notice");
                    if (!failed) {
                        faults.cleared();
                    }
                } catch (final RuntimeException ex) {
                    faults.failed(ex);
                }
            }
        }
    }

    /**
     * What one loop says about its failing rounds: the first at once, the same fault again only
     * after a round succeeded in between, so a fault that stays does not fill the journal.
     */
    private static final class RoundFaults {

        private @Nullable String lastSaid;

        /** Says the failure unless the previous round said the same one. */
        void failed(final RuntimeException ex) {
            // Class and first frame, no message: a round runs transports whose messages can hold a
            // destination or part of a message.
            final StackTraceElement[] frames = ex.getStackTrace();
            final String where = frames.length == 0 ? "no frame" : frames[0].toString();
            final String what = ex.getClass().getName() + " at " + where;
            if (what.equals(lastSaid)) {
                return;
            }
            lastSaid = what;
            ProgramLog.failed(
                    "porelod: "
                            + Thread.currentThread().getName()
                            + ": a round failed and the next one goes on: "
                            + what,
                    "a round of a mailbox watcher failed and the next one goes on",
                    ex);
        }

        /** A round went through: the next failure is said again. */
        void cleared() {
            lastSaid = null;
        }
    }

    /**
     * What the notice loop does for a mailbox that appeared; a test replaces it with one that
     * fails.
     */
    private volatile java.util.function.Consumer<Path> newMailbox = this::watch;

    /**
     * Replaces what the notice loop does for a mailbox that appeared.
     *
     * @param action Called with the new mailbox's directory.
     */
    void onNewMailbox(final java.util.function.Consumer<Path> action) {
        newMailbox = action;
    }

    void watch(final Path mailbox) {
        final Mailbox box = new Mailbox(mailbox);
        // And accepted/, where a person's release puts a held message back: it went out only at the
        // next minute's pass (walk 10, 2026-10-04). And person/, where 'porelo talk say' writes a
        // person's message: unwatched, it went only with whatever pass came next, up to the timed
        // one.
        for (final Path directory :
                List.of(box.outboxNew(), box.inbound(), box.accepted(), box.person())) {
            try {
                register(directory);
            } catch (final IOException | RuntimeException ex) {
                // A mailbox that cannot be watched is one the timer still reaches. Refusing to
                // watch anything because one directory is missing would be worse; saying nothing
                // left a person wondering why its messages took a minute, as when the machine's
                // inotify watches run out.
                notWatched(directory, ex);
            }
        }
    }

    void watch(final List<Path> mailboxes) {
        if (watcher != null) {
            mailboxes.forEach(this::watch);
        }
    }

    private void notWatched(final Path directory, final Exception why) {
        final String reason = why.getMessage() == null ? why.toString() : why.getMessage();
        unwatched.put(directory, reason);
        passes.said(
                "message watch: not watching "
                        + directory
                        + " ("
                        + reason
                        + "); what lands there moves with the pass every "
                        + interval.toSeconds()
                        + " seconds");
    }

    /**
     * Returns the directories the kernel would not watch, and why.
     *
     * @return By directory, the reason.
     */
    java.util.Map<Path, String> unwatched() {
        return java.util.Map.copyOf(unwatched);
    }

    private void register(final Path directory) throws IOException {
        final java.nio.file.WatchService service = watcher;
        if (service != null && Files.isDirectory(directory)) {
            directory.register(service, java.nio.file.StandardWatchEventKinds.ENTRY_CREATE);
        }
    }

    @Override
    public void close() {
        final java.nio.file.WatchService service = watcher;
        if (service != null) {
            try {
                service.close();
            } catch (final IOException ex) {
                // Closing a watch service that is already gone is not a failure worth reporting:
                // the daemon is stopping either way.
                watcher = null;
            }
        }
        // Waited for, never interrupted: a pass that is moving a message finishes the move, and
        // only then may the caller take the mail directories away.
        final Thread thread = noticing;
        if (thread != null && thread != Thread.currentThread()) {
            try {
                thread.join(closing().toMillis());
            } catch (final InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * Returns how long closing waits for a running pass.
     *
     * @return {@link #CLOSING} times the services factor.
     */
    Duration closing() {
        return parts.limits().get().services(CLOSING);
    }

    Object moving() {
        return moving;
    }
}
