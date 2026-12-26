package org.fuin.porelo.app.base;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.fuin.porelo.app.account.StandardInput;
import org.fuin.porelo.app.account.VaultPrompt;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.VaultFile;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for {@link VaultSession}: what one context and its copies know about opening a vault, and
 * that a context built apart knows none of it.
 */
class VaultSessionTest {

    private static final String TYPED = "correct horse";

    @TempDir Path dir;

    private final StringWriter said = new StringWriter();

    private PoreloPaths paths() {
        return new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin"));
    }

    /** A context built as a test builds one, with a session of its own. */
    private PoreloContext context(final VaultPrompt prompt) {
        return new PoreloContext(
                        command -> {
                            throw new AssertionError("no command runs here");
                        },
                        paths(),
                        arguments -> 0)
                .asking(prompt);
    }

    /** A context built with the given session. */
    private PoreloContext context(final VaultSession session, final VaultPrompt prompt) {
        return session.heldBy(context(prompt));
    }

    private static VaultPrompt typing() {
        return shown -> TYPED.toCharArray();
    }

    private static void holdsOne(final PoreloContext context) {
        context.vault().write(Map.of("a", VaultEntry.of("one")), TYPED.toCharArray());
    }

    private Optional<VaultFile.Opener> asking(final PoreloContext context) {
        return context.openerAsking(false, new PrintWriter(said));
    }

    @Test
    void aPassphraseTypedThroughOneContextIsNotKnownToAnotherBuiltApart() {
        final PoreloContext first = context(typing());
        holdsOne(first);

        assertThat(asking(first)).as("the first opens it").isPresent();
        assertThat(first.opener()).as("and keeps what was typed").isPresent();

        final PoreloContext second = context(VaultPrompt.NOBODY);

        assertThat(second.paths().vault().vaultFile()).isEqualTo(first.paths().vault().vaultFile());
        assertThat(second.opener()).as("built apart, it was told nothing").isEmpty();
    }

    @Test
    void aContextAndItsCopiesShareWhatWasTyped() {
        final PoreloContext base = context(VaultPrompt.NOBODY);
        holdsOne(base);
        final PoreloContext copy = base.asking(typing());

        assertThat(asking(copy)).as("typed through a copy with another prompt").isPresent();

        assertThat(base.opener()).as("the context it was copied from").isPresent();
        assertThat(base.withLimits(LimitFactors.parse("retries=2")).opener())
                .as("a copy under other factors")
                .isPresent();
        assertThat(base.recognizingTasks().reading(StandardInput.none()).opener())
                .as("a copy of a copy")
                .isPresent();

        base.forgetTyped();

        assertThat(copy.opener()).as("forgotten for every copy").isEmpty();
    }

    @Test
    void theHookRunsOncePerOpeningAndAFailedRunAgainOnlyAfterItsWait() {
        final AtomicLong now = new AtomicLong(1_000L);
        final AtomicInteger runs = new AtomicInteger();
        final AtomicBoolean fails = new AtomicBoolean(true);
        final VaultSession session =
                new VaultSession(
                        (opened, opener) -> {
                            runs.incrementAndGet();
                            return !fails.get();
                        },
                        Duration.ofMinutes(1),
                        now::get);
        final PoreloContext context = context(session, typing());
        holdsOne(context);

        context.requireOpener();
        context.opener();

        assertThat(runs).as("failed, and not again at once").hasValue(1);

        now.addAndGet(Duration.ofSeconds(59).toNanos());
        context.opener();

        assertThat(runs).as("not within the wait").hasValue(1);

        now.addAndGet(Duration.ofSeconds(1).toNanos());
        fails.set(false);
        context.opener();
        context.opener();
        context.asking(VaultPrompt.NOBODY).opener();

        assertThat(runs).as("again once the wait is over, then done").hasValue(2);

        context.forgetTyped();
        assertThat(context.opener()).as("shut").isEmpty();
        context.requireOpener();
        context.opener();

        assertThat(runs).as("run again at the next opening, once").hasValue(3);
    }

    @Test
    void twoSessionsOverOneVaultRunTheirHooksEachForItself() {
        final AtomicInteger first = new AtomicInteger();
        final AtomicInteger second = new AtomicInteger();
        final PoreloContext one =
                context(
                        VaultSession.opening(
                                (opened, opener) -> {
                                    first.incrementAndGet();
                                    return true;
                                }),
                        typing());
        final PoreloContext other =
                context(
                        VaultSession.opening(
                                (opened, opener) -> {
                                    second.incrementAndGet();
                                    return true;
                                }),
                        typing());
        holdsOne(one);

        one.requireOpener();
        one.opener();
        other.requireOpener();
        other.opener();

        assertThat(first).hasValue(1);
        assertThat(second).as("done in one session is not done in the other").hasValue(1);
    }

    @Test
    void twoThreadsOpeningAtOnceRunTheHookOnceAndTheOtherWaitsForIt() throws Exception {
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final AtomicBoolean released = new AtomicBoolean();
        final AtomicInteger runs = new AtomicInteger();
        final VaultSession session =
                VaultSession.opening(
                        (opened, opener) -> {
                            runs.incrementAndGet();
                            entered.countDown();
                            try {
                                assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
                            } catch (final InterruptedException ex) {
                                Thread.currentThread().interrupt();
                                return false;
                            }
                            return true;
                        });
        final PoreloContext context = context(session, VaultPrompt.NOBODY);
        holdsOne(context);
        final ExecutorService threads = Executors.newFixedThreadPool(2);
        try {
            final Future<Optional<VaultFile.Opener>> moving =
                    threads.submit(
                            () ->
                                    Optional.of(
                                            context.requireOpener(
                                                    () -> Optional.of(TYPED.toCharArray()))));
            assertThat(entered.await(10, TimeUnit.SECONDS)).as("the hook runs").isTrue();
            final AtomicReference<Thread> waiter = new AtomicReference<>();
            final Future<Boolean> waiting =
                    threads.submit(
                            () -> {
                                waiter.set(Thread.currentThread());
                                final boolean open = context.opener().isPresent();
                                return open && released.get();
                            });
            final long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while ((waiter.get() == null || waiter.get().getState() != Thread.State.WAITING)
                    && System.nanoTime() < until) {
                Thread.onSpinWait();
            }

            assertThat(waiting).as("the other waits for the hook").isNotDone();

            released.set(true);
            release.countDown();

            assertThat(moving.get(10, TimeUnit.SECONDS)).isPresent();
            assertThat(waiting.get(10, TimeUnit.SECONDS))
                    .as("answered only once the hook was done")
                    .isTrue();
            assertThat(runs).hasValue(1);
        } finally {
            release.countDown();
            threads.shutdownNow();
        }
    }
}
