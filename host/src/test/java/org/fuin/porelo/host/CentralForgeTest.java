package org.fuin.porelo.host;

import static org.assertj.core.api.Assertions.*;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.build.api.DeployKey;
import org.fuin.porelo.build.api.DeployKeyAdded;
import org.fuin.porelo.build.api.ForgeAdminRefused;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** A follow deadline cannot hold an outcome answer or cause a write to be sent again. */
@Timeout(5)
class CentralForgeTest {
    private static final ProjectAddress ADDRESS = ProjectAddress.parse(ProjectFixture.ADDRESS);
    private static final Instant NOW = Instant.EPOCH;

    @Test
    void an_expired_follow_starts_no_adapter_even_when_a_later_budget_is_given() {
        final AtomicInteger starts = new AtomicInteger();
        try (var forge =
                new CentralForge(
                        () -> {
                            starts.incrementAndGet();
                            throw new AssertionError("expired");
                        })) {
            forge.until(Clock.fixed(NOW, ZoneOffset.UTC), NOW)
                    .until(Clock.fixed(NOW, ZoneOffset.UTC), NOW.plusSeconds(60));
            assertThatThrownBy(() -> forge.list(ADDRESS))
                    .as("expired means no process and no token lent")
                    .isInstanceOf(ForgeAdminRefused.class);
            assertThat(starts).as("an adapter cannot start after expiry").hasValue(0);
        }
    }

    @ParameterizedTest
    @MethodSource("invalidIds")
    void every_adapter_id_is_checked_before_it_is_used(String id, String operation) {
        final AtomicInteger removals = new AtomicInteger();
        try (var forge =
                new CentralForge(
                        () ->
                                new CentralForge.Admin() {
                                    @Override
                                    public String tokenUser() {
                                        return "central-user";
                                    }

                                    @Override
                                    public List<DeployKey> list(ProjectAddress address) {
                                        return List.of(new DeployKey(id, "host", "key", true));
                                    }

                                    @Override
                                    public DeployKeyAdded add(
                                            ProjectAddress address,
                                            String title,
                                            String key,
                                            boolean readOnly) {
                                        return new DeployKeyAdded(id, true);
                                    }

                                    @Override
                                    public void remove(ProjectAddress address, String keyId) {
                                        removals.incrementAndGet();
                                    }
                                })) {
            assertThat(
                            catchThrowable(
                                    () -> {
                                        switch (operation) {
                                            case "list" -> forge.list(ADDRESS);
                                            case "add" -> forge.add(ADDRESS, "host", "key");
                                            case "remove" -> forge.remove(ADDRESS, id);
                                            default ->
                                                    throw new AssertionError(
                                                            "unknown test operation");
                                        }
                                    }))
                    .as("%s ids cannot bypass validation", operation)
                    .isInstanceOf(BuildReaderException.class);
            assertThat(removals).as("invalid ids never reach the adapter").hasValue(0);
        }
    }

    private static Stream<Arguments> invalidIds() {
        return Stream.of("0", "-1", "01", "1/2", "echo marker", "10000000000000000000")
                .flatMap(
                        id ->
                                Stream.of("list", "add", "remove")
                                        .map(operation -> Arguments.of(id, operation)));
    }

