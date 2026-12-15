package org.fuin.porelo.app.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import org.fuin.porelo.app.TransportFixture;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.mailbox.TransportDirectory;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Test for {@link TransportSend}, whose whole contract is three exit codes. */
class TransportSendTest {

    private final FakeCommandRunner runner =
            new TransportTestRunner()
                    .answering(
                            "describe", "{" + TransportFixture.SERVICES + "\"scheme\":\"local\"}");

    private TransportDirectory withAdapter(final Path dir) throws IOException {
        final Path transports = dir.resolve("transports");
        Files.createDirectories(transports);
        final Path adapter = org.fuin.porelo.testing.Adapters.file(transports, "local");
        Files.writeString(adapter, TransportFixture.standIn(adapter) + "");
        Files.setPosixFilePermissions(adapter, PosixFilePermissions.fromString("rwx------"));
        return new TransportDirectory(List.of(transports));
    }

    private Mailbox queued(final Path dir) throws IOException {
        final Mailbox mailbox = new Mailbox(dir.resolve("porelo-p-t"));
        mailbox.create();
        final Path active = mailbox.queueActive("local");
        Files.createDirectories(active);
        Files.writeString(active.resolve("m-1.json"), "{\"messageId\":\"m-1\"}");
        Files.writeString(active.resolve("m-1.json.sig"), "-----BEGIN SSH SIGNATURE-----");
        Files.writeString(active.resolve("m-1.json.to"), "/peer/inbound");
        return mailbox;
    }

    @Test
    void aTaskRemovedWhileItsTransportRanGetsNoMailboxAgain(@TempDir final Path dir)
            throws IOException {
        // The task was removed while its transport ran: moving the message to wait for the next
        // try made the mailbox again, and the task's retired name stayed taken.
        final Mailbox mailbox = queued(dir);
        final FakeCommandRunner removing =
                new TransportTestRunner() {
                    @Override
                    public org.fuin.porelo.core.process.CommandResult run(
                            final org.fuin.porelo.core.process.Command command) {
                        if (command.arguments().contains("send")) {
                            try {
                                mailbox.delete(org.fuin.porelo.wire.LimitFactors.DEFAULT);
                            } catch (final IOException ex) {
                                throw new java.io.UncheckedIOException(ex);
                            }
                        }
                        return super.run(command);
                    }
                };
        // Deferred, so the message moves to a queue of the mailbox rather than beside a receipt.
        removing.answering("describe", "{" + TransportFixture.SERVICES + "\"scheme\":\"local\"}");
        removing.failing("send", TransportSend.TEMPORARY, "not now");
        final TransportDirectory transports = withAdapter(dir);

        final Throwable thrown =
                org.assertj.core.api.Assertions.catchThrowable(
                        () ->
                                new TransportSend(
                                                removing,
                                                transports,
                                                org.fuin.porelo.wire.LimitFactors.DEFAULT)
                                        .send(mailbox, "local"));

        assertThat(mailbox.root()).as("no mailbox made again").doesNotExist();
        assertThat(thrown).isInstanceOf(java.nio.file.NoSuchFileException.class);
    }

    @Test
    void aMessageTheTransportTookMovesToSentWithItsReceipt(@TempDir final Path dir)
            throws IOException {
        final Mailbox mailbox = queued(dir);
        runner.answering("send", "{\"delivered\":true}");

        final TransportSend.Result result =
                new TransportSend(
                                runner, withAdapter(dir), org.fuin.porelo.wire.LimitFactors.DEFAULT)
                        .send(mailbox, "local");

        assertThat(result.sent()).containsExactly("m-1.json");
        assertThat(mailbox.sent().resolve("m-1.json")).exists();
        assertThat(mailbox.sent().resolve("m-1.json.sig"))
                .as("the evidence travels with it")
                .exists();
        assertThat(mailbox.sent().resolve("m-1.json.receipt.json"))
                .hasContent("{\"delivered\":true}");
        assertThat(mailbox.queueActive("local")).isEmptyDirectory();
    }

