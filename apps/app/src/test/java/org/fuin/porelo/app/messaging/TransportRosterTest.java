package org.fuin.porelo.app.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.fuin.porelo.app.base.FileLocks;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.mailbox.TransportDirectory;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.wire.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Guards the records that keep a room's names distinct and its people admitted. */
class TransportRosterTest {
    @TempDir Path dir;

    private TransportRoster roster() {
        final PoreloContext context =
                new PoreloContext(
                                new TransportTestRunner(),
                                new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        final var transports = TransportDirectory.of(context.paths().messaging());
        final TransportRun execution =
                new TransportRun(
                        TransportLifecycle.Parts.of(context),
                        transports,
                        new TransportVerbs(
                                context.runner(),
                                TransportVerbs.programs(context.runner()),
                                context.limits()),
                        (scheme, settings) -> null);
        return new TransportRoster(
                TransportLifecycle.Parts.of(context)
                        .withFilesAndPrograms(
                                dir.resolve("host"), TransportVerbs.programs(context.runner())),
                transports,
                execution);
    }

    @Test
    void namesThatCollapseWhenShortenedStillNameDifferentTasks() {
        final String prefix = "a".repeat(54);
        final Map<String, String> held = new LinkedHashMap<>();
        held.put("other", "Agent A" + "a".repeat(53) + "b");
        held.put("another", "Agent A" + "a".repeat(53) + "c");
        final String first = TransportRoster.display(prefix + "b", "first", "scout", held);
        assertThat(first).isNotNull().isNotIn(held.values()).hasSizeLessThanOrEqualTo(64);
        held.put("first", first);

        assertThat(TransportRoster.display(prefix + "c", "second", "scout", held))
                .isNotNull()
                .isNotIn(held.values())
                .isNotEqualToIgnoringCase(first)
                .hasSizeLessThanOrEqualTo(64);
    }

    @Test
    void onlyAdmittedPersonsAreHeardAndTheirAccountCannotReplaceAJoin() throws Exception {
        final TransportRoster roster = roster();
        final Path people = roster.peopleFile("chat", "p");
        Files.createDirectories(people.getParent());
        Files.writeString(people, Json.write(Map.of("joined", "@joined")));
        roster.remember("chat", "p", "admitted", "@admitted");
        roster.remember("chat", "p", "removed", "@removed");
        roster.remember("chat", "p", "impostor", "@joined");

        assertThat(roster.heard("chat", "p", Set.of("admitted", "impostor")))
                .containsExactlyInAnyOrderEntriesOf(
                        Map.of("joined", "@joined", "admitted", "@admitted"));
        assertThat(roster.heard("chat", "p", Set.of()))
                .containsExactlyEntriesOf(Map.of("joined", "@joined"));
        assertThat(roster.persons("chat", "p"))
                .as("local account records alone never establish host admission")
                .isEmpty();
        assertThat(roster.heard("chat", "p")).containsExactlyEntriesOf(Map.of("joined", "@joined"));
    }

    @Test
    void releaseWaitsForTheAddressesLockAndKeepsAnEnrollmentMadeUnderIt() throws Exception {
        final TransportRoster roster = roster();
        final Path addresses = roster.addressesFile("chat", "p");
        for (final Path file :
                java.util.List.of(
                        addresses,
                        roster.displaysFile("chat", "p"),
                        roster.enrolledFile("chat", "p"),
                        roster.leavesFile("chat", "p"))) {
            Files.createDirectories(file.getParent());
            Files.writeString(file, Json.write(Map.of("retired", "old", "survivor", "kept")));
        }
        final CountDownLatch asked = new CountDownLatch(1);
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            final var released =
                    FileLocks.holding(
                            TransportRoster.lockOf(addresses),
                            () -> {
                                final var pending =
                                        threads.submit(
                                                () -> {
                                                    asked.countDown();
                                                    roster.release("chat", "p", "retired");
                                                });
                                try {
                                    assertThat(asked.await(5, TimeUnit.SECONDS)).isTrue();
                                    assertThatThrownBy(
                                                    () -> pending.get(250, TimeUnit.MILLISECONDS))
                                            .isInstanceOf(TimeoutException.class);
                                } catch (InterruptedException ex) {
                                    Thread.currentThread().interrupt();
                                    throw new java.io.IOException(ex);
                                }
                                assertThat(TransportRoster.names(addresses))
                                        .containsEntry("retired", "old");
                                final Map<String, String> enrolled =
                                        new LinkedHashMap<>(TransportRoster.names(addresses));
                                enrolled.put("new", "fresh");
                                TransportRoster.whole(addresses, Json.write(enrolled));
                                return pending;
                            });
            released.get(5, TimeUnit.SECONDS);
        }
        assertThat(roster.addresses("chat", "p"))
                .containsExactlyInAnyOrderEntriesOf(Map.of("survivor", "kept", "new", "fresh"));
        for (final Path file :
                java.util.List.of(
                        roster.displaysFile("chat", "p"),
                        roster.enrolledFile("chat", "p"),
                        roster.leavesFile("chat", "p"))) {
            assertThat(TransportRoster.names(file))
                    .containsExactlyEntriesOf(Map.of("survivor", "kept"));
        }
    }

    @Test
    void concurrentRememberKeepsBothPeopleAndTheirDistinctAccounts() throws Exception {
        final TransportRoster roster = roster();
        final CountDownLatch ready = new CountDownLatch(2);
        final CountDownLatch together = new CountDownLatch(1);
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            final var first = threads.submit(() -> remember(roster, "first", ready, together));
            final var second = threads.submit(() -> remember(roster, "second", ready, together));
            try {
                assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            } finally {
                together.countDown();
            }
            first.get(5, TimeUnit.SECONDS);
            second.get(5, TimeUnit.SECONDS);
        }
        assertThat(TransportRoster.names(roster.takenFile("chat", "p")))
                .containsExactlyInAnyOrderEntriesOf(Map.of("first", "@first", "second", "@second"));
    }

    private static void remember(
            TransportRoster roster, String person, CountDownLatch ready, CountDownLatch together) {
        ready.countDown();
        try {
            if (!together.await(5, TimeUnit.SECONDS))
                throw new AssertionError("the other remember never arrived");
            roster.remember("chat", "p", person, "@" + person);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError(ex);
        }
    }
}
