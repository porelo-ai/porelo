package org.fuin.porelo.app.messaging.parts;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.app.TransportFixture;
import org.fuin.porelo.app.account.VaultEntries;
import org.fuin.porelo.app.kernel.TaskIdentity;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.mailbox.TransportDirectory;
import org.fuin.porelo.app.messaging.Chat;
import org.fuin.porelo.app.messaging.MessagingParts;
import org.fuin.porelo.app.messaging.TransportConversations;
import org.fuin.porelo.app.messaging.TransportLifecycle;
import org.fuin.porelo.app.messaging.TransportTestRunner;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.VaultFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Drives the conversations through parts made of fakes, from outside their package. */
class TransportConversationsPartsTest {

    private static final String SCHEME = "room";

    private static final String PROJECT = "web";

    private static final String ONE = "porelo-web-one";

    private static final String TWO = "porelo-web-two";

    @TempDir Path dir;

    private final AtomicInteger dropped = new AtomicInteger();

    private final TransportTestRunner runner = new TransportTestRunner();

    @Test
    void aLockedConversationDropsWhatWasDecryptedAndPollsNothing() {
        final VaultEntries cache =
                entries(
                        () -> {
                            throw new AssertionError("a locked vault must never be read");
                        });
        final var lifecycle =
                PartsFakes.lifecycle(dir, Optional::empty, cache, runner, programs(), tasks());
        final var conversations =
                MessagingParts.conversations(
                        new TransportConversations.Parts(lifecycle, project -> true, () -> 7),
                        adapters());

        final var outcome = conversations.pass(List.of(member(dir.resolve("mailbox"))));

        assertThat(dropped.get())
                .as("the lock drops the shared decrypted entries, once for the one conversation")
                .isEqualTo(1);
        assertThat(outcome.handed()).as("nothing delivered without an unlocked account").isEmpty();
        assertThat(outcome.marked()).as("nothing acknowledged without delivery").isEmpty();
        assertThat(runner.invocations()).as("no transport is asked while locked").isEmpty();
    }

    @ParameterizedTest(name = "offline: {0}")
    @ValueSource(booleans = {false, true})
    void anUnlockedSendActsWithWhatItsPartsDecide(final boolean offline) throws Exception {
        final TransportConversations conversations = unlocked(offline, 7);

        final var acting = conversations.acting(SCHEME, new Chat(PROJECT, "plan-1"), ONE);

        assertThat(acting).as("the task holds an account").isNotNull();
        assertThat(acting.loopbackOnly())
                .as("whether the project is offline, as its part decides")
                .isEqualTo(offline);
        assertThat(acting.environment()).as("the task's own secrets").containsEntry("TASK", "t-1");
        assertThat(acting.accounts())
                .as("each verified task by its container and by the task name its identity gives")
                .containsEntry(TWO, "@two")
                .containsEntry("two", "@two")
                .doesNotContainKey("porelo-web-stranger");
    }

    @ParameterizedTest(name = "asked about for {0} days")
    @ValueSource(ints = {7, 14})
    void anUnlockedPassAsksAboutAReceiptOnlyWithinTheDaysItsPartGives(final int days)
            throws Exception {
        runner.answering(
                "describe",
                "{"
                        + TransportFixture.SERVICES
                        + "\"scheme\":\"room\",\"poll\":true,\"confirms\":\"read\"}");
        runner.answering(" receipt ", "{\"state\":\"read\",\"at\":\"2026-09-30T08:00:00Z\"}");
        final TransportConversations conversations = unlocked(false, days);
        final Mailbox mailbox = new Mailbox(dir.resolve("mail").resolve(ONE));
        mailbox.create();
        Files.writeString(
                mailbox.sent().resolve("m-1.json"),
                "{\"messageId\":\"m-1\",\"metadata\":{\"to\":\"two\"}}");
        final Path receipt =
                Files.writeString(
                        mailbox.sent().resolve("m-1.json.receipt.json"), "{\"reference\":\"$e1\"}");
        Files.setLastModifiedTime(
                receipt,
                java.nio.file.attribute.FileTime.from(Instant.now().minus(Duration.ofDays(10))));

        conversations.pass(List.of(member(mailbox.root())));

        final List<String> asked =
                runner.invocations().stream()
                        .filter(each -> each.arguments().contains("receipt"))
                        .map(each -> String.join(" ", each.arguments()))
                        .toList();
        if (days == 14) {
            assertThat(asked)
                    .as(
                            "a ten-day-old message is asked about within 14 days, by the address"
                                    + " of the task its recipient names")
                    .singleElement()
                    .asString()
                    .contains("receipt $e1 --by @two");
        } else {
            assertThat(asked).as("and not within the 7 days of every default").isEmpty();
        }
    }