    @Test
    void aTemporaryFailureWaitsAndIsTriedAgain(@TempDir final Path dir) throws IOException {
        final Mailbox mailbox = queued(dir);
        final TransportDirectory transports = withAdapter(dir);
        runner.failing("send", TransportSend.TEMPORARY, "the mailbox is not writable yet");

        final TransportSend.Result first =
                new TransportSend(runner, transports, org.fuin.porelo.wire.LimitFactors.DEFAULT)
                        .send(mailbox, "local");

        assertThat(first.deferred()).containsExactly("m-1.json");
        assertThat(mailbox.queueDeferred("local").resolve("m-1.json")).exists();

        // The next pass finds it again, and this time the far side is there.
        final FakeCommandRunner later =
                new TransportTestRunner()
                        .answering(
                                "describe",
                                "{" + TransportFixture.SERVICES + "\"scheme\":\"local\"}")
                        .answering("send", "{}");
        final TransportSend.Result second =
                new TransportSend(later, transports, org.fuin.porelo.wire.LimitFactors.DEFAULT)
                        .send(mailbox, "local");

        assertThat(second.sent()).containsExactly("m-1.json");
        assertThat(mailbox.queueDeferred("local")).isEmptyDirectory();
    }

    @Test
    void aTransportWhoseDescribeIsRefusedGetsNothingAndLosesNothing(@TempDir final Path dir)
            throws IOException {
        // Harm: a program Porelo does not understand was handed a message, or the message was lost
        // or sent twice once the program was fixed.
        final Mailbox mailbox = queued(dir);
        final TransportDirectory transports = withAdapter(dir);
        final FakeCommandRunner refusing =
                new TransportTestRunner()
                        .answering(
                                "describe",
                                ("{" + TransportFixture.SERVICES + "\"scheme\":\"local\"}")
                                        .replace("\"version\":1", "\"version\":2"))
                        .answering("send", "{}");

        final TransportSend.Result first =
                new TransportSend(refusing, transports, org.fuin.porelo.wire.LimitFactors.DEFAULT)
                        .send(mailbox, "local");

        assertThat(first.sent()).isEmpty();
        assertThat(first.deferred()).containsExactly("m-1.json");
        assertThat(first.waiting()).contains("refused");
        assertThat(refusing.invocations())
                .as("the program was asked what it is and nothing more")
                .noneMatch(command -> command.arguments().contains("send"));
        assertThat(mailbox.queueDeferred("local").resolve("m-1.json")).exists();
        assertThat(mailbox.queueActive("local")).isEmptyDirectory();

        // Fixed, the next pass sends it, once.
        final FakeCommandRunner fixed =
                new TransportTestRunner()
                        .answering(
                                "describe",
                                "{" + TransportFixture.SERVICES + "\"scheme\":\"local\"}")
                        .answering("send", "{}");
        final TransportSend.Result second =
                new TransportSend(fixed, transports, org.fuin.porelo.wire.LimitFactors.DEFAULT)
                        .send(mailbox, "local");

        assertThat(second.sent()).containsExactly("m-1.json");
        assertThat(second.deferred()).isEmpty();
        assertThat(mailbox.queueDeferred("local")).isEmptyDirectory();
    }

    @Test
    void aPermanentFailureIsNotRetried(@TempDir final Path dir) throws IOException {
        final Mailbox mailbox = queued(dir);
        runner.failing("send", 1, "no such destination");

        final TransportSend.Result result =
                new TransportSend(
                                runner, withAdapter(dir), org.fuin.porelo.wire.LimitFactors.DEFAULT)
                        .send(mailbox, "local");

        assertThat(result.refused())
                .singleElement()
                .satisfies(held -> assertThat(held.reason()).contains("no such destination"));
        assertThat(mailbox.hold().resolve("m-1.json")).exists();
        assertThat(mailbox.queueActive("local")).isEmptyDirectory();
        assertThat(mailbox.queueDeferred("local")).doesNotExist();
    }