    @Test
    void an_adapter_ignoring_interruption_cannot_hold_the_outcome_or_disposal() throws Exception {
        final CountDownLatch release = new CountDownLatch(1);
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch disposed = new CountDownLatch(1);
        final AtomicInteger lists = new AtomicInteger();
        final CentralForge forge =
                new CentralForge(
                        () ->
                                new CentralForge.Admin() {
                                    @Override
                                    public String tokenUser() {
                                        return "central-user";
                                    }

                                    @Override
                                    public List<DeployKey> list(ProjectAddress address) {
                                        lists.incrementAndGet();
                                        return List.of();
                                    }

                                    @Override
                                    public DeployKeyAdded add(
                                            ProjectAddress address,
                                            String title,
                                            String key,
                                            boolean readOnly) {
                                        started.countDown();
                                        boolean done = false;
                                        while (!done) {
                                            try {
                                                release.await();
                                                done = true;
                                            } catch (InterruptedException ignored) {
                                                /* A noncooperative adapter. */
                                            }
                                        }
                                        return new DeployKeyAdded("1", true);
                                    }

                                    @Override
                                    public void remove(ProjectAddress address, String id) {
                                        throw new AssertionError("no removal");
                                    }

                                    @Override
                                    public void close() {
                                        assertThat(release.getCount())
                                                .as("disposal never races a pending write")
                                                .isZero();
                                        disposed.countDown();
                                    }
                                });
        forge.until(Clock.fixed(NOW, ZoneOffset.UTC), NOW.plusMillis(50));
        final var answer =
                CompletableFuture.supplyAsync(
                        () -> {
                            try (forge) {
                                return catchThrowable(
                                        () -> {
                                            try {
                                                forge.add(ADDRESS, "host", "key");
                                            } catch (ForgeAdminRefused refused) {
                                                forge.settle(ADDRESS);
                                                throw refused;
                                            }
                                        });
                            }
                        });
        try {
            assertThat(started.await(1, TimeUnit.SECONDS)).as("the write was sent").isTrue();
            assertThatCode(() -> answer.get(2, TimeUnit.SECONDS))
                    .as("a noncooperative adapter cannot hold the outcome-unknown answer")
                    .doesNotThrowAnyException();
            assertThat(answer.join())
                    .as("the sent write stays outcome-unknown")
                    .isInstanceOfSatisfying(
                            ForgeAdminRefused.class,
                            refused ->
                                    assertThat(refused.reason())
                                            .isEqualTo(
                                                    ForgeAdminRefused.Reason
                                                            .WRITE_OUTCOME_UNKNOWN));
            assertThat(lists).as("no list races the still-running write").hasValue(0);
        } finally {
            release.countDown();
            answer.get(1, TimeUnit.SECONDS);
        }
        assertThat(disposed.await(1, TimeUnit.SECONDS))
                .as("the session is disposed once the worker ends")
                .isTrue();
    }

    @Test
    void a_cut_off_write_is_interrupted_and_joined_before_disposal() {
        final AtomicInteger writes = new AtomicInteger();
        final AtomicInteger stopped = new AtomicInteger();
        final AtomicInteger closed = new AtomicInteger();
        final CountDownLatch blocked = new CountDownLatch(1);
        try (var forge =
                new CentralForge(
                        () ->
                                new CentralForge.Admin() {
                                    @Override
                                    public String tokenUser() {
                                        return "central-user";
                                    }

                                    @Override
                                    public List<DeployKey> list(ProjectAddress address) {
                                        return List.of();
                                    }

                                    @Override
                                    public DeployKeyAdded add(
                                            ProjectAddress address,
                                            String title,
                                            String key,
                                            boolean readOnly) {
                                        writes.incrementAndGet();
                                        try {
                                            blocked.await();
                                            throw new AssertionError(
                                                    "the stand-in only ends on interruption");
                                        } catch (InterruptedException ex) {
                                            stopped.incrementAndGet();
                                            Thread.currentThread().interrupt();
                                            throw new ForgeAdminRefused(
                                                    ForgeAdminRefused.Reason.WRITE_OUTCOME_UNKNOWN);
                                        }
                                    }

                                    @Override
                                    public void remove(ProjectAddress address, String id) {
                                        throw new AssertionError("no removal");
                                    }

                                    @Override
                                    public void close() {
                                        assertThat(stopped)
                                                .as("no disposal can race the cut-off write")
                                                .hasValue(1);
                                        closed.incrementAndGet();
                                    }
                                })) {
            forge.until(Clock.fixed(NOW, ZoneOffset.UTC), NOW.plusMillis(100));
            assertThatThrownBy(() -> forge.add(ADDRESS, "host", "key"))
                    .as("a timed-out write cannot be claimed absent or retried")
                    .isInstanceOfSatisfying(
                            ForgeAdminRefused.class,
                            refused ->
                                    assertThat(refused.reason())
                                            .as("the outcome is unknown")
                                            .isEqualTo(
                                                    ForgeAdminRefused.Reason
                                                            .WRITE_OUTCOME_UNKNOWN));
            assertThat(writes).as("one write at most").hasValue(1);
            assertThat(stopped)
                    .as("the worker has ended before another operation can begin")
                    .hasValue(1);
        }
        assertThat(closed).as("the adapter session is disposed once").hasValue(1);
    }
}
