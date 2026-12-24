package org.fuin.porelo.app.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.fuin.porelo.core.process.RunningTelemetry;
import org.fuin.porelo.telemetry.Telemetry;
import org.fuin.porelo.telemetry.TelemetryInMemory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Telemetry never holds up a message, whatever the resolver does. */
class CollectorNamesTest {

    private static final InetAddress FOUND = InetAddress.ofLiteral("192.0.2.41");

    private static final Duration WAIT = Duration.ofMillis(200);

    private static final Duration LONG = Duration.ofSeconds(10);

    private final AtomicLong now = new AtomicLong();

    private final CollectorNames names = new CollectorNames(now::get);

    @Test
    @Timeout(30)
    void aResolverThatNeverAnswersHoldsUpOneVerbForTheLimitAndIsSaidOnce() {
        // Harm: with a dead name server every poll and send waits for seconds.
        final CountDownLatch never = new CountDownLatch(1);
        final AtomicInteger asked = new AtomicInteger();
        final TransportFence.Resolver silent =
                name -> {
                    asked.incrementAndGet();
                    try {
                        never.await();
                    } catch (final InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                    throw new UnknownHostException(name);
                };
        final ByteArrayOutputStream said = new ByteArrayOutputStream();
        final TelemetryInMemory telemetry =
                TelemetryInMemory.service("test", "1", Map.of(), new PrintStream(said, true));
        final Telemetry before = RunningTelemetry.install(telemetry);
        try {
            assertThat(names.address("otel.example.org", silent, WAIT)).isNull();
            // Each of these would wait for the long limit if it waited at all.
            final long start = System.nanoTime();
            for (int verb = 0; verb < 5; verb++) {
                now.addAndGet(CollectorNames.AGAIN.toNanos());
                assertThat(names.address("otel.example.org", silent, LONG)).isNull();
            }
            assertThat(Duration.ofNanos(System.nanoTime() - start))
                    .as("the time five later verbs took")
                    .isLessThan(LONG);
            assertThat(names.address("other.example.org", silent, WAIT)).isNull();
        } finally {
            never.countDown();
            RunningTelemetry.install(before);
            telemetry.close();
        }
        assertThat(asked).as("no second lookup while one runs").hasValue(2);
        assertThat(said.toString(StandardCharsets.UTF_8).lines())
                .singleElement()
                .asString()
                .contains("otel.example.org", "without telemetry");
    }

    @Test
    @Timeout(30)
    void aFailedLookupIsTriedAgainBesideALaterVerb() throws Exception {
        // Harm: a name server that was away at the start costs the telemetry until a restart.
        final AtomicInteger asked = new AtomicInteger();
        final TransportFence.Resolver later =
                name -> {
                    if (asked.incrementAndGet() == 1) {
                        throw new UnknownHostException(name);
                    }
                    return new InetAddress[] {FOUND};
                };

        assertThat(names.address("otel.example.org", later, LONG)).isNull();
        assertThat(names.address("otel.example.org", later, LONG)).isNull();
        assertThat(asked).as("remembered for a while").hasValue(1);

        now.addAndGet(CollectorNames.AGAIN.toNanos());
        assertThat(names.address("otel.example.org", later, LONG))
                .as("this verb goes without")
                .isNull();
        InetAddress found = null;
        while (found == null) {
            Thread.sleep(5);
            found = names.address("otel.example.org", later, LONG);
        }
        assertThat(found).isEqualTo(FOUND);
        assertThat(asked).hasValue(2);
    }
}
