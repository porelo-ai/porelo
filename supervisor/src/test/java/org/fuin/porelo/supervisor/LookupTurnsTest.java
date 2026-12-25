package org.fuin.porelo.supervisor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Harm where it is wrong: of a task's own connections that arrive together some are refused as
 * another account's, so a push or a download is lost.
 */
@Timeout(60)
class LookupTurnsTest {

    private static final int CALLERS = 40;

    private final ExecutorService threads = Executors.newCachedThreadPool();

    private final AtomicInteger late = new AtomicInteger();

    @AfterEach
    void end() {
        threads.shutdownNow();
    }

    @Test
    void callersAtOnceAreAllLookedUpAndOneAtATime() throws Exception {
        final LookupTurns turns = new LookupTurns(Duration.ofSeconds(30), late::incrementAndGet);
        final AtomicInteger now = new AtomicInteger();
        final AtomicInteger most = new AtomicInteger();
        final CountDownLatch two = new CountDownLatch(2);
        final List<CompletableFuture<Boolean>> asked = new ArrayList<>();
        for (int i = 0; i < CALLERS; i++) {
            asked.add(
                    CompletableFuture.supplyAsync(
                            () ->
                                    turns.admits(
                                            () -> {
                                                most.accumulateAndGet(
                                                        now.incrementAndGet(), Math::max);
                                                two.countDown();
                                                // Time for a second one to come in beside it.
                                                within(two, 300);
                                                now.decrementAndGet();
                                                return true;
                                            }),
                            threads));
        }

        for (final CompletableFuture<Boolean> each : asked) {
            assertThat(each.get(30, TimeUnit.SECONDS)).as("looked up").isTrue();
        }
        assertThat(most).as("lookups at the same time").hasValue(1);
        assertThat(late).hasValue(0);
    }

    @Test
    void oneThatWaitsLongerThanTheTablesReaderWouldLetItIsStillLookedUp() throws Exception {
        final LookupTurns turns = new LookupTurns(Duration.ofSeconds(30), late::incrementAndGet);
        final CountDownLatch over = new CountDownLatch(1);
        final CompletableFuture<Boolean> first = holding(turns, over);
        final CompletableFuture<Boolean> second =
                CompletableFuture.supplyAsync(() -> turns.admits(() -> true), threads);

        assertThatThrownBy(
                        () ->
                                second.get(
                                        ProcNetTcp.WAIT.multipliedBy(2).toMillis(),
                                        TimeUnit.MILLISECONDS))
                .as("it waits for its turn")
                .isInstanceOf(TimeoutException.class);
        over.countDown();

        assertThat(second.get(30, TimeUnit.SECONDS)).isTrue();
        assertThat(first.get(30, TimeUnit.SECONDS)).isTrue();
        assertThat(late).hasValue(0);
    }

    @Test
    void oneThatWaitsTooLongIsRefusedWithoutALookup() throws Exception {
        final LookupTurns turns = new LookupTurns(Duration.ofMillis(100), late::incrementAndGet);
        final CountDownLatch over = new CountDownLatch(1);
        final CompletableFuture<Boolean> first = holding(turns, over);
        final AtomicInteger asked = new AtomicInteger();

        assertThat(turns.admits(() -> asked.incrementAndGet() > 0)).isFalse();

        assertThat(asked).as("lookups made for it").hasValue(0);
        assertThat(late).as("told of it").hasValue(1);
        over.countDown();
        assertThat(first.get(30, TimeUnit.SECONDS)).isTrue();
    }

    /** Has a lookup under way until it is told to end. */
    private CompletableFuture<Boolean> holding(final LookupTurns turns, final CountDownLatch over)
            throws InterruptedException {
        final CountDownLatch looking = new CountDownLatch(1);
        final CompletableFuture<Boolean> held =
                CompletableFuture.supplyAsync(
                        () ->
                                turns.admits(
                                        () -> {
                                            looking.countDown();
                                            return within(over, 30_000);
                                        }),
                        threads);
        assertThat(looking.await(30, TimeUnit.SECONDS)).isTrue();
        return held;
    }

    private static boolean within(final CountDownLatch latch, final long millis) {
        try {
            return latch.await(millis, TimeUnit.MILLISECONDS);
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
