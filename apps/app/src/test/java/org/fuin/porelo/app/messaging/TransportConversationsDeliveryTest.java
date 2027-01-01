package org.fuin.porelo.app.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.LegacyTaskFixture;
import org.fuin.porelo.app.TransportFixture;
import org.fuin.porelo.app.account.AccountConfig;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.mailbox.MailboxSeams;
import org.fuin.porelo.app.mailbox.TransportDirectory;
import org.fuin.porelo.app.taskstate.TaskProtection;
import org.fuin.porelo.app.testsupport.TransportLogin;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.KernelKeyring;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Scenarios sharing the same command fixture. */
@org.junit.jupiter.api.extension.ExtendWith(TransportLogin.class)
class TransportConversationsDeliveryTest extends TransportConversationsSupport {

    @Test
    void aTaskIsShownInTheRoomByItsOwnNameWhateverAgentRunsIt() throws Exception {
        // Shown by its agent's name, a line headed "Agent Fix-Login:" reaches nobody and the
        // person cannot tell two tasks of one agent apart.
        final TransportLifecycle lifecycle = room();

        lifecycle.enroll("room", new Chat("p", "plan-1"), "porelo-p-fix-login", "scout", Map.of());

        assertThat(shown())
                .as("the room shows the task by its own name")
                .containsExactly("Agent Fix-Login");
    }

    @Test
    void twoTasksOfOneAgentAreEachShownByTheirOwnNameOnEveryEnroll() throws Exception {
        // Two tasks of one agent shown alike would each take the other's words as their own.
        final TransportLifecycle lifecycle = room();

        lifecycle.enroll("room", new Chat("p", "plan-1"), "porelo-p-scout", "scout", Map.of());
        lifecycle.enroll("room", new Chat("p", "plan-1"), "porelo-p-fix", "scout", Map.of());
        lifecycle.enroll("room", new Chat("p", "plan-1"), "porelo-p-scout", "scout", Map.of());
        lifecycle.enroll("room", new Chat("p", "plan-1"), "porelo-p-fix", "scout", Map.of());

        assertThat(shown())
                .as("each keeps its own name on every enroll")
                .containsExactly("Agent Scout", "Agent Fix", "Agent Scout", "Agent Fix");
    }

    @Test
    void aTaskWhoseOwnNameAnotherHoldsIsShownWithItsAgentInBracketsUntilThatTaskIsRetired()
            throws Exception {
        // Handed on while the task holding it is still enrolled, a name would reach two tasks.
        final TransportLifecycle lifecycle = room();
        holding(Map.of("porelo-p-a", "Agent B", "porelo-p-c", "Agent D"));

        lifecycle.enroll("room", new Chat("p", "plan-1"), "porelo-p-b", "scout", Map.of());
        lifecycle.retire("room", new Chat("p", "plan-1"), "porelo-p-c", Map.of());
        lifecycle.enroll("room", new Chat("p", "plan-1"), "porelo-p-d", "scout", Map.of());

        assertThat(shown())
                .as("held by an enrolled task it is not given; retired, it is free again")
                .containsExactly("Agent B (Scout)", "Agent D");
    }

