package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.fuin.porelo.app.model.StartSteps;
import org.fuin.porelo.core.process.CalledOff;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Reads repositories that wait on latches. Harm: a host overrun by connections, a start that goes
 * on past a refused secret, or a git left running after a stop.
 */
@Timeout(60)
class RepositoryReadsTest {

    private static final List<String> TEN =
            IntStream.range(0, 10).mapToObj(each -> "r" + each).toList();

    private final List<String> told = Collections.synchronizedList(new ArrayList<>());

    private final WorkspaceSetup.RepositoryCount count =
            new WorkspaceSetup.RepositoryCount() {
                @Override
                public void reading(final List<String> names) {
                    told.add("reading " + names.size());
                }

                @Override
                public void counted(final int done, final int of, final StartSteps.Fetched last) {
                    told.add(done + "/" + of + (last == null ? "" : " " + last.repository()));
                }
            };

    private static void await(final CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
        }
    }

    @Test
    void sixRunAtOnceAndNeverASeventh() throws IOException {
        final CountDownLatch six = new CountDownLatch(6);
        final CountDownLatch seventh = new CountDownLatch(7);
        final AtomicInteger running = new AtomicInteger();
        final AtomicInteger most = new AtomicInteger();

        RepositoryReads.run(
                TEN,
                name -> {
                    most.accumulateAndGet(running.incrementAndGet(), Math::max);
                    six.countDown();
                    seventh.countDown();
                    // Passes only once six are in here together.
                    await(six);
                    try {
                        // A seventh would come in while these six stay.
                        seventh.await(200, TimeUnit.MILLISECONDS);
                    } catch (InterruptedException ex) {
                        throw new IllegalStateException(ex);
                    }
                    running.decrementAndGet();
                    return name;
                },
                (name, result) -> true,
                count);

        assertThat(most.get()).as("the most at once").isEqualTo(6);
        assertThat(told).as("every one is counted").hasSize(12).endsWith(told.getLast());
        assertThat(told.getLast()).startsWith("10/10 ");
    }

    @Test
    void theyAreTakenInOrderOnTheStartsThreadHoweverTheyEnd() throws IOException {
        final Map<String, CountDownLatch> ended = new ConcurrentHashMap<>();
        final List<String> names = List.of("a", "b", "c");
        names.forEach(name -> ended.put(name, new CountDownLatch(1)));
        final Thread start = Thread.currentThread();
        final List<String> taken = new ArrayList<>();
        // The count is told on the start's thread once one ended, and lets the one before it end.
        final WorkspaceSetup.RepositoryCount reversed =
                new WorkspaceSetup.RepositoryCount() {
                    @Override
                    public void reading(final List<String> all) {}

                    @Override
                    public void counted(
                            final int done, final int of, final StartSteps.Fetched last) {
                        assertThat(Thread.currentThread()).isSameAs(start);
                        if (last != null) {
                            told.add(last.repository());
                            ended.get(last.repository()).countDown();
                        }
                    }
                };

        RepositoryReads.run(
                names,
                name -> {
                    if (!name.equals("c")) {
                        await(ended.get(name.equals("a") ? "b" : "c"));
                    }
                    return name + "!";
                },
                (name, result) -> {
                    assertThat(Thread.currentThread()).isSameAs(start);
                    taken.add(result);
                    return true;
                },
                reversed);

        assertThat(told).as("counted as they end").containsExactly("c", "b", "a");
        assertThat(taken).as("taken in the project's order").containsExactly("a!", "b!", "c!");
    }

    @Test
    void afterARefusalNoFurtherOneBeginsAndTheRunningOnesHaveEnded() throws IOException {
        final CountDownLatch others = new CountDownLatch(5);
        final Set<String> begun = ConcurrentHashMap.newKeySet();
        final AtomicInteger running = new AtomicInteger();
        final CountDownLatch never = new CountDownLatch(1);

        RepositoryReads.run(
                TEN,
                name -> {
                    begun.add(name);
                    running.incrementAndGet();
                    try {
                        if (name.equals("r0")) {
                            await(others);
                        } else {
                            others.countDown();
                            never.await();
                        }
                    } catch (InterruptedException ex) {
                        // Ended by the refusal, as a git is.
                    } finally {
                        running.decrementAndGet();
                    }
                    return name;
                },
                (name, result) -> false,
                count);

        assertThat(running.get()).as("still running after the return").isZero();
        // The thread the refused one ran on may have taken one more before the refusal.
        assertThat(begun).as("those begun").contains("r0", "r5").doesNotContain("r7", "r8", "r9");
    }

    // Harm: repositories are fetched for a start that is refused already.
    @Test
    void aWorkerThatIsFreeWhileOneIsRefusedBeginsNoFurtherOne() throws IOException {
        final CountDownLatch full = new CountDownLatch(6);
        final CountDownLatch refusing = new CountDownLatch(1);
        final CountDownLatch further = new CountDownLatch(1);
        final Set<String> late = ConcurrentHashMap.newKeySet();
        // Told before the first one is taken: by then its thread has begun the seventh.
        final WorkspaceSetup.RepositoryCount onceFull =
                new WorkspaceSetup.RepositoryCount() {
                    @Override
                    public void reading(final List<String> names) {}

                    @Override
                    public void counted(
                            final int done, final int of, final StartSteps.Fetched last) {
                        if (last != null) {
                            await(full);
                        }
                    }
                };

        RepositoryReads.run(
                TEN,
                name -> {
                    if (Set.of("r7", "r8", "r9").contains(name)) {
                        late.add(name);
                        further.countDown();
                    } else if (!name.equals("r0")) {
                        full.countDown();
                        await(refusing);
                    }
                    return name;
                },
                (name, result) -> {
                    refusing.countDown();
                    try {
                        // One that may begin does so within this.
                        further.await(500, TimeUnit.MILLISECONDS);
                    } catch (InterruptedException ex) {
                        throw new IllegalStateException(ex);
                    }
                    return false;
                },
                onceFull);

        assertThat(late).as("begun while the first was refused, or after").isEmpty();
    }

    @Test
    void anInterruptEndsEveryWorkerBeforeItIsPassedOn() {
        final CountDownLatch six = new CountDownLatch(6);
        final AtomicInteger ended = new AtomicInteger();
        final Thread start = Thread.currentThread();
        final Thread stop =
                Thread.ofPlatform()
                        .start(
                                () -> {
                                    await(six);
                                    start.interrupt();
                                });

        assertThatThrownBy(
                        () ->
                                RepositoryReads.run(
                                        TEN,
                                        name -> {
                                            six.countDown();
                                            try {
                                                new CountDownLatch(1).await();
                                            } catch (InterruptedException ex) {
                                                // A git takes a moment to end.
                                                sleepOn();
                                                ended.incrementAndGet();
                                            }
                                            return name;
                                        },
                                        (name, result) -> true,
                                        count))
                .isInstanceOf(CalledOff.class);

        assertThat(ended.get()).as("each of the six ended before the start went on").isEqualTo(6);
        assertThat(Thread.interrupted()).as("the interrupt is passed on").isTrue();
        assertThat(stop).isNotNull();
    }

    private static void sleepOn() {
        try {
            TimeUnit.MILLISECONDS.sleep(100);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    void aReaderThatFailsEndsTheStartInsteadOfBeingWaitedFor() {
        assertThatThrownBy(
                        () ->
                                RepositoryReads.run(
                                        TEN,
                                        name -> {
                                            throw new IllegalArgumentException("broken");
                                        },
                                        (name, result) -> true,
                                        count))
                .hasMessageContaining("r0")
                .hasRootCauseMessage("broken");
    }

    @Test
    void aSingleOneIsNotCounted() throws IOException {
        final List<String> taken = new ArrayList<>();

        RepositoryReads.run(
                List.of("one"),
                name -> name,
                (name, result) -> {
                    taken.add(name);
                    return true;
                },
                count);

        assertThat(taken).containsExactly("one");
        assertThat(told).isEmpty();
    }
}