    @Test
    void aRefusedMessageWithoutASignatureNeverLiesBesideAnOlderOnes(@TempDir final Path dir)
            throws IOException {
        final Mailbox mailbox = queued(dir);
        Files.delete(mailbox.queueActive("local").resolve("m-1.json.sig"));
        Files.writeString(mailbox.hold().resolve("m-1.json.sig"), "an older message's signature");
        runner.failing("send", 1, "no such destination");

        new TransportSend(runner, withAdapter(dir), org.fuin.porelo.wire.LimitFactors.DEFAULT)
                .send(mailbox, "local");

        assertThat(mailbox.hold().resolve("m-1.json")).as("the message is held").exists();
        assertThat(mailbox.hold().resolve("m-1.json.sig"))
                .as("no signature of an older message beside it")
                .doesNotExist();
    }

    @Test
    void aRefusedMessageWithASignatureCarriesItOverAnOlderOne(@TempDir final Path dir)
            throws IOException {
        final Mailbox mailbox = queued(dir);
        Files.writeString(mailbox.hold().resolve("m-1.json.sig"), "an older message's signature");
        runner.failing("send", 1, "no such destination");

        new TransportSend(runner, withAdapter(dir), org.fuin.porelo.wire.LimitFactors.DEFAULT)
                .send(mailbox, "local");

        assertThat(mailbox.hold().resolve("m-1.json.sig"))
                .as("its own signature replaces the older one")
                .hasContent("-----BEGIN SSH SIGNATURE-----");
    }

    /**
     * A machine without the adapter has lost nothing. The message waits, and installing the
     * transport later is what makes the queue move - it is not a refusal, and the sender is not
     * told the peer is gone.
     */
    @Test
    void aTransportThatIsNotInstalledLeavesTheMessageWaiting(@TempDir final Path dir)
            throws IOException {
        final Mailbox mailbox = queued(dir);

        final TransportSend.Result result =
                new TransportSend(
                                runner,
                                new TransportDirectory(List.of(dir.resolve("none"))),
                                org.fuin.porelo.wire.LimitFactors.DEFAULT)
                        .send(mailbox, "local");

        assertThat(result.deferred()).containsExactly("m-1.json");
        assertThat(result.refused()).isEmpty();
        assertThat(mailbox.queueDeferred("local").resolve("m-1.json")).exists();
        assertThat(runner.invocations()).as("nothing was run").isEmpty();
    }

    @Test
    void aTransportThatShowsALineToAPersonIsGivenOneAndOneThatDoesNotIsNot(@TempDir final Path dir)
            throws IOException {

        // A person reading the room saw the message as JSON: the line they read is Porelo's, made
        // here from the checked message alone, and passed only to a transport that says it takes
        // it.
        final Mailbox mailbox = queued(dir);
        runner.answering(
                "describe",
                "{" + TransportFixture.SERVICES + "\"scheme\":\"local\",\"shown\":true}");
        runner.answering("send", "{}");

        new TransportSend(runner, withAdapter(dir), org.fuin.porelo.wire.LimitFactors.DEFAULT)
                .send(mailbox, "local");

        assertThat(runner.lines())
                .filteredOn(line -> line.contains(" send "))
                .singleElement(org.assertj.core.api.InstanceOfAssertFactories.STRING)
                .contains("--shown ");
        assertThat(mailbox.queueActive("local"))
                .as("nothing of it is left behind")
                .isEmptyDirectory();

        final Mailbox other = queued(dir.resolve("other"));
        final FakeCommandRunner plain =
                new TransportTestRunner()
                        .answering(
                                "describe",
                                "{" + TransportFixture.SERVICES + "\"scheme\":\"local\"}")
                        .answering("send", "{}");
        new TransportSend(
                        plain,
                        withAdapter(dir.resolve("other")),
                        org.fuin.porelo.wire.LimitFactors.DEFAULT)
                .send(other, "local");
        assertThat(plain.lines())
                .filteredOn(line -> line.contains(" send "))
                .singleElement(org.assertj.core.api.InstanceOfAssertFactories.STRING)
                .doesNotContain("--shown");
    }