    /** Conversations whose vault is open and holds the project's and the task's accounts. */
    private TransportConversations unlocked(final boolean offline, final int days)
            throws Exception {
        Files.writeString(dir.resolve("vault.bin"), "stand-in");
        final VaultEntries cache =
                entries(
                        () ->
                                Map.of(
                                        "transport/room/project/web/plan-1",
                                        VaultEntry.of("{\"POLLER\":\"p-1\"}"),
                                        "transport/room/task/" + ONE,
                                        VaultEntry.of("{\"TASK\":\"t-1\"}")));
        final var lifecycle =
                PartsFakes.lifecycle(
                        dir,
                        () -> Optional.of(VaultFile.Opener.passphrase("echo marker".toCharArray())),
                        cache,
                        runner,
                        programs(),
                        tasks());
        final Path state = lifecycle.paths().get().xdg().state().resolve("transport/room");
        Files.createDirectories(state.resolve("chats/web"));
        Files.createDirectories(state.resolve("addresses/web"));
        Files.writeString(
                state.resolve("chats/web/plan-1.json"),
                "{\"conversation\":\"!r\",\"reaches\":[\"127.0.0.1\"]}");
        Files.writeString(
                state.resolve("addresses/web/plan-1.json"),
                "{\""
                        + ONE
                        + "\":\"@one\",\""
                        + TWO
                        + "\":\"@two\",\"porelo-web-stranger\":\"@stranger\"}");
        return MessagingParts.conversations(
                new TransportConversations.Parts(
                        lifecycle, project -> offline && PROJECT.equals(project), () -> days),
                adapters());
    }

    /** The tasks of the project as their identities verify them; a stranger is none of them. */
    private static TransportLifecycle.Recipients tasks() {
        return (name, project) ->
                switch (name) {
                    case ONE, "one" -> found("one", ONE);
                    case TWO, "two" -> found("two", TWO);
                    default -> new TaskIdentities.Refused(TaskIdentities.Reason.MISSING, name, "");
                };
    }

    private static TaskIdentities.Result found(final String task, final String container) {
        return new TaskIdentities.Found(
                new TaskIdentity(
                        TaskIdentity.Format.ENCODED, PROJECT, task, container, "recorded"));
    }

    private static java.util.function.Function<String, Path> programs() {
        return name -> Path.of("/usr/bin", name);
    }

    private TransportDirectory adapters() {
        final Path adapter = org.fuin.porelo.testing.Adapters.file(dir.resolve("adapters"), SCHEME);
        return new TransportDirectory(List.of()) {
            @Override
            public Path find(final String scheme) {
                return SCHEME.equals(scheme) ? adapter : null;
            }
        };
    }

    private static TransportConversations.Member member(final Path mailbox) {
        return new TransportConversations.Member(
                ONE, new Mailbox(mailbox), new Chat(PROJECT, "plan-1"), SCHEME, null, "one");
    }

    /** Decrypted entries as the given reader says, counting each drop. */
    private VaultEntries entries(final java.util.function.Supplier<Map<String, VaultEntry>> held) {
        return new VaultEntries() {
            @Override
            public Map<String, VaultEntry> read(final VaultFile file, final VaultFile.Opener o) {
                return held.get();
            }

            @Override
            public void drop() {
                dropped.incrementAndGet();
            }

            @Override
            public void hold() {}

            @Override
            public String counted() {
                return "";
            }
        };
    }
}
