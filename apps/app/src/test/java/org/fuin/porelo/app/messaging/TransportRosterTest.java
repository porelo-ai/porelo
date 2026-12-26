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
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.mailbox.TransportDirectory;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.config.XdgPaths;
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
    void aStrayFileAmongAProjectsRecordsIsNoConversationAndStopsNothing() throws Exception {
        // Harm: one copied file ends every removal and clearing of the project's tasks.
        final TransportRoster roster = roster();
        final Path kept = roster.enrolledFile("chat", new Chat("p", "plan-1"));
        Files.createDirectories(kept.getParent());
        Files.writeString(kept, "{}");
        Files.writeString(kept.resolveSibling("Plan 1 (copy).json"), "{}");

        assertThat(roster.chats("chat", "p"))
                .as("the conversations this machine keeps something of")
                .containsExactly(new Chat("p", "plan-1"));
    }

    @Test
    void whatArrivedInAProjectsConversationsGoesWithThem() throws Exception {
        // Harm: a message nobody took is handed to a later conversation of the same name.
        final TransportRoster roster = roster();
        final Path state = roster.state("chat", new Chat("p", "plan-1"));
        final Path arrived =
                state.getParent().getParent().resolveSibling("inbound/p/plan-1/m.json");
        Files.createDirectories(arrived.getParent());
        Files.writeString(arrived, "{}");

        roster.forget("chat", "p");

        assertThat(arrived).as("a message that arrived before the clearing").doesNotExist();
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
        final Path people = roster.peopleFile("chat", new Chat("p", "plan-1"));
        Files.createDirectories(people.getParent());
        Files.writeString(people, Json.write(Map.of("joined", "@joined")));
        roster.remember("chat", new Chat("p", "plan-1"), "admitted", "@admitted");
        roster.remember("chat", new Chat("p", "plan-1"), "removed", "@removed");
        roster.remember("chat", new Chat("p", "plan-1"), "impostor", "@joined");

        assertThat(roster.heard("chat", new Chat("p", "plan-1"), Set.of("admitted", "impostor")))
                .containsExactlyInAnyOrderEntriesOf(
                        Map.of("joined", "@joined", "admitted", "@admitted"));
        assertThat(roster.heard("chat", new Chat("p", "plan-1"), Set.of()))
                .containsExactlyEntriesOf(Map.of("joined", "@joined"));
        assertThat(roster.persons("chat", "p"))
                .as("local account records alone never establish host admission")
                .isEmpty();
        assertThat(roster.heard("chat", new Chat("p", "plan-1")))
                .containsExactlyEntriesOf(Map.of("joined", "@joined"));
    }

    @Test
    void releaseWaitsForTheAddressesLockAndKeepsAnEnrollmentMadeUnderIt() throws Exception {
        final TransportRoster roster = roster();
        final Path addresses = roster.addressesFile("chat", new Chat("p", "plan-1"));
        for (final Path file :
                java.util.List.of(
                        addresses,
                        roster.displaysFile("chat", new Chat("p", "plan-1")),
                        roster.enrolledFile("chat", new Chat("p", "plan-1")),
                        roster.leavesFile("chat", new Chat("p", "plan-1")))) {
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
                                                    roster.release(
                                                            "chat",
                                                            new Chat("p", "plan-1"),
                                                            "retired");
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
        assertThat(roster.addresses("chat", new Chat("p", "plan-1")))
                .containsExactlyInAnyOrderEntriesOf(Map.of("survivor", "kept", "new", "fresh"));
        for (final Path file :
                java.util.List.of(
                        roster.displaysFile("chat", new Chat("p", "plan-1")),
                        roster.enrolledFile("chat", new Chat("p", "plan-1")),
                        roster.leavesFile("chat", new Chat("p", "plan-1")))) {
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
        assertThat(TransportRoster.names(roster.takenFile("chat", new Chat("p", "plan-1"))))
                .containsExactlyInAnyOrderEntriesOf(Map.of("first", "@first", "second", "@second"));
    }

    private static void remember(
            TransportRoster roster, String person, CountDownLatch ready, CountDownLatch together) {
        ready.countDown();
        try {
            if (!together.await(5, TimeUnit.SECONDS))
                throw new AssertionError("the other remember never arrived");
            roster.remember("chat", new Chat("p", "plan-1"), person, "@" + person);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError(ex);
        }
    }
}
