package org.fuin.porelo.legs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.Closeable;
import java.io.IOException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Harm: a machine left running and billing after another part of its leg failed. */
@Timeout(60)
class BesideTest {

    private final AtomicInteger givenBack = new AtomicInteger();

    @Test
    void aFailedPartEndsTheOthersProgramsAndEachGivesItsMachineBack() {
        final CountDownLatch runs = new CountDownLatch(1);
        final Map<String, Beside.Part> parts = new LinkedHashMap<>();
        parts.put(
                "long",
                beside -> {
                    try (Closeable ignored = machine(beside)) {
                        runs.countDown();
                        // A shell that starts the sleep, as Maven starts its test process.
                        if (beside.program(new ProcessBuilder("sh", "-c", "sleep 300; true"))
                                != 0) {
                            throw new IOException("ended from outside");
                        }
                    }
                });
        parts.put(
                "short",
                beside -> {
                    beside.await(runs);
                    throw new IOException("a scenario failed");
                });

        assertThatThrownBy(() -> new Beside().run(parts))
                .as("the part that failed is named, not the one ended for it")
                .isInstanceOf(IOException.class)
                .hasMessage("short: a scenario failed");
        assertThat(givenBack).as("before the leg ends").hasValue(1);
    }

    @Test
    void aPartThatWaitsForRoomHoldsNothingAndIsNotWaitedFor() {
        final CountDownLatch asked = new CountDownLatch(1);
        final Map<String, Beside.Part> parts = new LinkedHashMap<>();
        parts.put(
                "no-room",
                beside ->
                        beside.rented(
                                () -> {
                                    asked.countDown();
                                    try {
                                        TimeUnit.HOURS.sleep(1);
                                    } catch (final InterruptedException ex) {
                                        throw new IOException(ex);
                                    }
                                    return null;
                                }));
        parts.put(
                "short",
                beside -> {
                    beside.await(asked);
                    throw new IOException("a scenario failed");
                });

        assertThatThrownBy(() -> new Beside(Duration.ofMillis(300)).run(parts))
                .hasMessage("short: a scenario failed");
    }

    @Test
    void aMachineOnItsWayWhenAnotherPartFailsIsGivenBack() {
        final CountDownLatch asked = new CountDownLatch(1);
        final Map<String, Beside.Part> parts = new LinkedHashMap<>();
        parts.put(
                "slow",
                beside -> {
                    try (Closeable ignored =
                            beside.rented(
                                    () -> {
                                        asked.countDown();
                                        try {
                                            TimeUnit.SECONDS.sleep(1);
                                        } catch (final InterruptedException ex) {
                                            throw new IOException(ex);
                                        }
                                        return givenBack::incrementAndGet;
                                    })) {
                        beside.goOn();
                    }
                });
        parts.put(
                "short",
                beside -> {
                    beside.await(asked);
                    throw new IOException("a scenario failed");
                });

        assertThatThrownBy(() -> new Beside().run(parts)).hasMessage("short: a scenario failed");
        assertThat(givenBack).as("before the leg ends").hasValue(1);
    }

    @Test
    void noMachineIsRentedOnceAPartHasFailed() {
        final CountDownLatch never = new CountDownLatch(1);
        final AtomicInteger rented = new AtomicInteger();
        final Map<String, Beside.Part> parts = new LinkedHashMap<>();
        parts.put(
                "late",
                beside -> {
                    try {
                        beside.await(never);
                    } catch (final IOException ended) {
                        beside.rented(rented::incrementAndGet);
                    }
                });
        parts.put(
                "short",
                beside -> {
                    throw new IOException("a scenario failed");
                });

        assertThatThrownBy(() -> new Beside().run(parts)).hasMessage("short: a scenario failed");
        assertThat(rented).hasValue(0);
    }

    private Closeable machine(final Beside beside) throws IOException {
        return beside.rented(() -> givenBack::incrementAndGet);
    }
}