    @Test
    void the_line_a_person_reads_is_the_text_and_nothing_else() {

        // The operator in walk 10, 2026-10-04: "porelo-…-writer to alice:" in front of a direct
        // answer "makes no sense". The account that posts it says who wrote it, and a mention says
        // whom it is for.
        assertThat(
                        TransportSend.shown(
                                """
                {"messageId":"m-1","contextId":"c-1","parts":[{"text":"Hello alice."},{"text":"Second."},
                 {"mediaType":"image/png","data":"iVBOR"}],"metadata":{"kind":"question","from":"alice","to":"alice"}}
                """,
                                "porelo-p-foo"))
                .isEqualTo("Hello alice.\n\nSecond.\n\n[image/png]");
    }

    @Test
    void anAnswerToAPersonsRoomMessageGoesIntoTheRoomMentioningThemAndADirectOneIntoTheirChat(
            @TempDir final Path dir) throws IOException {

        // The operator in walk 10, 2026-10-04: in the room "with the correct @", and "a private
        // answer only when he was written to privately".
        final Mailbox mailbox = queued(dir);
        Files.writeString(
                mailbox.queueActive("local").resolve("m-1.json"),
                "{\"messageId\":\"m-1\",\"metadata\":{\"to\":\"alice\",\"via\":\"room\"}}");
        Files.writeString(mailbox.queueActive("local").resolve("m-1.json.to"), "@alice:localhost");
        Files.writeString(
                mailbox.queueActive("local").resolve("m-2.json"),
                "{\"messageId\":\"m-2\",\"metadata\":{\"to\":\"alice\",\"via\":\"direct\"}}");
        Files.writeString(
                mailbox.queueActive("local").resolve("m-2.json.sig"),
                "-----BEGIN SSH SIGNATURE-----");
        Files.writeString(mailbox.queueActive("local").resolve("m-2.json.to"), "@alice:localhost");
        runner.answering(
                "describe",
                "{" + TransportFixture.SERVICES + "\"scheme\":\"local\",\"mention\":true}");
        runner.answering("send", "{}");

        new TransportSend(
                        runner,
                        withAdapter(dir),
                        (transport, container) ->
                                new TransportSend.Acting(
                                        java.util.Map.of("TOKEN", "t"), "!room:localhost"),
                        org.fuin.porelo.wire.LimitFactors.DEFAULT)
                .send(mailbox, "local");

        final java.util.List<String> sends =
                runner.invocations().stream()
                        .map(command -> command.arguments())
                        .filter(arguments -> arguments.contains("send"))
                        .map(arguments -> String.join(" ", arguments))
                        .toList();
        assertThat(sends)
                .anySatisfy(
                        line ->
                                assertThat(line)
                                        .contains("m-1.json.sig --to !room:localhost")
                                        .contains("--mention @alice:localhost"));
        assertThat(sends)
                .anySatisfy(
                        line ->
                                assertThat(line)
                                        .contains("m-2.json.sig --to @alice:localhost")
                                        .doesNotContain("--mention"));
    }

    @Test
    void aMessageToATaskInTheRoomMentionsItsAccountWhereTheTransportTakesAMention(
            @TempDir final Path dir) throws IOException {
        final Mailbox mailbox = queued(dir);
        Files.writeString(
                mailbox.queueActive("local").resolve("m-1.json"),
                "{\"messageId\":\"m-1\",\"metadata\":{\"to\":\"review\"}}");
        Files.writeString(mailbox.queueActive("local").resolve("m-1.json.to"), "");
        runner.answering(
                "describe",
                "{"
                        + TransportFixture.SERVICES
                        + "\"scheme\":\"local\",\"shown\":true,\"mention\":true}");
        runner.answering("send", "{}");

        new TransportSend(
                        runner,
                        withAdapter(dir),
                        (transport, container) ->
                                new TransportSend.Acting(
                                        java.util.Map.of("TOKEN", "t"),
                                        "!room:localhost",
                                        java.util.Map.of("review", "@porelo-p-review:localhost")),
                        org.fuin.porelo.wire.LimitFactors.DEFAULT)
                .send(mailbox, "local");

        assertThat(runner.only(" send ").arguments())
                .containsSubsequence("--mention", "@porelo-p-review:localhost");
    }