    @Test
    void aTaskEnrolledBeforeNamesWereKeptHoldsTheNameItWasShownByUntilItIsRetired()
            throws Exception {
        // Its room still shows it as "Agent Scout": a task outside the project's form, shown by
        // its agent, given that name too would share it.
        final TransportLifecycle lifecycle = room();
        final Path file =
                context().paths().xdg().state().resolve("transport/room/addresses/p/plan-1.json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "{\"porelo-p-scout\":\"@porelo-p-scout\"}");

        lifecycle.enroll("room", new Chat("p", "plan-1"), "custom-box", "scout", Map.of());
        lifecycle.retire("room", new Chat("p", "plan-1"), "porelo-p-scout", Map.of());
        lifecycle.enroll("room", new Chat("p", "plan-1"), "other-box", "scout", Map.of());

        assertThat(shown())
                .as("held by the earlier task while it is enrolled, free once it is retired")
                .containsExactly("Agent Scout (custom-box)", "Agent Scout");
    }

    @Test
    void aHeldNameAnotherTaskHoldsTooIsNotKept() throws Exception {
        // Kept unchecked, an earlier task's name that a later one was shown by reaches both.
        final TransportLifecycle lifecycle = room();
        holding(Map.of("porelo-p-x", "Agent Pi"));
        final Path file =
                context().paths().xdg().state().resolve("transport/room/addresses/p/plan-1.json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "{\"porelo-p-pi\":\"@porelo-p-pi\"}");

        lifecycle.enroll("room", new Chat("p", "plan-1"), "porelo-p-pi", "kestrel", Map.of());

        assertThat(shown()).containsExactly("Agent Pi (Kestrel)");
    }

    @Test
    void aTaskNamedAfterItsAgentKeepsTheNameItIsGivenNow() throws Exception {
        // Given up on every enroll, the name of a task called as its agent changed back and forth.
        final TransportLifecycle lifecycle = room();
        holding(Map.of("porelo-p-fix", "Agent Scout", "porelo-p-scout", "Agent Scout (scout)"));

        lifecycle.enroll("room", new Chat("p", "plan-1"), "porelo-p-scout", "scout", Map.of());
        lifecycle.enroll("room", new Chat("p", "plan-1"), "porelo-p-fix", "scout", Map.of());
        lifecycle.enroll("room", new Chat("p", "plan-1"), "porelo-p-scout", "scout", Map.of());

        assertThat(shown())
                .containsExactly("Agent Scout (Scout)", "Agent Fix", "Agent Scout (Scout)");
    }

    @Test
    void aNameHeldInTheAgentsFormIsGivenUpForTheTasksOwn() throws Exception {
        // Kept, a task named before the room showed tasks by their own names would stay "Agent
        // Scout (fix)", and a line headed "Agent Fix:" would never reach it.
        final TransportLifecycle lifecycle = room();
        holding(Map.of("porelo-p-main", "Agent Scout", "porelo-p-fix", "Agent Scout (fix)"));

        lifecycle.enroll("room", new Chat("p", "plan-1"), "porelo-p-main", "scout", Map.of());
        lifecycle.enroll("room", new Chat("p", "plan-1"), "porelo-p-fix", "scout", Map.of());

        assertThat(shown()).containsExactly("Agent Main", "Agent Fix");
    }

    @Test
    void aNameHeldInAnotherFormIsKept() throws Exception {
        // A name the room shows a task by that is not its agent's form was chosen for it; renamed,
        // the persons' lines to it would reach nobody.
        final TransportLifecycle lifecycle = room();
        holding(Map.of("porelo-p-x", "Agent Pi", "porelo-p-y", "Agent Scout (Reviewer)"));

        lifecycle.enroll("room", new Chat("p", "plan-1"), "porelo-p-x", "scout", Map.of());
        lifecycle.enroll("room", new Chat("p", "plan-1"), "porelo-p-y", "scout", Map.of());

        assertThat(shown()).containsExactly("Agent Pi", "Agent Scout (Reviewer)");
    }

    @Test
    void tasksWithLongNamesAlikeAreEachShownByANameOfTheirOwn() throws Exception {
        // Two long names alike once cut to one, and the second was given no name and the room
        // showed
        // its account.
        final TransportLifecycle lifecycle = room();
        final String base = "feature-authentication-oauth-token-refresh-handling-v";

        lifecycle.enroll("room", new Chat("p", "plan-1"), "porelo-p-main", "scout", Map.of());
        lifecycle.enroll(
                "room", new Chat("p", "plan-1"), "porelo-p-" + base + "1", "scout", Map.of());
        lifecycle.enroll(
                "room", new Chat("p", "plan-1"), "porelo-p-" + base + "2", "scout", Map.of());
        lifecycle.enroll(
                "room", new Chat("p", "plan-1"), "porelo-p-" + base + "3", "scout", Map.of());

        assertThat(shown())
                .as("every task is handed a name, none twice, each within 64")
                .hasSize(4)
                .doesNotContain("")
                .doesNotHaveDuplicates()
                .allSatisfy(name -> assertThat(name).hasSizeLessThanOrEqualTo(64));
    }

    @Test
    void tasksOfOneAgentEnrolledAtOnceAreEachGivenANameNoOtherHolds() throws Exception {
        Assumptions.assumeTrue(
                KernelKeyring.available(),
                "no kernel keyring here: libkeyutils is missing or the kernel refuses it");
        // Each start that chose its name before another recorded one took "Agent Scout" too: tasks
        // outside the project's form all want their agent's name.
        final int tasks = 6;
        final List<String> displays =
                java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        final org.fuin.porelo.core.process.CommandRunner enrolling =
                command -> {
                    final List<String> arguments = command.arguments();
                    if (arguments.contains("describe")) {
                        return new org.fuin.porelo.core.process.CommandResult(
                                command,
                                0,
                                "{"
                                        + TransportFixture.named(command)
                                        + "\"scheme\":\"room\",\"display\":true,"
                                        + "\"conversations\":true,\"lifecycle\":[\"setup\",\"enroll\"]}",
                                "");
                    }
                    if (!arguments.contains("enroll")) {
                        return new org.fuin.porelo.core.process.CommandResult(command, 0, "", "");
                    }
                    displays.add(arguments.get(arguments.indexOf("--display") + 1));
                    try {
                        // As slow as a transport that makes an account, so the starts overlap.
                        Thread.sleep(150);
                    } catch (final InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                    final String task = arguments.get(arguments.indexOf("--task") + 1);
                    return new org.fuin.porelo.core.process.CommandResult(
                            command, 0, "{\"address\":\"@" + task + "\"}", "");
                };
        final PoreloContext context = context(enrolling);
        final KernelKeyring keyring = new KernelKeyring(context.paths().vault().vaultKeyringKey());
        context.vaultEntries().hold();
        try {
            Files.createDirectories(context.vault().path().getParent());
            emptyVault(context);
            keyring.store(PASSPHRASE);
            final TransportLifecycle lifecycle =
                    TransportLifecycle.of(
                            TransportLifecycle.Parts.of(context),
                            TransportDirectory.of(context.paths().messaging()));
            final List<Throwable> failed =
                    java.util.Collections.synchronizedList(new java.util.ArrayList<>());
            final List<Thread> starts =
                    java.util.stream.IntStream.range(0, tasks)
                            .mapToObj(
                                    n ->
                                            Thread.ofPlatform()
                                                    .start(
                                                            () -> {
                                                                try {
                                                                    lifecycle.enroll(
                                                                            "room",
                                                                            new Chat("p", "plan-1"),
                                                                            "custom-t" + n,
                                                                            "scout",
                                                                            Map.of());
                                                                } catch (final Exception ex) {
                                                                    failed.add(ex);
                                                                }
                                                            }))
                            .toList();
            for (final Thread start : starts) {
                start.join(java.time.Duration.ofSeconds(30));
            }

            assertThat(failed).as("every enroll ran").isEmpty();
            assertThat(displays)
                    .as("no two tasks were handed one name, however their starts overlapped")
                    .hasSize(tasks)
                    .doesNotHaveDuplicates();
        } finally {
            keyring.forget();
        }
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "Agent Scout",
                "agent scout",
                "AGENT-Scout",
                " Agent\u00a0Scout",
                "agent-scout",
                "\u200bAgent Scout",
                "Agent\u200bScout",
                "Agent\tScout",
                "\uff21\uff47\uff45\uff4e\uff54 Scout",
                "agent",
                "Agent_Scout",
                "agent.scout"
            })
    void aPersonCannotJoinUnderANameTheRoomShowsForATask(final String name) throws Exception {
        // A person shown as "Agent Scout" would be read as the task's own words.
        final PoreloContext context = removalContext("guarded", false);
        final int before = runner.invocations().size();

        final TransportLifecycle lifecycle =
                TransportLifecycle.of(
                        TransportLifecycle.Parts.of(context),
                        TransportDirectory.of(context.paths().messaging()));

        final TalkReply reply = talk(context, "join", "-p", "p", "--conversation", "plan-1", name);
        assertThat(reply.code()).as("refused as a person: %s", reply.err()).isNotZero();
        assertThatThrownBy(() -> lifecycle.join("room", new Chat("p", "plan-1"), name, Map.of()))
                .as("the transport's join refuses it, whoever calls it")
                .isInstanceOf(TransportLifecycle.Refused.class);
        assertThat(runner.invocations().subList(before, runner.invocations().size()))
                .as("the transport's join never ran for the refused name")
                .noneMatch(command -> command.arguments().contains("join"));
    }

    @Test
    void aTransportThatShowsNoNameIsGivenNone() throws Exception {
        runner.answering(
                "describe",
                "{"
                        + TransportFixture.SERVICES
                        + "\"scheme\":\"room\",\"poll\":true,\"conversations\":true,\"lifecycle\":[\"setup\",\"enroll\"]}");
        runner.answering(
                "setup",
                "{\"account\":{\"ADMIN\":\"a-1\"},\"secrets\":{\"POLLER\":\"p-1\"},\"conversation\":\"!room-p\",\"reaches\":[\"127.0.0.1\"]}");
        runner.answering("enroll", "{\"secrets\":{\"TASK\":\"t-1\"}}");
        final PoreloContext context = context().asking(prompt -> PASSPHRASE.clone());
        Files.createDirectories(context.vault().path().getParent());
        emptyVault(context);
        context.openerAsking(false, new java.io.PrintWriter(java.io.Writer.nullWriter()));
        final TransportLifecycle lifecycle =
                TransportLifecycle.of(
                        TransportLifecycle.Parts.of(context),
                        TransportDirectory.of(context.paths().messaging()));
        lifecycle.setup("room", new Chat("p", "plan-1"), Map.of());

        lifecycle.enroll("room", new Chat("p", "plan-1"), "porelo-p-unit", Map.of());

        assertThat(runner.invocations())
                .filteredOn(command -> command.arguments().contains("enroll"))
                .singleElement()
                .satisfies(command -> assertThat(command.arguments()).doesNotContain("--display"));
    }

    @Test
    void aPassOverTwoProjectsHandsOutTheOthersArrivalWhenOneProjectsReachDoesNotResolve()
            throws Exception {
        // Harm: one project's DNS outage ended the pass, and no project's conversation was read.
        final FakeCommandRunner refusing =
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
        final PoreloContext context = twoProjects(refusing);
        final Path savedP =
                context.paths().xdg().state().resolve("transport/room/chats/p/plan-1.json");
        Files.writeString(savedP, Files.readString(savedP).replace("127.0.0.1", "gone.example"));
        final Path inboundP = arrival(context, "p");
        final Path inboundQ = arrival(context, "q");
        final Mailbox reviewP = mailbox("porelo-p-review");
        final Mailbox reviewQ = mailbox("porelo-q-review");

        final TransportConversations.Outcome outcome =
                new TransportConversations(
                                TransportConversations.Parts.of(context),
                                TransportDirectory.of(context.paths().messaging()))
                        .pass(
                                List.of(
                                        member("porelo-p-review", reviewP, "p", "room"),
                                        member("porelo-q-review", reviewQ, "q", "room")));

        assertThat(outcome.handed())
                .as("the other project's arrival reached its task; said: %s", outcome.failures())
                .containsEntry("q-arrival.json", "porelo-q-review")
                .doesNotContainKey("p-arrival.json");
        assertThat(inboundP.resolve("p-arrival.json"))
                .as("the refused project's arrival waits for the next pass")
                .exists();
        assertThat(inboundQ.resolve("q-arrival.json")).as("the handed one is gone").doesNotExist();
        assertThat(outcome.failures())
                .as("the refusal is recorded for that project alone")
                .singleElement()
                .satisfies(said -> assertThat(said).contains("gone.example"));
    }

    @Test
    void aPassWhosePastaIsMissingRecordsEachProjectsRefusalAndGoesOn() throws Exception {
        // Harm: a missing namespace helper ended the pass at its first project.
        final java.util.concurrent.atomic.AtomicBoolean gone =
                new java.util.concurrent.atomic.AtomicBoolean();
        final FakeCommandRunner missing =
                new TransportTestRunner() {
                    @Override
                    public java.util.function.Function<String, Path> programs() {
                        return name -> {
                            if (gone.get() && "pasta".equals(name))
                                throw new java.io.UncheckedIOException(
                                        new IOException("pasta is missing"));
                            return Path.of("/usr/bin", name);
                        };
                    }
                };
        final PoreloContext context = twoProjects(missing);
        final Path inboundP = arrival(context, "p");
        final Path inboundQ = arrival(context, "q");
        gone.set(true);

        final TransportConversations.Outcome outcome =
                new TransportConversations(
                                TransportConversations.Parts.of(context),
                                TransportDirectory.of(context.paths().messaging()))
                        .pass(
                                List.of(
                                        member(
                                                "porelo-p-review",
                                                mailbox("porelo-p-review"),
                                                "p",
                                                "room"),
                                        member(
                                                "porelo-q-review",
                                                mailbox("porelo-q-review"),
                                                "q",
                                                "room")));

        assertThat(outcome.failures())
                .as("each project's refusal is recorded, the second after the first")
                .hasSize(2)
                .allSatisfy(said -> assertThat(said).contains("pasta"));
        assertThat(List.of(inboundP.resolve("p-arrival.json"), inboundQ.resolve("q-arrival.json")))
                .as("nothing that arrived is lost")
                .allSatisfy(arrival -> assertThat(arrival).exists());
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.MethodSource("namedTaskRecipients")
    void whatArrivesGoesOnlyToTheTaskItNamesAndNothingIsKept(final Object to) throws IOException {
        // Waking an unaddressed task wastes its work and can start a loop of unwanted answers.
        final Mailbox review = mailbox("porelo-p-review");
        final Mailbox build = mailbox("porelo-p-build");
        final Mailbox writer = mailbox("porelo-p-writer");
        final Path inbound = Files.createDirectories(dir.resolve("inbound"));
        message(inbound, "$a.json", to);
        Files.writeString(inbound.resolve("$a.json.sender"), "@writer");
        final byte[] original = Files.readAllBytes(inbound.resolve("$a.json"));
        final Map<String, String> handed = new LinkedHashMap<>();
        final List<String> said = new java.util.ArrayList<>();

        final int dropped =
                TransportConversations.handOut(
                        inbound,
                        List.of(
                                member("porelo-p-review", review, "p", "room"),
                                member("porelo-p-build", build, "p", "room"),
                                member("porelo-p-writer", writer, "p", "room")),
                        Map.of("porelo-p-writer", "@writer"),
                        Map.of(),
                        handed,
                        said);

        assertThat(build.inbound().resolve("$a.json"))
                .as("an unaddressed task receives nothing")
                .doesNotExist();
        assertThat(writer.inbound().resolve("$a.json"))
                .as("the sender receives nothing back")
                .doesNotExist();
        assertThat(Files.readAllBytes(review.inbound().resolve("$a.json")))
                .as("the named task gets the original signed bytes")
                .isEqualTo(original);
        assertThat(review.inbound().resolve("$a.json.sig"))
                .as("the signature travels with the message")
                .hasContent("sig");
        assertThat(handed)
                .as("only the named task is handed the message")
                .containsExactlyEntriesOf(Map.of("$a.json", "porelo-p-review"));
        assertThat(dropped).as("the named task is here").isZero();
        assertThat(said).as("no answer or diagnostic is added").isEmpty();
        assertThat(inbound).as("the message and its companions are consumed").isEmptyDirectory();
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.MethodSource("otherRecipients")
    void aTasksMessageNamingNobodyHereReachesNoTaskSilently(final Object to) throws IOException {
        // A foreign or inexact recipient must not leak a message into an unrelated task's mailbox.
        final Mailbox review = mailbox("porelo-p-review");
        final Mailbox build = mailbox("porelo-p-build");
        final Path inbound = Files.createDirectories(dir.resolve("inbound"));
        message(inbound, "$a.json", to);
        final Map<String, String> handed = new LinkedHashMap<>();
        final List<String> said = new java.util.ArrayList<>();

        TransportConversations.handOut(
                inbound,
                List.of(
                        member("porelo-p-review", review, "p", "room"),
                        member("porelo-p-build", build, "p", "room")),
                handed,
                said);

        assertThat(review.inbound().resolve("$a.json"))
                .as("no local task was named")
                .doesNotExist();
        assertThat(build.inbound().resolve("$a.json"))
                .as("no fallback to another task")
                .doesNotExist();
        assertThat(handed).as("nothing is handed here").isEmpty();
        assertThat(said)
                .as("the room already shows it; no answer or diagnostic is added")
                .isEmpty();
        assertThat(inbound).as("nothing waits for another pass").isEmptyDirectory();
    }

    @Test
    void aMessageForATaskRemovedMeanwhileMakesNoMailboxAgain() throws IOException {
        // A conversation loop works on the members its last pass found: a task removed since
        // got its mailbox back as an inbound and a record, and its name stayed taken.
        final Mailbox review = mailbox("porelo-p-review");
        final Path inbound = Files.createDirectories(dir.resolve("inbound"));
        message(inbound, "$a.json", "review");
        review.delete(org.fuin.porelo.wire.LimitFactors.DEFAULT);
        final Map<String, String> handed = new LinkedHashMap<>();
        final List<String> said = new java.util.ArrayList<>();

        TransportConversations.handOut(
                inbound, List.of(member("porelo-p-review", review, "p", "room")), handed, said);

        assertThat(review.root()).as("no mailbox made again").doesNotExist();
        assertThat(handed).as("handed to nobody").isEmpty();
    }

    @Test
    void aReaderGoneSinceTheMembersWereLookedAtIsSkippedAndTheOthersGetIt() throws IOException {
        // One task's mailbox went between the look at the members and the hand-out: the failure
        // ended the whole conversation's pass, and the others never got what came. Stand-in for
        // the removal in between: a mailbox the look takes as there and the hand-out does not.
        final Mailbox review = mailbox("porelo-p-review");
        final Path elsewhere = Files.createDirectories(dir.resolve("elsewhere"));
        final Mailbox build = new Mailbox(dir.resolve("mail").resolve("porelo-p-build"));
        Files.createSymbolicLink(build.root(), elsewhere);
        final Path inbound = Files.createDirectories(dir.resolve("inbound"));
        message(inbound, "$a.json", List.of("review", "build"));
        final Map<String, String> handed = new LinkedHashMap<>();
        final List<String> said = new java.util.ArrayList<>();

        TransportConversations.handOut(
                inbound,
                List.of(
                        member("porelo-p-review", review, "p", "room"),
                        member("porelo-p-build", build, "p", "room")),
                handed,
                said);

        assertThat(review.inbound().resolve("$a.json")).as("the other reader has it").exists();
        assertThat(handed).containsExactly(Map.entry("$a.json", "porelo-p-review"));
        assertThat(elsewhere).as("nothing written for the gone one").isEmptyDirectory();
    }

    @Test
    void aDerivedDisplayCannotTakeAnotherMembersRecordedName() throws IOException {
        // A missing enrollment must not leak a message addressed to another member's room name.
        final Mailbox review = mailbox("porelo-p-review");
        final Mailbox scout = mailbox("porelo-p-scout");
        final Path inbound = Files.createDirectories(dir.resolve("inbound"));
        message(inbound, "$a.json", "Agent Scout");
        TransportConversations.handOut(
                inbound,
                List.of(
                        member("porelo-p-review", review, "p", "room", "Agent Scout"),
                        member("porelo-p-scout", scout, "p", "room")),
                new LinkedHashMap<>(),
                new java.util.ArrayList<>());
        assertThat(scout.inbound().resolve("$a.json"))
                .as("a recorded display belongs only to its recorded owner")
                .doesNotExist();
        assertThat(review.inbound().resolve("$a.json"))
                .as("the recorded owner receives the message")
                .exists();
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "absent,review",
        "agent,review",
        "ROLE_SYSTEM,review",
        "absent,people",
        "agent,people",
        "ROLE_SYSTEM,people"
    })
    void onlyAPersonsRoleCanBroadcastASignedMessage(final String role, final String to)
            throws IOException {
        // An unusual or missing task role must not broadcast private work or answers to people.
        final Mailbox review = mailbox("porelo-p-review");
        final Mailbox build = mailbox("porelo-p-build");
        final Path inbound = Files.createDirectories(dir.resolve("inbound"));
        message(inbound, "$a.json", to);
        final Map<String, Object> document = new LinkedHashMap<>();
        document.put("metadata", Map.of("to", to));
        if (!role.equals("absent")) {
            document.put("role", role);
        }
        Files.writeString(
                inbound.resolve("$a.json"), org.fuin.porelo.contracts.base.Json.write(document));
        final List<String> said = new java.util.ArrayList<>();
        TransportConversations.handOut(
                inbound,
                List.of(
                        member("porelo-p-review", review, "p", "room"),
                        member("porelo-p-build", build, "p", "room")),
                new LinkedHashMap<>(),
                said);
        assertThat(build.inbound().resolve("$a.json"))
                .as("a signed non-person message reaches no unaddressed task")
                .doesNotExist();
        assertThat(Files.exists(review.inbound().resolve("$a.json")))
                .as("only the named task receives it; people reaches none")
                .isEqualTo(to.equals("review"));
        assertThat(said).as("no answer is added").isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"[\"review\",null]", "[true,\"review\",42,{},[]]"})
    void nonStringListEntriesDoNotEraseNamedRecipients(final String recipients) throws IOException {
        // One optional or malformed list entry must not silently discard another task's message.
        final Mailbox review = mailbox("porelo-p-review");
        final Mailbox build = mailbox("porelo-p-build");
        final Path inbound = Files.createDirectories(dir.resolve("inbound"));
        message(inbound, "$a.json", org.fuin.porelo.contracts.base.Json.parse(recipients));
        TransportConversations.handOut(
                inbound,
                List.of(
                        member("porelo-p-review", review, "p", "room"),
                        member("porelo-p-build", build, "p", "room")),
                new LinkedHashMap<>(),
                new java.util.ArrayList<>());
        assertThat(review.inbound().resolve("$a.json"))
                .as("string recipients survive non-string list entries")
                .exists();
        assertThat(build.inbound().resolve("$a.json"))
                .as("non-string entries name no other task")
                .doesNotExist();
    }

    @Test
    void aTasksMessageNamingSeveralTasksReachesEachOfThemAndNoOther() throws IOException {
        // A message to two tasks that reached neither would be lost for both.
        final Mailbox review = mailbox("porelo-p-review");
        final Mailbox build = mailbox("porelo-p-build");
        final Mailbox scout = mailbox("porelo-p-scout");
        final Path inbound = Files.createDirectories(dir.resolve("inbound"));
        message(inbound, "$a.json", List.of("review", "porelo-p-build", "alice"));
        final Map<String, String> handed = new LinkedHashMap<>();
        final List<String> said = new java.util.ArrayList<>();

        TransportConversations.handOut(
                inbound,
                List.of(
                        member("porelo-p-review", review, "p", "room"),
                        member("porelo-p-build", build, "p", "room"),
                        member("porelo-p-scout", scout, "p", "room")),
                handed,
                said);

        assertThat(review.inbound().resolve("$a.json")).as("named by its short name").exists();
        assertThat(build.inbound().resolve("$a.json")).as("named by its container").exists();
        assertThat(scout.inbound().resolve("$a.json")).as("not named").doesNotExist();
    }

    @Test
    void aTasksMessageToPeopleReachesNoTask() throws IOException {
        // An answer meant for the persons must not wake tasks that answer it in turn.
        final Mailbox review = mailbox("porelo-p-review");
        final Mailbox build = mailbox("porelo-p-build");
        final Path inbound = Files.createDirectories(dir.resolve("inbound"));
        message(inbound, "$a.json", "people");
        Files.writeString(inbound.resolve("$a.json.sender"), "@writer");
        final Map<String, String> handed = new LinkedHashMap<>();
        final List<String> said = new java.util.ArrayList<>();

        final int dropped =
                TransportConversations.handOut(
                        inbound,
                        List.of(
                                member("porelo-p-review", review, "p", "room"),
                                member("porelo-p-build", build, "p", "room")),
                        handed,
                        said);

        assertThat(review.inbound().resolve("$a.json")).as("people means no task").doesNotExist();
        assertThat(build.inbound().resolve("$a.json"))
                .as("people means no other task either")
                .doesNotExist();
        assertThat(handed).as("the persons read it in the room").isEmpty();
        assertThat(dropped).as("the room still holds the message").isZero();
        assertThat(said).as("no answer or diagnostic is added").isEmpty();
        assertThat(inbound).as("the message and its companions are consumed").isEmptyDirectory();
    }

    @ParameterizedTest
    @ValueSource(strings = {"porelo-p-writer", "writer", "Agent Writer"})
    void aTaskIsNotHandedItsOwnPostEvenWhenItNamesItself(final String to) throws IOException {
        // Echoing a task's own post can wake it into answering itself indefinitely.
        final Mailbox writer = mailbox("porelo-p-writer");
        final Mailbox review = mailbox("porelo-p-review");
        final Path inbound = Files.createDirectories(dir.resolve("inbound"));
        message(inbound, "$a.json", to);
        Files.writeString(inbound.resolve("$a.json.sender"), "@writer");
        final Map<String, String> handed = new LinkedHashMap<>();
        final List<String> said = new java.util.ArrayList<>();

        TransportConversations.handOut(
                inbound,
                List.of(
                        member("porelo-p-writer", writer, "p", "room"),
                        member("porelo-p-review", review, "p", "room")),
                Map.of("porelo-p-writer", "@writer"),
                Map.of(),
                handed,
                said);

        assertThat(writer.inbound().resolve("$a.json"))
                .as("the posting account is excluded even when it is the recipient")
                .doesNotExist();
        assertThat(review.inbound().resolve("$a.json"))
                .as("a self-addressed post is not broadcast to another task")
                .doesNotExist();
        assertThat(handed).as("no task receives the echo").isEmpty();
        assertThat(said).as("no answer is added").isEmpty();
        assertThat(inbound).as("the echo and companions are consumed").isEmptyDirectory();
    }

    @ParameterizedTest
    @ValueSource(strings = {"true", "null"})
    void aNonStringRecipientCannotTurnIntoATasksName(final String literal) throws IOException {
        // Coercing JSON values into names can hand a message to a task it never named.
        final String container = "porelo-p-" + literal;
        final Mailbox task = mailbox(container);
        final Path inbound = Files.createDirectories(dir.resolve("inbound"));
        message(inbound, "$a.json", org.fuin.porelo.contracts.base.Json.parse("[" + literal + "]"));
        final Map<String, String> handed = new LinkedHashMap<>();
        final List<String> said = new java.util.ArrayList<>();

        TransportConversations.handOut(
                inbound, List.of(member(container, task, "p", "room")), handed, said);

        assertThat(task.inbound().resolve("$a.json"))
                .as("a JSON literal is not a string naming the task")
                .doesNotExist();
        assertThat(handed).as("an invalid address reaches no task").isEmpty();
        assertThat(said).as("no answer is added").isEmpty();
        assertThat(inbound).as("nothing waits for another pass").isEmptyDirectory();
    }

    @Test
    void aMessageTheAgentTookIsMarkedReadOnceAndOnlyAMessageThatCameThroughTheConversation()
            throws IOException {
        final Mailbox review = mailbox("porelo-p-review");
        Files.writeString(
                review.record().resolve(TransportConversations.ARRIVED), "$a.json\n$b.json\n");
        // Taken by the agent: $a as a maildir reader names it, with flags; $b not yet; x never came
        // that way.
        Files.writeString(review.inboxCur().resolve("$a.json:2,S"), "{}");
        Files.writeString(review.inboxNew().resolve("$b.json"), "{}");
        Files.writeString(review.inboxCur().resolve("x.json"), "{}");

        assertThat(TransportConversations.taken(review)).containsExactly("$a.json");
        Files.writeString(review.record().resolve(TransportConversations.MARKED), "$a.json\n");
        assertThat(TransportConversations.taken(review)).as("marked once").isEmpty();
        assertThat(TransportConversations.reference("$a.json")).isEqualTo("$a");
    }

    @ParameterizedTest(name = "secrets on the input: {0}")
    @ValueSource(booleans = {false, true})
    void aPassPollsOncePerProjectWithTheProjectsSecretsAndMarksWhatWasTaken(boolean onInput)
            throws Exception {
        Assumptions.assumeTrue(
                KernelKeyring.available(),
                "no kernel keyring here: libkeyutils is missing or the kernel refuses it");
        final PoreloContext context = context();
        final KernelKeyring keyring = new KernelKeyring(context.paths().vault().vaultKeyringKey());
        try {
            Files.createDirectories(context.vault().path().getParent());
            emptyVault(context);
            keyring.store(PASSPHRASE);
            runner.answering(
                    "describe",
                    "{"
                            + TransportFixture.SERVICES
                            + "\"scheme\":\"room\",\"poll\":true,\"confirms\":\"read\","
                            + "\"conversations\":true,\"lifecycle\":[\"setup\",\"enroll\",\"retire\",\"join\"]"
                            + input(onInput)
                            + "}");
            runner.answering(
                    "setup",
                    "{\"account\":{\"ADMIN\":\"a-1\"},\"secrets\":{\"POLLER\":\"p-1\"},"
                            + "\"conversation\":\"!room-p\",\"reaches\":[\"127.0.0.1:18008\"]}");
            runner.answering("enroll", "{\"secrets\":{\"TASK\":\"t-1\"}}");
            final Mailbox review = mailbox("porelo-p-review");

            assertThat(new TaskConversations(context).enroll(project("guarded"), "porelo-p-review"))
                    .isNull();
            // Set up again at the next start: given back what it printed, the account's and the
            // project's.
            assertThat(new TaskConversations(context).enroll(project("guarded"), "porelo-p-other"))
                    .isNull();
            final org.fuin.porelo.core.process.Command again =
                    runner.invocations().stream()
                            .filter(command -> command.describe().contains(" setup "))
                            .toList()
                            .getLast();
            handed(again, onInput, "ADMIN", "a-1");
            handed(again, onInput, "POLLER", "p-1");
            Files.writeString(review.record().resolve(TransportConversations.ARRIVED), "$a.json\n");
            Files.writeString(review.inboxCur().resolve("$a.json"), "{}");
            final TransportConversations.Outcome outcome =
                    new TransportConversations(
                                    TransportConversations.Parts.of(context),
                                    TransportDirectory.of(context.paths().messaging()))
                            .pass(List.of(member("porelo-p-review", review, "p", "room")));

            assertThat(outcome.marked()).containsExactly("$a.json");
            final List<org.fuin.porelo.core.process.Command> polls =
                    runner.invocations().stream()
                            .filter(command -> command.arguments().contains("poll"))
                            .toList();
            final org.fuin.porelo.core.process.Command poll = polls.getFirst();
            handed(poll, onInput, "POLLER", "p-1");
            notHanded(poll, "ADMIN");
            final org.fuin.porelo.core.process.Command read = runner.only(" read ");
            handed(read, onInput, "TASK", "t-1");
            notHanded(read, "ADMIN");
            assertThat(runner.only("--task porelo-p-review").input())
                    .as("the settings: none, as the project names no homeserver")
                    .contains(onInput ? "\"settings\":{}" : "{}");
            // Sending acts as the task, to the conversation setup named.
            assertThat(
                            new TransportConversations(
                                            TransportConversations.Parts.of(context),
                                            TransportDirectory.of(context.paths().messaging()))
                                    .acting("room", new Chat("p", "plan-1"), "porelo-p-review"))
                    .extracting(
                            TransportSend.Acting::environment,
                            TransportSend.Acting::to,
                            TransportSend.Acting::reaches)
                    .containsExactly(Map.of("TASK", "t-1"), "!room-p", List.of("127.0.0.1:18008"));
        } finally {
            keyring.forget();
        }
    }

    @Test
    void aReadTheHomeserverRefusesIsReportedAndNeverRecordedAsMarkedWhileATemporaryOneIsAskedAgain()
            throws Exception {
        Assumptions.assumeTrue(
                KernelKeyring.available(),
                "no kernel keyring here: libkeyutils is missing or the kernel refuses it");

        // 77 is the homeserver refusing - a rejected token, an account in no room that holds the
        // event - and was recorded as marked, so the sender's receipt said its message was read
        // when nobody had confirmed it.
        final PoreloContext context = context();
        final KernelKeyring keyring = new KernelKeyring(context.paths().vault().vaultKeyringKey());
        try {
            Files.createDirectories(context.vault().path().getParent());
            emptyVault(context);
            keyring.store(PASSPHRASE);
            runner.answering(
                    "describe",
                    "{"
                            + TransportFixture.SERVICES
                            + "\"scheme\":\"room\",\"poll\":true,\"confirms\":\"read\","
                            + "\"conversations\":true,\"lifecycle\":[\"setup\",\"enroll\"]}");
            runner.answering(
                    "setup",
                    "{\"secrets\":{\"POLLER\":\"p-1\"},\"conversation\":\"!r\","
                            + "\"reaches\":[\"127.0.0.1\"]}");
            runner.answering("enroll", "{\"secrets\":{\"TASK\":\"t-1\"}}");
            runner.failing(" read $refused", 77, "M_FORBIDDEN: the token was rejected");
            runner.failing(" read $later", TransportSend.TEMPORARY, "the homeserver is busy");
            assertThat(new TaskConversations(context).enroll(project("guarded"), "porelo-p-review"))
                    .isNull();
            final Mailbox review = mailbox("porelo-p-review");
            Files.writeString(
                    review.record().resolve(TransportConversations.ARRIVED),
                    "$refused.json\n$later.json\n");
            Files.writeString(review.inboxCur().resolve("$refused.json"), "{}");
            Files.writeString(review.inboxCur().resolve("$later.json"), "{}");
            final TransportConversations conversations =
                    new TransportConversations(
                            TransportConversations.Parts.of(context),
                            TransportDirectory.of(context.paths().messaging()));
            final List<TransportConversations.Member> members =
                    List.of(member("porelo-p-review", review, "p", "room"));

            final TransportConversations.Outcome first = conversations.pass(members);
            final TransportConversations.Outcome second = conversations.pass(members);

            assertThat(first.marked()).as("refused is not done").isEmpty();
            assertThat(second.marked()).isEmpty();
            assertThat(review.record().resolve(TransportConversations.MARKED)).doesNotExist();
            assertThat(first.failures())
                    .singleElement()
                    .asString()
                    .contains("refused")
                    .contains("exit 77")
                    .contains("M_FORBIDDEN");
            assertThat(runner.lines().stream().filter(line -> line.contains(" read $refused")))
                    .as("a refusal is final, asking again every pass changes nothing")
                    .hasSize(1);
            assertThat(runner.lines().stream().filter(line -> line.contains(" read $later")))
                    .as("only a temporary failure is asked again")
                    .hasSize(2);
        } finally {
            keyring.forget();
        }
    }

    @Test
    void aTransportThatTakesTheLoginIsGivenThisAccountsLoginAndNoMachinesName() throws Exception {
        Assumptions.assumeTrue(
                KernelKeyring.available(),
                "no kernel keyring here: libkeyutils is missing or the kernel refuses it");
        final PoreloContext context = context();
        final KernelKeyring keyring = new KernelKeyring(context.paths().vault().vaultKeyringKey());
        try {
            Files.createDirectories(context.vault().path().getParent());
            emptyVault(context);
            keyring.store(PASSPHRASE);
            runner.answering(
                    "describe",
                    "{"
                            + TransportFixture.SERVICES
                            + "\"scheme\":\"room\",\"conversations\":true,\"lifecycle\":[\"setup\",\"enroll\"],"
                            + "\"takes\":[\"login\"]}");
            runner.answering(
                    "setup",
                    "{\"secrets\":{},\"conversation\":\"!r\",\"reaches\":[\"127.0.0.1\"]}");
            runner.answering("enroll", "{\"secrets\":{\"TASK\":\"t-1\"}}");

            assertThat(new TaskConversations(context).enroll(project("guarded"), "porelo-p-review"))
                    .isNull();

            // Two persons on one homeserver run tasks of the same name; the login keeps them apart.
            assertThat(runner.only(" setup ").arguments())
                    .as("a first setup is given this account's login on this host")
                    .containsSequence("--login", System.getProperty("user.name"))
                    .doesNotContain("--machine", PoreloContext.TEST_MACHINE);
            assertThat(runner.only(" enroll ").arguments())
                    .as("and so is every task's enroll")
                    .containsSequence("--login", System.getProperty("user.name"))
                    .doesNotContain("--machine", PoreloContext.TEST_MACHINE);
        } finally {
            keyring.forget();
        }
    }

    @Test
    void aNameTheTransportAnsweredAtSetupNeverReplacesTheAccountsOwn() throws Exception {
        Assumptions.assumeTrue(
                KernelKeyring.available(),
                "no kernel keyring here: libkeyutils is missing or the kernel refuses it");
        final PoreloContext context = context();
        final KernelKeyring keyring = new KernelKeyring(context.paths().vault().vaultKeyringKey());
        try {
            Files.createDirectories(context.vault().path().getParent());
            emptyVault(context);
            keyring.store(PASSPHRASE);
            runner.answering(
                    "describe",
                    "{"
                            + TransportFixture.SERVICES
                            + "\"scheme\":\"room\",\"conversations\":true,\"lifecycle\":[\"setup\",\"enroll\"],"
                            + "\"takes\":[\"login\"]}");
            runner.answering(
                    "setup",
                    "{\"secrets\":{},\"conversation\":\"!r\",\"reaches\":[\"127.0.0.1\"],"
                            + "\"login\":\"build-1\"}");
            runner.answering("enroll", "{\"secrets\":{\"TASK\":\"t-1\"}}");

            assertThat(new TaskConversations(context).enroll(project("guarded"), "porelo-p-review"))
                    .as("the task enrolls")
                    .isNull();

            // Passing a name back would let two persons share it in the room.
            assertThat(runner.only(" enroll ").arguments())
                    .as("this account's login, not the one the transport answered at setup")
                    .containsSequence("--login", System.getProperty("user.name"))
                    .doesNotContain("build-1");
        } finally {
            keyring.forget();
        }
    }

    @Test
    void anAccountWhoseLoginNoTransportTakesIsRefusedBeforeTheTransportRuns() throws Exception {
        Assumptions.assumeTrue(
                KernelKeyring.available(),
                "no kernel keyring here: libkeyutils is missing or the kernel refuses it");
        final PoreloContext context = context();
        final KernelKeyring keyring = new KernelKeyring(context.paths().vault().vaultKeyringKey());
        final String login = System.getProperty("user.name");
        System.setProperty("user.name", "al ice");
        try {
            Files.createDirectories(context.vault().path().getParent());
            emptyVault(context);
            keyring.store(PASSPHRASE);
            runner.answering(
                    "describe",
                    "{"
                            + TransportFixture.SERVICES
                            + "\"scheme\":\"room\",\"conversations\":true,\"lifecycle\":[\"setup\",\"enroll\"],"
                            + "\"takes\":[\"login\"]}");
            runner.answering(
                    "setup",
                    "{\"secrets\":{},\"conversation\":\"!r\",\"reaches\":[\"127.0.0.1\"]}");

            final String refused =
                    new TaskConversations(context).enroll(project("guarded"), "porelo-p-review");

            // A login no transport takes must never reach the transport's command line.
            assertThat(refused).as("the task is refused, naming what is wrong").contains("al ice");
            assertThat(runner.lines().stream().filter(line -> line.contains(" setup ")))
                    .as("the transport was never run with it")
                    .isEmpty();
            assertThatThrownBy(
                            () ->
                                    TransportLifecycle.of(
                                                    TransportLifecycle.Parts.of(context),
                                                    TransportDirectory.of(
                                                            context.paths().messaging()))
                                            .setup("room", new Chat("p", "plan-1"), Map.of()))
                    .as("a configuration fault, which the daemon's set-up answers with")
                    .isInstanceOfSatisfying(
                            TransportLifecycle.Refused.class,
                            ex -> assertThat(ex.code()).as("exit").isEqualTo(78));
        } finally {
            System.setProperty("user.name", login);
            keyring.forget();
        }
    }

    @Test
    void aMachineNotLetIntoASharedConversationKeepsItsAccountAndStartsNoTaskUntilItIs()
            throws Exception {
        Assumptions.assumeTrue(
                KernelKeyring.available(),
                "no kernel keyring here: libkeyutils is missing or the kernel refuses it");
        final PoreloContext context = context();
        final KernelKeyring keyring = new KernelKeyring(context.paths().vault().vaultKeyringKey());
        try {
            Files.createDirectories(context.vault().path().getParent());
            emptyVault(context);
            keyring.store(PASSPHRASE);
            runner.answering(
                    "describe",
                    "{"
                            + TransportFixture.SERVICES
                            + "\"scheme\":\"room\",\"conversations\":true,\"lifecycle\":[\"setup\",\"enroll\"],"
                            + "\"takes\":[\"login\"]}");
            runner.answering(
                    "setup",
                    "{\"account\":{\"MACHINE\":\"m-1\"},\"login\":\"host-b\","
                            + "\"admitted\":false,\"address\":\"@porelo.host-b:example.org\",\"room\":\"#p:example.org\"}");

            LegacyTaskFixture.inConversation(context, "porelo-p-review", "plan-1");
            final String refused =
                    new TaskConversations(context).enroll(project("guarded"), "porelo-p-review");

            assertThat(refused)
                    .as("whom to let in, and where")
                    .contains("@porelo.host-b:example.org")
                    .contains("#p:example.org");
            assertThat(runner.lines())
                    .as("no task is enrolled while the machine is not in")
                    .noneMatch(each -> each.contains(" enroll "));
            assertThat(
                            TransportLifecycle.of(
                                            TransportLifecycle.Parts.of(context),
                                            TransportDirectory.of(context.paths().messaging()))
                                    .secrets("room", "account"))
                    .as("the account it registered is kept, not lost with a refusal")
                    .containsEntry("MACHINE", "m-1");
            assertThat(Conversations.rows(context, project("guarded")).getFirst())
                    .containsEntry("machine", "host-b")
                    .containsEntry("admitted", false)
                    .containsEntry("address", "@porelo.host-b:example.org")
                    .containsEntry("room", "#p:example.org")
                    .containsEntry("ready", false);
        } finally {
            keyring.forget();
        }
    }

    /** How long a sent message is asked about is the person's choice, read from their settings. */
    @ParameterizedTest(name = "asked about for 14 days: {0}")
    @ValueSource(booleans = {false, true})
    void aMessageSentTenDaysAgoIsAskedAboutOnlyWhenTheAccountSaysLongerThanAWeek(boolean fortnight)
            throws Exception {
        assertThat(TransportConversations.DEFAULT_ASKED_FOR)
                .isEqualTo(java.time.Duration.ofDays(AccountConfig.DEFAULT.askedAboutDays()));
        Assumptions.assumeTrue(
                KernelKeyring.available(),
                "no kernel keyring here: libkeyutils is missing or the kernel refuses it");
        final PoreloContext context =
                fortnight
                        ? context()
                                .withAccount(
                                        AccountConfig.read(
                                                new java.io.StringReader(
                                                        "messages:\n  asked_about_days: 14\n"),
                                                "t"))
                        : context();
        final KernelKeyring keyring = new KernelKeyring(context.paths().vault().vaultKeyringKey());
        try {
            Files.createDirectories(context.vault().path().getParent());
            emptyVault(context);
            keyring.store(PASSPHRASE);
            runner.answering(
                    "describe",
                    "{"
                            + TransportFixture.SERVICES
                            + "\"scheme\":\"room\",\"poll\":true,\"confirms\":\"read\","
                            + "\"conversations\":true,\"lifecycle\":[\"setup\",\"enroll\"]}");
            runner.answering(
                    "setup",
                    "{\"secrets\":{\"POLLER\":\"p-1\"},\"conversation\":\"!r\","
                            + "\"reaches\":[\"127.0.0.1\"]}");
            runner.answering(
                    "--task porelo-p-write",
                    "{\"secrets\":{\"TASK\":\"w-1\"},\"address\":\"@write\"}");
            runner.answering(
                    "--task porelo-p-review",
                    "{\"secrets\":{\"TASK\":\"r-1\"},\"address\":\"@review\"}");
            runner.answering(" receipt ", "{\"state\":\"read\",\"at\":\"2026-09-30T08:00:00Z\"}");
            final TaskConversations tasks = new TaskConversations(context);
            assertThat(tasks.enroll(project("guarded"), "porelo-p-write")).isNull();
            assertThat(tasks.enroll(project("guarded"), "porelo-p-review")).isNull();
            final Mailbox write = mailbox("porelo-p-write");
            Files.writeString(
                    write.sent().resolve("m-1.json"),
                    "{\"messageId\":\"m-1\",\"metadata\":{\"to\":\"review\"}}");
            final Path receipt =
                    Files.writeString(
                            write.sent().resolve("m-1.json.receipt.json"),
                            "{\"reference\":\"$e1\"}");
            Files.setLastModifiedTime(
                    receipt,
                    java.nio.file.attribute.FileTime.from(
                            java.time.Instant.now().minus(java.time.Duration.ofDays(10))));

            new TransportConversations(
                            TransportConversations.Parts.of(context),
                            TransportDirectory.of(context.paths().messaging()))
                    .pass(List.of(member("porelo-p-write", write, "p", "room")));

            assertThat(
                            runner.invocations().stream()
                                    .filter(each -> each.arguments().contains("receipt"))
                                    .count())
                    .as("asked about with 14 days, not with the 7 of every default")
                    .isEqualTo(fortnight ? 1 : 0);
        } finally {
            keyring.forget();
        }
    }

    private static void held(
            final PoreloContext context, final String container, final TaskProtection protection)
            throws IOException {
        Files.createDirectories(context.paths().tasks().workRecords());
        Files.writeString(
                context.paths().tasks().workRecord(container), Json.write(protection.members()));
    }

    @ParameterizedTest(name = "secrets on the input: {0}")
    @ValueSource(booleans = {false, true})
    void whatATaskSentIsAskedAboutByTheRecipientsAddressAndRecordedReadOnce(boolean onInput)
            throws Exception {
        Assumptions.assumeTrue(
                KernelKeyring.available(),
                "no kernel keyring here: libkeyutils is missing or the kernel refuses it");
        final PoreloContext context = context();
        final KernelKeyring keyring = new KernelKeyring(context.paths().vault().vaultKeyringKey());
        try {
            Files.createDirectories(context.vault().path().getParent());
            emptyVault(context);
            keyring.store(PASSPHRASE);
            runner.answering(
                    "describe",
                    "{"
                            + TransportFixture.SERVICES
                            + "\"scheme\":\"room\",\"poll\":true,\"confirms\":\"read\","
                            + "\"conversations\":true,\"lifecycle\":[\"setup\",\"enroll\"]"
                            + input(onInput)
                            + "}");
            runner.answering(
                    "setup",
                    "{\"secrets\":{\"POLLER\":\"p-1\"},\"conversation\":\"!r\","
                            + "\"reaches\":[\"127.0.0.1\"]}");
            runner.answering(
                    "--task porelo-p-write",
                    "{\"secrets\":{\"TASK\":\"w-1\"},\"address\":\"@write\"}");
            runner.answering(
                    "--task porelo-p-review",
                    "{\"secrets\":{\"TASK\":\"r-1\"},\"address\":\"@review\"}");
            runner.answering(" receipt ", "{\"state\":\"read\",\"at\":\"2026-09-30T08:00:00Z\"}");
            final TaskConversations tasks = new TaskConversations(context);
            assertThat(tasks.enroll(project("guarded"), "porelo-p-write")).isNull();
            assertThat(tasks.enroll(project("guarded"), "porelo-p-review")).isNull();
            final Mailbox write = mailbox("porelo-p-write");
            Files.writeString(
                    write.sent().resolve("m-1.json"),
                    "{\"messageId\":\"m-1\",\"metadata\":{\"to\":\"review\"}}");
            Files.writeString(
                    write.sent().resolve("m-1.json.receipt.json"), "{\"reference\":\"$e1\"}");
            final TransportConversations conversations =
                    new TransportConversations(
                            TransportConversations.Parts.of(context),
                            TransportDirectory.of(context.paths().messaging()));
            final List<TransportConversations.Member> members =
                    List.of(member("porelo-p-write", write, "p", "room"));
            final TaskProtection noGate = TaskProtection.of("standard", List.of("gate"));
            held(context, "porelo-p-write", noGate);
            new MessageRecord(write, new MessageSenders(context.paths(), "porelo-p-write"))
                    .append(MessageRecord.SENT, "m-1.json", "m-1", "review", "");
            held(context, "porelo-p-write", TaskProtection.of("standard", List.of()));

            conversations.pass(members);
            conversations.pass(members);

            final org.fuin.porelo.core.process.Command asked = runner.only(" receipt ");
            assertThat(asked.arguments()).endsWith("receipt", "$e1", "--by", "@review");
            handed(asked, onInput, "TASK", "w-1");
            assertThat(Files.readString(write.record().resolve(MessageRecord.FILE)))
                    .contains("\"event\":\"read\"")
                    .contains("\"peer\":\"review\"");
            // Harm: once read, a weaker task's message shows as its better protected successor's.
            assertThat(new MessageRecord(write).entries())
                    .filteredOn(line -> MessageRecord.READ.equals(line.get("event")))
                    .singleElement()
                    .extracting(MessageSenders::said)
                    .isEqualTo(noGate);
        } finally {
            keyring.forget();
        }
    }

    // Harm: a receipt nobody can read was taken for one not read yet, or recorded without its time.
    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource(
            quoteCharacter = '`',
            delimiter = '|',
            value = {"{\"state\":7711}|state", "{\"state\":\"read\",\"at\":7711}|at"})
    void aReceiptThatCannotBeReadIsAFailureAndIsAskedAgain(String answer, String member)
            throws Exception {
        final PoreloContext context = removalContext("guarded", false);
        runner.answering(
                "describe",
                "{"
                        + TransportFixture.SERVICES
                        + "\"scheme\":\"room\",\"poll\":true,\"confirms\":\"read\","
                        + "\"conversations\":true,\"lifecycle\":[\"setup\",\"enroll\"]}");
        runner.answering("--task porelo-p-write", "{\"secrets\":{\"TASK\":\"w-1\"}}");
        runner.answering(" receipt ", answer);
        final TransportLifecycle lifecycle = lifecycle(context);
        lifecycle.enroll("room", PLAN, "porelo-p-write", Map.of());
        final Mailbox write = mailbox("porelo-p-write");
        Files.writeString(
                write.sent().resolve("m-1.json"),
                "{\"messageId\":\"m-1\",\"metadata\":{\"to\":\"alice\"}}");
        Files.writeString(write.sent().resolve("m-1.json.receipt.json"), "{\"reference\":\"$e1\"}");
        final TransportConversations conversations =
                new TransportConversations(
                        TransportConversations.Parts.of(context),
                        TransportDirectory.of(context.paths().messaging()));
        final List<TransportConversations.Member> members =
                List.of(member("porelo-p-write", write, "p", "room"));

        final TransportConversations.Outcome first = conversations.pass(members);
        conversations.pass(members);

        assertThat(first.failures())
                .as("told by the member's name, never its value")
                .anyMatch(line -> line.contains("receipt answer gives " + member))
                .noneMatch(line -> line.contains("7711"));
        assertThat(runner.lines().stream().filter(line -> line.contains(" receipt ")).count())
                .as("asked again at the next pass")
                .isEqualTo(2);
        final Path record = write.record().resolve(MessageRecord.FILE);
        assertThat(Files.isRegularFile(record) ? Files.readString(record) : "")
                .as("not recorded as read")
                .doesNotContain("\"event\":\"read\"");
    }

    @Test
    void tasksOfOneProjectEnrolledAtOnceAreEachNamedInItsConversation() throws Exception {
        Assumptions.assumeTrue(
                KernelKeyring.available(),
                "no kernel keyring here: libkeyutils is missing or the kernel refuses it");
        // Two starts of one project's tasks at once each wrote the addresses as they had read them,
        // and one task's address was lost: its own words in the room then came back to it.
        final int tasks = 8;
        final org.fuin.porelo.core.process.CommandRunner enrolling =
                command -> {
                    final List<String> arguments = command.arguments();
                    if (arguments.contains("describe")) {
                        return new org.fuin.porelo.core.process.CommandResult(
                                command,
                                0,
                                "{"
                                        + TransportFixture.named(command)
                                        + "\"scheme\":\"room\",\"conversations\":true,\"lifecycle\":[\"setup\",\"enroll\"]}",
                                "");
                    }
                    if (!arguments.contains("enroll")) {
                        return new org.fuin.porelo.core.process.CommandResult(command, 0, "", "");
                    }
                    try {
                        // As slow as a transport that makes an account, so the starts overlap.
                        Thread.sleep(150);
                    } catch (final InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                    final String task = arguments.get(arguments.indexOf("--task") + 1);
                    return new org.fuin.porelo.core.process.CommandResult(
                            command, 0, "{\"address\":\"@" + task + "\"}", "");
                };
        final PoreloContext context = context(enrolling);
        final KernelKeyring keyring = new KernelKeyring(context.paths().vault().vaultKeyringKey());
        // Read once and held, as the daemon holds it, so the starts meet at the transport and not
        // at the vault's key derivation.
        context.vaultEntries().hold();
        try {
            Files.createDirectories(context.vault().path().getParent());
            emptyVault(context);
            keyring.store(PASSPHRASE);
            final TransportLifecycle lifecycle =
                    TransportLifecycle.of(
                            TransportLifecycle.Parts.of(context),
                            TransportDirectory.of(context.paths().messaging()));
            final List<String> containers =
                    java.util.stream.IntStream.range(0, tasks)
                            .mapToObj(n -> "porelo-p-t" + n)
                            .toList();
            final List<Throwable> failed =
                    java.util.Collections.synchronizedList(new java.util.ArrayList<>());
            final List<Thread> starts =
                    containers.stream()
                            .map(
                                    container ->
                                            Thread.ofPlatform()
                                                    .start(
                                                            () -> {
                                                                try {
                                                                    lifecycle.enroll(
                                                                            "room",
                                                                            new Chat("p", "plan-1"),
                                                                            container,
                                                                            Map.of());
                                                                } catch (final Exception ex) {
                                                                    failed.add(ex);
                                                                }
                                                            }))
                            .toList();
            for (final Thread start : starts) {
                start.join(java.time.Duration.ofSeconds(30));
            }

            assertThat(failed).as("every enroll ran").isEmpty();
            assertThat(lifecycle.addresses("room", new Chat("p", "plan-1")))
                    .as("each task's address, as its enroll said it")
                    .containsOnlyKeys(containers);
        } finally {
            keyring.forget();
        }
    }

    @Test
    void anAddressIsATasksShortOrFullNameOrAPersons() throws IOException {
        final Map<String, String> tasks = Map.of("porelo-p-review", "@review");
        final Map<String, String> people = Map.of("alice", "@alice");
        assertThat(
                        TransportConversations.addressOf(
                                TransportLifecycle.Parts.of(context()).recipients(),
                                "review",
                                "p",
                                tasks,
                                people))
                .isEqualTo("@review");
        assertThat(
                        TransportConversations.addressOf(
                                TransportLifecycle.Parts.of(context()).recipients(),
                                "porelo-p-review",
                                "p",
                                tasks,
                                people))
                .isEqualTo("@review");
        assertThat(
                        TransportConversations.addressOf(
                                TransportLifecycle.Parts.of(context()).recipients(),
                                "alice",
                                "p",
                                tasks,
                                people))
                .isEqualTo("@alice");
        assertThat(
                        TransportConversations.addressOf(
                                TransportLifecycle.Parts.of(context()).recipients(),
                                "nobody",
                                "p",
                                tasks,
                                people))
                .isNull();
    }

    @Test
    void aMissingMachineSocketReachesThePersonInTheTransportsWords() throws Exception {
        // Taken out, the feature leaves no server: the transport says so, and Porelo passes it on.
        final PoreloContext context = removalContext("guarded", false);
        runner.failing(
                " setup ",
                78,
                "feature rooms: no socket at /run/porelo-rooms/client.sock; install the feature");

        final TalkReply reply =
                talk(context, "join", "-p", "p", "--conversation", "plan-1", "carol");

        assertThat(reply.code()).as("unavailable").isEqualTo(69);
        assertThat(reply.err())
                .contains(
                        "feature rooms: no socket at /run/porelo-rooms/client.sock; install the"
                                + " feature",
                        "exit 78");
    }

    @Test
    void anOfflineProjectsConversationOnASocketOfThisMachineIsJoined() throws Exception {
        // The transport reaches its server through a socket of this machine, which leaves nothing.
        final PoreloContext context = removalContext("offline", false);
        runner.answering(
                " setup ",
                "{\"secrets\":{\"POLLER\":\"p-1\"},\"conversation\":\"!r\","
                        + "\"reaches\":[\"/run/porelo-rooms/client.sock\"]}");

        final TalkReply reply =
                talk(context, "join", "-p", "p", "--conversation", "plan-1", "carol");

        assertThat(reply.code()).as(reply.err()).isZero();
        assertThat(runner.lines()).as("joined").anyMatch(line -> line.contains("--person carol"));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "chat.example.org",
                "/run/../etc/client.sock",
                "run/client.sock",
                "//x",
                "/run/x/",
                "localhost.evil.org:80"
            })
    void anOfflineProjectsConversationReachingAnythingElseIsRefused(final String reach)
            throws Exception {
        // A host elsewhere, or a path that is no plain absolute one, is not this machine's.
        final PoreloContext context = removalContext("offline", false);
        runner.answering(
                " setup ",
                "{\"secrets\":{\"POLLER\":\"p-1\"},\"conversation\":\"!r\","
                        + "\"reaches\":[\""
                        + reach
                        + "\"]}");

        final TalkReply reply =
                talk(context, "join", "-p", "p", "--conversation", "plan-1", "carol");

        assertThat(reply.code()).as("refused").isEqualTo(69);
        assertThat(reply.err())
                .contains("an offline project's messages never leave this machine", reach);
        assertThat(runner.lines())
                .as("never joined")
                .noneMatch(line -> line.contains("--person carol"));
    }

    @Test
    void anOfflineProjectsConversationMustNotReachBeyondLoopback() throws Exception {
        Assumptions.assumeTrue(
                KernelKeyring.available(),
                "no kernel keyring here: libkeyutils is missing or the kernel refuses it");
        final PoreloContext context = context();
        final KernelKeyring keyring = new KernelKeyring(context.paths().vault().vaultKeyringKey());
        try {
            Files.createDirectories(context.vault().path().getParent());
            emptyVault(context);
            keyring.store(PASSPHRASE);
            runner.answering(
                    "setup",
                    "{\"secrets\":{\"POLLER\":\"p-1\"},\"conversation\":\"!r\","
                            + "\"reaches\":[\"chat.example.org\"]}");

            // An offline project's start is in no conversation, so a join is what sets one up.
            org.assertj.core.api.Assertions.assertThatThrownBy(
                            () ->
                                    new TaskConversations(context)
                                            .join(
                                                    context,
                                                    project("offline"),
                                                    new Chat("p", "plan-1"),
                                                    "alice"))
                    .isInstanceOf(TransportLifecycle.Refused.class)
                    .hasMessageContaining("an offline project's messages never leave this machine")
                    .hasMessageContaining("chat.example.org");
            assertThat(runner.lines())
                    .as("never joined")
                    .noneMatch(line -> line.contains(" join "));
            assertThat(runner.only(" setup ").arguments())
                    .as("no option the transport would refuse")
                    .doesNotContain("--loopback-only");
            final TransportLifecycle lifecycle =
                    new TransportLifecycle(
                            context, TransportDirectory.of(context.paths().messaging()));
            assertThat(lifecycle.conversation("room", new Chat("p", "plan-1")))
                    .as("no room remembered from a refused setup")
                    .isNull();
            assertThat(lifecycle.secrets("room", "project/p/plan-1"))
                    .as("no secret kept that would start polling the server elsewhere")
                    .isEmpty();
        } finally {
            keyring.forget();
        }
    }

    @Test
    void loopbackIsLoopbackWithOrWithoutAPort() {
        assertThat(TaskConversations.loopback("127.0.0.1")).isTrue();
        assertThat(TaskConversations.loopback("127.0.0.1:18008")).isTrue();
        assertThat(TaskConversations.loopback("[::1]:18008")).isTrue();
        assertThat(TaskConversations.loopback("localhost")).isTrue();
        assertThat(TaskConversations.loopback("chat.example.org")).isFalse();
        assertThat(TaskConversations.loopback("127.0.0.1.example.org")).isFalse();
    }

    @Test
    void aBracketedHostIsLoopbackOnlyWhenNothingButAPortFollowsIt() {
        assertThat(TaskConversations.loopback("[::1]")).as("a bracketed loopback alone").isTrue();
        assertThat(TaskConversations.loopback("[localhost].example.org:8008"))
                .as("a name that only starts with a bracketed loopback is another host")
                .isFalse();
        assertThat(TaskConversations.loopback("[::1]x:8008"))
                .as("anything between the bracket and the port makes it another host")
                .isFalse();
        assertThat(TaskConversations.loopback("[::1]:"))
                .as("a colon with no port after the bracket")
                .isFalse();
        assertThat(TaskConversations.loopback("[::1")).as("a bracket never closed").isFalse();
    }

    @Test
    void aTaskWhoseAccountCannotBeReadHereIsNotSentAsNobody() throws Exception {

        // Its conversation is there, its account is not readable - a locked vault, or a daemon that
        // sees another one: send ran without it, and the message came back held with
        // "PORELO_CHAT_HOMESERVER is not set".
        final PoreloContext context = context();
        final Path state =
                Files.createDirectories(context.paths().xdg().state().resolve("transport/room"));
        Files.writeString(
                Files.createDirectories(state.resolve("chats/p")).resolve("plan-1.json"),
                "{\"conversation\":\"!r\",\"reaches\":[\"127.0.0.1\"]}");

        final TransportConversations conversations =
                new TransportConversations(
                        TransportConversations.Parts.of(context),
                        TransportDirectory.of(context.paths().messaging()));

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () ->
                                conversations.acting(
                                        "room", new Chat("p", "plan-1"), "porelo-p-review"))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("no account");
        // A project with no conversation in it asks for nothing beyond the message, as before.
        assertThat(conversations.acting("room", new Chat("other", "plan-1"), "porelo-other-review"))
                .isNull();
    }

    @Test
    void clearingAProjectRunsTheTransportsClearAndForgetsWhatPoreloKeptForItThenTheAccountsToo()
            throws Exception {
        Assumptions.assumeTrue(
                KernelKeyring.available(),
                "no kernel keyring here: libkeyutils is missing or the kernel refuses it");

        // With them kept, a task started again after the transport had cleared ran no setup and
        // stayed outside a conversation that was gone (measured by porelo-message-chat,
        // 2026-10-02).
        final PoreloContext context = context();
        final KernelKeyring keyring = new KernelKeyring(context.paths().vault().vaultKeyringKey());
        try {
            Files.createDirectories(context.vault().path().getParent());
            emptyVault(context);
            keyring.store(PASSPHRASE);
            runner.answering(
                    "describe",
                    "{"
                            + TransportFixture.SERVICES
                            + "\"scheme\":\"room\",\"conversations\":true,\"lifecycle\":[\"setup\",\"enroll\",\"retire\",\"clear\"]}");
            runner.answering(
                    "setup",
                    "{\"account\":{\"ADMIN\":\"a-1\"},\"secrets\":{\"POLLER\":\"p-1\"},"
                            + "\"conversation\":\"!r\",\"reaches\":[\"127.0.0.1\"]}");
            runner.answering("enroll", "{\"secrets\":{\"TASK\":\"t-1\"}}");
            runner.answering(" clear", "{\"removed\":[\"the room\"],\"kept\":[]}");
            assertThat(new TaskConversations(context).enroll(project("guarded"), "porelo-p-review"))
                    .isNull();
            final TransportLifecycle lifecycle =
                    TransportLifecycle.of(
                            TransportLifecycle.Parts.of(context),
                            TransportDirectory.of(context.paths().messaging()));

            final List<String> removed = lifecycle.clear("room", "p", Map.of());

            assertThat(runner.lines()).anyMatch(line -> line.contains(" clear --project p"));
            assertThat(removed).contains("the room");
            assertThat(lifecycle.secrets("room", "project/p/plan-1")).isEmpty();
            assertThat(lifecycle.secrets("room", "task/porelo-p-review")).isEmpty();
            assertThat(lifecycle.conversation("room", new Chat("p", "plan-1")))
                    .as("set up anew at the next start")
                    .isNull();
            assertThat(lifecycle.secrets("room", "account"))
                    .as("the account outlives one project")
                    .isNotEmpty();

            lifecycle.clear("room", null, Map.of());

            assertThat(runner.lines())
                    .as(
                            "a clear names its project and no conversation; the account's clear"
                                    + " finds no project left to clear")
                    .filteredOn(line -> line.contains(" clear"))
                    .singleElement()
                    .satisfies(
                            line ->
                                    assertThat(line)
                                            .contains(" clear --project p")
                                            .doesNotContain("--conversation"));
            assertThat(lifecycle.secrets("room", "account")).isEmpty();
        } finally {
            keyring.forget();
        }
    }

    @Test
    void aWaitingPollAsksForPersonsAndHoldsTheServerOpenAndAPassThenLeavesFetchingToIt()
            throws Exception {
        Assumptions.assumeTrue(
                KernelKeyring.available(),
                "no kernel keyring here: libkeyutils is missing or the kernel refuses it");
        final PoreloContext context = context();
        final KernelKeyring keyring = new KernelKeyring(context.paths().vault().vaultKeyringKey());
        try {
            Files.createDirectories(context.vault().path().getParent());
            emptyVault(context);
            keyring.store(PASSPHRASE);
            runner.answering(
                    "describe",
                    "{"
                            + TransportFixture.SERVICES
                            + "\"scheme\":\"room\",\"poll\":true,\"persons\":true,\"waits\":true,"
                            + "\"conversations\":true,\"lifecycle\":[\"setup\",\"enroll\",\"retire\",\"join\"]}");
            runner.answering(
                    "setup",
                    "{\"account\":{\"ADMIN\":\"a-1\"},\"secrets\":{\"POLLER\":\"p-1\"},"
                            + "\"conversation\":\"!room-p\",\"reaches\":[\"127.0.0.1:18008\"]}");
            runner.answering("enroll", "{\"secrets\":{\"TASK\":\"t-1\"}}");
            final Mailbox review = mailbox("porelo-p-review");
            assertThat(new TaskConversations(context).enroll(project("guarded"), "porelo-p-review"))
                    .isNull();
            final List<TransportConversations.Member> group =
                    List.of(member("porelo-p-review", review, "p", "room"));
            final TransportConversations conversations =
                    new TransportConversations(
                            TransportConversations.Parts.of(context),
                            TransportDirectory.of(context.paths().messaging()));

            conversations.waitOnce(group);

            assertThat(runner.only(" poll ").arguments())
                    .contains("--persons")
                    .containsSubsequence("--wait", "30");
            TransportConversations.WAITING.add(
                    TransportConversations.key("room", new Chat("p", "plan-1")));
            try {
                conversations.pass(group);
                assertThat(
                                runner.invocations().stream()
                                        .filter(command -> command.describe().contains(" poll "))
                                        .count())
                        .as("no second poll beside the waiting one")
                        .isEqualTo(1);
            } finally {
                TransportConversations.WAITING.remove(
                        TransportConversations.key("room", new Chat("p", "plan-1")));
            }
        } finally {
            keyring.forget();
        }
    }

    @Test
    void whatAPollSaysOnItsErrorIsSaidEvenWhenItSucceeds() throws Exception {
        Assumptions.assumeTrue(
                KernelKeyring.available(),
                "no kernel keyring here: libkeyutils is missing or the kernel refuses it");
        final PoreloContext context = context();
        final KernelKeyring keyring = new KernelKeyring(context.paths().vault().vaultKeyringKey());
        try {
            Files.createDirectories(context.vault().path().getParent());
            emptyVault(context);
            keyring.store(PASSPHRASE);
            runner.answering(
                    "describe",
                    "{"
                            + TransportFixture.SERVICES
                            + "\"scheme\":\"room\",\"poll\":true,"
                            + "\"conversations\":true,\"lifecycle\":[\"setup\",\"enroll\",\"retire\",\"join\"]}");
            runner.answering(
                    "setup",
                    "{\"account\":{\"ADMIN\":\"a-1\"},\"secrets\":{\"POLLER\":\"p-1\"},"
                            + "\"conversation\":\"!room-p\",\"reaches\":[\"127.0.0.1:18008\"]}");
            runner.answering("enroll", "{\"secrets\":{\"TASK\":\"t-1\"}}");
            runner.answering(" poll ", "", "skipped 1 encrypted message from @alice:localhost");
            final Mailbox review = mailbox("porelo-p-review");
            assertThat(new TaskConversations(context).enroll(project("guarded"), "porelo-p-review"))
                    .isNull();

            final TransportConversations.Outcome outcome =
                    new TransportConversations(
                                    TransportConversations.Parts.of(context),
                                    TransportDirectory.of(context.paths().messaging()))
                            .pass(List.of(member("porelo-p-review", review, "p", "room")));

            assertThat(outcome.failures())
                    .anySatisfy(said -> assertThat(said).contains("encrypted message"));
        } finally {
            keyring.forget();
        }
    }

    // The name's reading: a name no task can carry is shown as nobody, never as a line of its own.
    @Test
    void aNameNoTaskCanCarryIsShownAsNobody() {
        assertThat(TransportLifecycle.agentName("pi\nAdmin")).isNull();
    }

    @Test
    void aFileOfAnArrivedNameThatPoreloDidNotDeliverIsNotMarkedRead() throws IOException {
        // Harm: the container could tell the person's side that a message was read which the agent
        // never had.
        final Mailbox review = mailbox("porelo-p-review");
        Files.writeString(review.record().resolve(TransportConversations.ARRIVED), "$a.json\n");
        Files.writeString(review.inboxCur().resolve("$a.json"), "{}");

        assertThat(
                        TransportConversations.taken(
                                MailboxSeams.seenBy(review.root(), () -> "someone-else")))
                .as("a file the account does not own was not taken from Porelo")
                .isEmpty();
        assertThat(TransportConversations.taken(review))
                .as("the account's own file was")
                .containsExactly("$a.json");
    }
}