    @Test
    void aMessageToAPersonGoesToThemAndOneToTheRoomToTheRoom(@TempDir final Path dir)
            throws IOException {

        // A direct chat (2026-10-04): the room is what the task acts in, and a person is a
        // destination of their own, which the host queued from the project's peer; an empty one is
        // the room's.
        final Mailbox mailbox = queued(dir);
        Files.writeString(
                mailbox.queueActive("local").resolve("m-1.json"),
                "{\"messageId\":\"m-1\",\"metadata\":{\"via\":\"direct\"}}");
        Files.writeString(mailbox.queueActive("local").resolve("m-1.json.to"), "@alice:localhost");
        Files.writeString(
                mailbox.queueActive("local").resolve("m-2.json"), "{\"messageId\":\"m-2\"}");
        Files.writeString(
                mailbox.queueActive("local").resolve("m-2.json.sig"),
                "-----BEGIN SSH SIGNATURE-----");
        Files.writeString(mailbox.queueActive("local").resolve("m-2.json.to"), "");
        runner.answering("send", "{}");

        new TransportSend(
                        runner,
                        withAdapter(dir),
                        (transport, container) ->
                                new TransportSend.Acting(
                                        java.util.Map.of("TOKEN", "t"), "!room:localhost"),
                        org.fuin.porelo.wire.LimitFactors.DEFAULT)
                .send(mailbox, "local");

        assertThat(runner.invocations())
                .filteredOn(command -> command.arguments().contains("send"))
                .extracting(
                        command -> command.arguments().get(command.arguments().indexOf("--to") + 1))
                .containsExactlyInAnyOrder("@alice:localhost", "!room:localhost");
    }

    @Test
    void aTasksSecretGoesOnTheInputOfATransportTakingItSoAndNeverIntoItsEnvironment(
            @TempDir final Path dir) throws IOException {

        // In the environment, any process of the account reads it from /proc while it runs.
        final Mailbox mailbox = queued(dir);
        runner.answering(
                "describe",
                "{" + TransportFixture.SERVICES + "\"scheme\":\"local\",\"secrets\":\"input\"}");
        runner.answering("send", "{}");

        new TransportSend(
                        runner,
                        withAdapter(dir),
                        (transport, container) ->
                                new TransportSend.Acting(
                                        java.util.Map.of("TOKEN", "task-secret-1234"),
                                        "!room:localhost",
                                        java.util.Map.of()),
                        org.fuin.porelo.wire.LimitFactors.DEFAULT)
                .send(mailbox, "local");

        final org.fuin.porelo.core.process.Command sent = runner.only(" send ");
        assertThat(sent.environment()).doesNotContainKey("TOKEN");
        assertThat(sent.input()).isEqualTo("{\"secrets\":{\"TOKEN\":\"task-secret-1234\"}}");
    }

    @Test
    void aPassOverTwoProjectsDeliversTheOthersMessageWhenOneProjectsReachDoesNotResolve(
            @TempDir final Path dir) throws IOException {
        // Harm: one project's DNS outage ended the pass, and no project's message left.
        final FakeCommandRunner resolving =
                new TransportTestRunner() {
                    @Override
                    public TransportFence.Resolver resolver() {
                        return name -> {
                            if ("gone.example".equals(name))
                                throw new java.net.UnknownHostException(name);
                            return new java.net.InetAddress[] {
                                java.net.InetAddress.ofLiteral("192.0.2.10")
                            };
                        };
                    }
                };
        resolving.answering("describe", "{" + TransportFixture.SERVICES + "\"scheme\":\"local\"}");
        resolving.answering("send", "{}");
        final Mailbox gone = queuedFor(dir, "porelo-p-t", "m-1.json", "m-2.json");
        final Mailbox other = queuedFor(dir, "porelo-q-t", "m-3.json");
        final TransportSend send =
                new TransportSend(
                        resolving,
                        withAdapter(dir),
                        (transport, container) ->
                                new TransportSend.Acting(
                                        java.util.Map.of("TOKEN", "t"),
                                        null,
                                        java.util.Map.of(),
                                        List.of(
                                                "porelo-p-t".equals(container)
                                                        ? "gone.example"
                                                        : "chat.example"),
                                        false),
                        org.fuin.porelo.wire.LimitFactors.DEFAULT);

        final TransportSend.Result first = send.send(gone, "local");
        final TransportSend.Result second = send.send(other, "local");

        assertThat(second.sent())
                .as("the other project's message left")
                .containsExactly("m-3.json");
        assertThat(other.sent().resolve("m-3.json")).as("it moved to sent").exists();
        assertThat(first.deferred())
                .as("every message of the project whose reach does not resolve waits")
                .containsExactly("m-1.json", "m-2.json");
        assertThat(gone.queueDeferred("local").resolve("m-2.json.sig"))
                .as("nothing is lost: the message waits with its signature")
                .exists();
        assertThat(gone.queueDeferred("local").resolve("m-1.json"))
                .as("the message whose verb was refused waits too, in order")
                .exists();
        assertThat(gone.queueActive("local").resolve("m-1.json"))
                .as("and is no longer in the active queue")
                .doesNotExist();
        assertThat(first.waiting())
                .as("why it waits is said once, naming the reach")
                .contains("gone.example");
        assertThat(resolving.invocations())
                .as("only the other project's message was handed to its transport")
                .filteredOn(command -> command.describe().contains(" send "))
                .hasSize(1);
    }

    @Test
    void aPassWhosePastaIsMissingKeepsEveryProjectsMessagesWaitingAndGoesOn(@TempDir final Path dir)
            throws IOException {
        // Harm: a missing namespace helper ended the pass with the first project's message.
        final FakeCommandRunner missing =
                new TransportTestRunner() {
                    @Override
                    public java.util.function.Function<String, Path> programs() {
                        return name -> {
                            if ("pasta".equals(name))
                                throw new java.io.UncheckedIOException(
                                        new IOException("pasta is missing"));
                            return Path.of("/usr/bin", name);
                        };
                    }
                };
        missing.answering("send", "{}");
        final Mailbox first = queuedFor(dir, "porelo-p-t", "m-1.json");
        final Mailbox second = queuedFor(dir, "porelo-q-t", "m-2.json");
        final TransportSend send =
                new TransportSend(
                        missing,
                        withAdapter(dir),
                        (transport, container) ->
                                new TransportSend.Acting(
                                        java.util.Map.of("TOKEN", "t"),
                                        null,
                                        java.util.Map.of(),
                                        List.of("chat.example"),
                                        false),
                        org.fuin.porelo.wire.LimitFactors.DEFAULT);

        final TransportSend.Result one = send.send(first, "local");
        final TransportSend.Result two = send.send(second, "local");

        assertThat(List.of(one.deferred(), two.deferred()))
                .as("each project's message waits for the next pass")
                .containsExactly(List.of("m-1.json"), List.of("m-2.json"));
        assertThat(first.queueDeferred("local").resolve("m-1.json"))
                .as("nothing is lost in the first project")
                .exists();
        assertThat(second.queueDeferred("local").resolve("m-2.json"))
                .as("nothing is lost in the second")
                .exists();
        assertThat(List.of(one.waiting(), two.waiting()))
                .as("each says why it waits, naming the missing helper")
                .allSatisfy(waiting -> assertThat(waiting).contains("pasta"));
        assertThat(missing.invocations())
                .as("nothing ran unfenced")
                .noneMatch(command -> command.describe().contains(" send "));
    }

    private Mailbox queuedFor(final Path dir, final String container, final String... names)
            throws IOException {
        final Mailbox mailbox = new Mailbox(dir.resolve(container));
        mailbox.create();
        final Path active = mailbox.queueActive("local");
        Files.createDirectories(active);
        for (final String name : names) {
            Files.writeString(active.resolve(name), "{\"messageId\":\"" + name + "\"}");
            Files.writeString(active.resolve(name + ".sig"), "-----BEGIN SSH SIGNATURE-----");
            Files.writeString(active.resolve(name + ".to"), "/peer/inbound");
        }
        return mailbox;
    }
}
