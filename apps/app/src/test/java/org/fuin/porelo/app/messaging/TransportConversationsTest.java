package org.fuin.porelo.app.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.fuin.porelo.app.LegacyTaskFixture;
import org.fuin.porelo.app.TransportFixture;
import org.fuin.porelo.app.account.AccountConfig;
import org.fuin.porelo.app.account.OrganizationProjects;
import org.fuin.porelo.app.account.ProjectRegistry;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.mailbox.MailboxSeams;
import org.fuin.porelo.app.mailbox.TransportDirectory;
import org.fuin.porelo.app.signing.HostKey;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.app.testsupport.TransportLogin;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.KernelKeyring;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests for a transport that keeps a conversation of its own - a room - as Porelo sees it: without
 * knowing which transport it is.
 */
@org.junit.jupiter.api.extension.ExtendWith(TransportLogin.class)
class TransportConversationsTest {

    private static final char[] PASSPHRASE = "correct horse battery staple".toCharArray();

    /** One empty vault for the class, sealed once with the production cost; each test copies it. */
    private static Path sealedVault;

    @BeforeAll
    static void sealVault(@TempDir final Path shared) {
        sealedVault = shared.resolve("vault");
        new org.fuin.porelo.vault.VaultFile(sealedVault).write(Map.of(), PASSPHRASE);
    }

    /** Gives a test its own copy of the empty vault. */
    private static void emptyVault(final PoreloContext context) throws IOException {
        Files.copy(
                sealedVault,
                context.vault().path(),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }

    @TempDir Path dir;

    /** The server the transport runs for the account, which a project file never names. */
    private final String ownServer = "https://example.org";

    /**
     * A transport that says, to a {@code settings} call, the instance a person's token is held at:
     * the one the settings' server names, else its own, as the real one reads it, and none for a
     * socket.
     */
    private final FakeCommandRunner runner =
            new TransportTestRunner() {
                @Override
                public org.fuin.porelo.core.process.CommandResult run(
                        final org.fuin.porelo.core.process.Command command) {
                    final String refused = gateOnly ? gateOnlyRefusal(command.arguments()) : null;
                    if (refused != null) {
                        // Recorded as run, as the transport ran and refused it.
                        super.run(command);
                        return new org.fuin.porelo.core.process.CommandResult(
                                command, 64, "", refused);
                    }
                    final String line = String.join(" ", command.arguments());
                    if (line.contains(" settings") && command.input() != null) {
                        final Object read =
                                org.fuin.porelo.contracts.base.Json.parse(command.input());
                        final Map<?, ?> top = read instanceof Map<?, ?> map ? map : Map.of();
                        final Map<?, ?> named =
                                top.get("settings") instanceof Map<?, ?> inner ? inner : top;
                        final Object given =
                                named.get("homeserver") != null
                                        ? named.get("homeserver")
                                        : named.get("server") != null
                                                ? named.get("server")
                                                : ownServer;
                        final String instance =
                                org.fuin.porelo.app.kernel.LentEntry.invitationInstance(given);
                        answering(
                                " settings",
                                instance == null ? "{}" : "{\"person\":\"" + instance + "\"}");
                    }
                    return super.run(command);
                }
            };

    /** Whether the runner stands in for the gate-only transport, which refuses as it does. */
    private boolean gateOnly;

    /** A join answered as the gate-only transport answers it: where, who and which room. */
    private static final String JOINED_ALICE =
            "{\"where\":{\"homeserver\":\"https://example.org\"},\"user\":\"@alice\","
                    + "\"room\":\"!r\"}";

    private static final java.util.Set<String> CONVERSATION_VERBS =
            java.util.Set.of("setup", "enroll", "retire", "join", "part", "members", "close");

    /**
     * Says why the gate-only transport ends 64 on these arguments, as its usage refusal: a
     * conversation's verb that names no conversation, a join with an option it no longer takes, or
     * any verb asked to keep to the loopback; {@code null} when it takes them.
     */
    private static @org.jspecify.annotations.Nullable String gateOnlyRefusal(
            final List<String> arguments) {
        final int limits = arguments.indexOf("--limits");
        if (limits < 0 || arguments.size() <= limits + 2) {
            return null;
        }
        final List<String> verb = arguments.subList(limits + 2, arguments.size());
        if (verb.contains("--loopback-only")) {
            return "unknown option --loopback-only";
        }
        if ("clear".equals(verb.getFirst()) && !verb.contains("--project")) {
            return "clear needs --project <name>";
        }
        if (CONVERSATION_VERBS.contains(verb.getFirst()) && !verb.contains("--conversation")) {
            return verb.getFirst() + " needs --conversation <name>";
        }
        if ("setup".equals(verb.getFirst())
                && !(verb.contains("--project") && verb.contains("--login"))) {
            return "setup needs --project, --conversation and --login";
        }
        if ("join".equals(verb.getFirst())) {
            for (final String gone : List.of("--reset", "--token", "--display")) {
                if (verb.contains(gone)) {
                    return "unknown option " + gone;
                }
            }
        }
        return null;
    }

    @Test
    void aJoinAsksTheGateOnlyTransportForItsConversationAndKeepsTheUserItAnswered()
            throws Exception {
        // The transport ends 64 on any option it no longer takes, so a join with one makes nobody.
        gateOnly = true;
        final PoreloContext context = removalContext("guarded", false);
        runner.answering(
                " join ",
                "{\"where\":{\"homeserver\":\"https://example.org\"},"
                        + "\"user\":\"@carol:example.org\","
                        + "\"room\":\"!r\",\"shown\":\"user carol password pw-1\"}");

        final int before = runner.invocations().size();

        final TalkReply reply =
                talk(context, "join", "-p", "p", "--conversation", "plan-1", "carol");

        assertThat(reply.code()).as(reply.err()).isZero();
        assertThat(reply.out())
                .as("the transport's words, once")
                .isEqualTo("user carol password pw-1\n");
        assertThat(runner.only("--person carol").arguments())
                .as("the join names its conversation and none of the options that went")
                .containsSubsequence(
                        "join", "--project", "p", "--conversation", "plan-1", "--person", "carol")
                .doesNotContain("--reset", "--token", "--display", "--loopback-only");
        assertThat(Conversations.members(context, project("guarded"), new Chat("p", "plan-1")))
                .as("the account is the user the answer names at its top")
                .containsEntry("carol", "@carol:example.org");
        final List<org.fuin.porelo.core.process.Command> setups =
                runner.invocations().subList(before, runner.invocations().size()).stream()
                        .filter(command -> command.arguments().contains("setup"))
                        .toList();
        assertThat(setups).as("the join's setup ran for its conversation once").hasSize(1);
        assertThat(setups.getFirst().arguments())
                .as("setup names the project, the conversation and the login")
                .containsSubsequence("setup", "--project", "p", "--conversation", "plan-1")
                .contains("--login");
        final String input = setups.getFirst().input();
        final Object read =
                input == null ? Map.of() : org.fuin.porelo.contracts.base.Json.parse(input);
        final Map<?, ?> top = read instanceof Map<?, ?> map ? map : Map.of();
        final Map<?, ?> handed = top.get("settings") instanceof Map<?, ?> named ? named : top;
        assertThat(handed.containsKey("room"))
                .as("no room is handed in: the transport makes the conversation's room itself")
                .isFalse();
    }

    @Test
    void aPersonWhoHasJoinedIsRefusedWithoutRunningTheTransport() throws Exception {
        // A second account for one person is never made, and nothing resets the first.
        gateOnly = true;
        final PoreloContext context = removalContext("guarded", false);
        final int before = runner.invocations().size();

        final TalkReply reply =
                talk(context, "join", "-p", "p", "--conversation", "plan-1", "alice");

        assertThat(reply.code()).as("already joined").isEqualTo(1);
        assertThat(reply.err())
                .isEqualTo(
                        "porelo: 'alice' has joined conversation 'plan-1' of p already, as @alice\n");
        assertThat(runner.invocations().subList(before, runner.invocations().size()))
                .as("no join ran")
                .noneMatch(command -> command.describe().contains(" join "));
    }

    @Test
    void everyVerbOfAConversationNamesItToTheGateOnlyTransport() throws Exception {
        // The transport ends 64 on a conversation's verb that names none.
        gateOnly = true;
        final PoreloContext context = removalContext("guarded", true);
        runner.answering(
                "describe",
                "{"
                        + TransportFixture.SERVICES
                        + "\"scheme\":\"room\",\"poll\":true,\"persons\":true,"
                        + "\"conversations\":true,\"lifecycle\":[\"setup\",\"enroll\","
                        + "\"retire\",\"join\",\"part\",\"settings\"]}");
        runner.answering(" enroll ", "{\"secrets\":{\"TASK\":\"t-1\"}}");
        runner.answering(" part ", "{}");
        runner.answering(" retire ", "{}");
        final TransportLifecycle lifecycle =
                TransportLifecycle.of(
                        TransportLifecycle.Parts.of(context),
                        TransportDirectory.of(context.paths().messaging()));

        lifecycle.enroll("room", new Chat("p", "plan-1"), "porelo-p-unit", Map.of());
        lifecycle.retire("room", new Chat("p", "plan-1"), "porelo-p-unit", Map.of());
        assertThat(talk(context, "remove", "-p", "p", "--conversation", "plan-1", "alice").code())
                .isZero();

        for (final String verb : List.of("setup", "enroll", "retire", "join", "part")) {
            assertThat(runner.invocations())
                    .as("%s ran", verb)
                    .filteredOn(command -> command.arguments().contains(verb))
                    .isNotEmpty()
                    .allSatisfy(
                            command ->
                                    assertThat(command.arguments())
                                            .as("%s names its conversation", verb)
                                            .containsSubsequence(
                                                    verb,
                                                    "--project",
                                                    "p",
                                                    "--conversation",
                                                    "plan-1"));
        }
    }

    @Test
    void anOfflineProjectsConversationIsSetUpAndPartedWithoutAskingForTheLoopback()
            throws Exception {
        // The transport's socket is on this machine; it refuses --loopback-only for it, so a verb
        // asked so would fail every offline project.
        gateOnly = true;
        final PoreloContext context = removalContext("offline", true);
        runner.answering(" part ", "{\"removed\":\"@alice\"}");

        final TalkReply reply =
                talk(context, "remove", "-p", "p", "--conversation", "plan-1", "alice");

        assertThat(reply.code()).as(reply.err()).isZero();
        assertThat(runner.lines())
                .as("no verb is asked to keep to the loopback")
                .noneMatch(line -> line.contains("--loopback-only"));
    }

    private static final Chat PLAN = new Chat("p", "plan-1");

    private static TransportLifecycle lifecycle(final PoreloContext context) {
        return TransportLifecycle.of(
                TransportLifecycle.Parts.of(context),
                TransportDirectory.of(context.paths().messaging()));
    }

    // Harm: refused before they are kept, the account and the secrets the transport just made
    // would be lost, with nobody able to use or remove them.
    @Test
    void aSetupAnswerWithAWrongMemberIsRefusedAfterItsAccountAndSecretsAreKept() throws Exception {
        final PoreloContext context = removalContext("guarded", false);
        final TransportLifecycle lifecycle = lifecycle(context);
        final Chat fresh = new Chat("p", "plan-2");
        runner.answering(
                " setup ",
                "{\"account\":{\"ADMIN\":\"a-2\"},\"secrets\":{\"POLLER\":\"p-2\"},"
                        + "\"conversation\":\"!r2\",\"reaches\":[\"127.0.0.1\"],\"login\":7711}");

        assertThatThrownBy(() -> lifecycle.setup("room", fresh, Map.of(), false))
                .isInstanceOfSatisfying(
                        TransportLifecycle.Refused.class,
                        refused -> assertThat(refused.code()).isEqualTo(76))
                .hasMessage(
                        "the room transport's setup answer gives login a value of a wrong type");

        assertThat(lifecycle.secrets("room", "project/p/plan-2"))
                .as("the conversation's secrets are kept")
                .containsEntry("POLLER", "p-2");
        assertThat(
                        context.vault().read(PASSPHRASE.clone()).entrySet().stream()
                                .filter(each -> each.getKey().contains("/room/account"))
                                .map(each -> each.getValue().value())
                                .toList())
                .as("the account is kept")
                .anyMatch(value -> value.contains("a-2"));
        assertThat(lifecycle.conversation("room", fresh))
                .as("the conversation is not remembered")
                .isNull();
    }

    // Harm: secrets kept for a conversation whose reach is unknown would start polling a server
    // that may be elsewhere.
    @Test
    void anOfflineSetupWhoseReachesCannotBeReadIsRefusedWithNothingKept() throws Exception {
        final PoreloContext context = removalContext("offline", false);
        final TransportLifecycle lifecycle = lifecycle(context);
        final Chat fresh = new Chat("p", "plan-2");
        final Map<String, ?> before = context.vault().read(PASSPHRASE.clone());
        runner.answering(
                " setup ",
                "{\"account\":{\"ADMIN\":\"a-2\"},\"secrets\":{\"POLLER\":\"p-2\"},"
                        + "\"conversation\":\"!r2\",\"reaches\":\"zz-1\"}");

        assertThatThrownBy(() -> lifecycle.setup("room", fresh, Map.of(), true))
                .isInstanceOfSatisfying(
                        TransportLifecycle.Refused.class,
                        refused -> assertThat(refused.code()).isEqualTo(77))
                .hasMessageContaining("an offline project's messages never leave this machine")
                .hasMessageContaining("reaches")
                .hasMessageNotContaining("zz-1");

        assertThat(context.vault().read(PASSPHRASE.clone()).keySet())
                .as("no entry was added")
                .isEqualTo(before.keySet());
        assertThat(lifecycle.secrets("room", "project/p/plan-2")).as("nothing kept").isEmpty();
        assertThat(lifecycle.conversation("room", fresh)).as("nothing remembered").isNull();
    }

    // Harm: an account made and then dropped with its secrets could be retired by nobody.
    @Test
    void anEnrollAnswerWithAWrongMemberFailsTheStartAndRetireStillFindsTheAccount()
            throws Exception {
        final PoreloContext context = removalContext("guarded", false);
        runner.answering(
                "describe",
                "{"
                        + TransportFixture.SERVICES
                        + "\"scheme\":\"room\",\"conversations\":true,"
                        + "\"lifecycle\":[\"setup\",\"enroll\",\"retire\"]}");
        runner.answering(" enroll ", "{\"secrets\":{\"TASK\":\"t-1\"},\"address\":7711}");
        final TransportLifecycle lifecycle = lifecycle(context);

        assertThatThrownBy(
                        () ->
                                lifecycle.enroll(
                                        "room", PLAN, "porelo-p-unit", Map.<String, Object>of()))
                .isInstanceOfSatisfying(
                        TransportLifecycle.Refused.class,
                        refused -> assertThat(refused.code()).isEqualTo(76))
                .hasMessage(
                        "the room transport's enroll answer gives address a value of a wrong type");

        assertThat(lifecycle.secrets("room", "task/porelo-p-unit"))
                .as("the task's secrets are kept")
                .containsEntry("TASK", "t-1");
        runner.answering(" retire ", "{}");
        lifecycle.retire("room", PLAN, "porelo-p-unit", Map.of());
        assertThat(runner.only(" retire ").arguments())
                .as("retired under the name it was enrolled by")
                .containsSubsequence("--task", "porelo-p-unit");
        assertThat(lifecycle.secrets("room", "task/porelo-p-unit")).as("then forgotten").isEmpty();
    }

    // Harm: a refusal after the transport has cleared would keep the secrets of a room that is
    // gone, and leave the other projects uncleared.
    @Test
    void aClearWhoseRemovedCannotBeReadCountsAsDoneAndSaysSo() throws Exception {
        final PoreloContext context = removalContext("guarded", false);
        runner.answering(
                "describe",
                "{"
                        + TransportFixture.SERVICES
                        + "\"scheme\":\"room\",\"conversations\":true,"
                        + "\"lifecycle\":[\"setup\",\"enroll\",\"retire\",\"clear\"]}");
        final TransportLifecycle lifecycle = lifecycle(context);
        lifecycle.setup("room", new Chat("other", "plan-1"), Map.of(), false);
        runner.answering(" clear", "{\"removed\":\"zz-1\"}");

        final List<String> removed = lifecycle.clear("room", null, Map.of());

        assertThat(runner.lines())
                .as("every project is cleared")
                .anyMatch(line -> line.contains(" clear --project p"))
                .anyMatch(line -> line.contains(" clear --project other"));
        assertThat(removed)
                .as("said once for each clear, never the value")
                .isNotEmpty()
                .allMatch("the room transport's removed cannot be read"::equals);
        assertThat(context.vault().read(PASSPHRASE.clone()).keySet())
                .as("the account is forgotten")
                .noneMatch(name -> name.contains("/room/account"));

        lifecycle.clear("room", "p", Map.of());

        assertThat(lifecycle.secrets("room", "project/p/plan-1"))
                .as("the project's secrets are forgotten")
                .isEmpty();
        assertThat(lifecycle.conversation("room", PLAN)).as("and its conversation").isNull();
    }

    // Harm: a person who asks why nobody was let in is told of a missing answer that was there.
    @Test
    void aJoinAnswerWithAMemberOfAWrongTypeNamesIt() throws Exception {
        final PoreloContext context = removalContext("guarded", false);
        runner.answering(
                " join ", "{\"where\":{\"homeserver\":7711},\"user\":\"@carol\",\"room\":\"!r\"}");

        assertThatThrownBy(
                        () ->
                                new TaskConversations(context)
                                        .join(context, project("guarded"), PLAN, "carol"))
                .isInstanceOf(TransportLifecycle.Refused.class)
                .hasMessageContaining("its where.homeserver cannot be read; nobody was listed")
                .hasMessageNotContaining("7711");
    }

    // Harm: a removal reported by a value nobody can read was shown as if the person were gone.
    @Test
    void aPartWhoseRemovedCannotBeReadNamesItAndThePersonStaysListed() throws Exception {
        final PoreloContext context = removalContext("guarded", true);
        runner.answering(" part ", "{\"removed\":7711}");

        final TalkReply reply =
                talk(context, "remove", "-p", "p", "--conversation", "plan-1", "alice");

        assertThat(reply.code()).as("refused").isEqualTo(69);
        assertThat(reply.err())
                .contains("answered part with no removal outcome", "removed")
                .doesNotContain("7711");
        assertThat(Conversations.members(context, project("guarded"), PLAN))
                .as("the person stays listed")
                .containsEntry("alice", "@alice");
    }

    @Test
    void aPartAnsweringKeptIsNoRemovalOutcomeAndThePersonStaysListed() throws Exception {
        // The transport answers {} or {"removed":...}; anything else is not read as a removal.
        final PoreloContext context = removalContext("guarded", true);
        runner.answering(" part ", "{\"kept\":\"@alice\",\"why\":\"belongs to another room\"}");

        final TalkReply reply =
                talk(context, "remove", "-p", "p", "--conversation", "plan-1", "alice");

        assertThat(reply.code()).as("an answer with no removal is refused").isEqualTo(69);
        assertThat(reply.err()).contains("answered part with no removal outcome");
        assertThat(Conversations.members(context, project("guarded"), new Chat("p", "plan-1")))
                .as("the person stays listed")
                .containsEntry("alice", "@alice");
    }

    // Harm: an answer without its user was listed under the person's own name, and one without
    // its room or server gave a client a login that leads nowhere.
    @ParameterizedTest
    @ValueSource(
            strings = {
                "{\"where\":{\"homeserver\":\"https://example.org\"},\"room\":\"!r\"}",
                "{\"where\":{\"homeserver\":\"https://example.org\"},\"user\":\" \","
                        + "\"room\":\"!r\"}",
                "{\"where\":{\"homeserver\":\"https://example.org\"},\"user\":\"@carol\"}",
                "{\"where\":{\"homeserver\":\"https://example.org\"},\"user\":\"@carol\","
                        + "\"room\":\"\"}",
                "{\"where\":{},\"user\":\"@carol\",\"room\":\"!r\"}",
                "{\"where\":\"https://example.org\",\"user\":\"@carol\",\"room\":\"!r\"}",
                "{\"user\":\"@carol\",\"room\":\"!r\"}",
                "{\"where\":{\"homeserver\":\"http://127.0.0.1\",\"loopback\":true,"
                        + "\"port\":0},\"user\":\"@carol\",\"room\":\"!r\"}",
                "{\"where\":{\"homeserver\":\"http://127.0.0.1\",\"loopback\":true,"
                        + "\"port\":65536},\"user\":\"@carol\",\"room\":\"!r\"}",
                "{\"where\":{\"homeserver\":\"http://127.0.0.1\",\"loopback\":true},"
                        + "\"user\":\"@carol\",\"room\":\"!r\"}"
            })
    void aJoinAnswerWithoutItsUserRoomOrServerIsRefusedAndListsNoMember(final String answer)
            throws Exception {
        gateOnly = true;
        final PoreloContext context = removalContext("guarded", false);
        runner.answering(" join ", answer);

        assertThatThrownBy(
                        () ->
                                new TaskConversations(context)
                                        .join(
                                                context,
                                                project("guarded"),
                                                new Chat("p", "plan-1"),
                                                "carol"))
                .as("refused as an answer the transport owes")
                .isInstanceOfSatisfying(
                        TransportLifecycle.Refused.class,
                        ex -> assertThat(ex.code()).isEqualTo(76));
        assertThat(Conversations.members(context, project("guarded"), new Chat("p", "plan-1")))
                .as("nobody is listed for an answer that names no account")
                .doesNotContainKey("carol");
    }

    @ParameterizedTest
    @ValueSource(strings = {"--reset", "--display=Carol", "--into-vault=talk-carol"})
    void talkJoinTakesNoOptionTheTransportsJoinDoesNotTake(final String option) throws Exception {
        // Nothing the transport would refuse is offered to the person.
        final PoreloContext context = removalContext("guarded", false);
        final int before = runner.invocations().size();

        final TalkReply reply =
                talk(context, "join", "-p", "p", "--conversation", "plan-1", "carol", option);

        assertThat(reply.code()).as("an unknown option is a usage error").isEqualTo(64);
        assertThat(reply.err()).contains("Unknown option");
        assertThat(runner.invocations()).as("no transport ran").hasSize(before);
    }

    @Test
    void aRemovedPersonIsPartedByTheTransportAndNoLongerListed() throws Exception {
        // Revocation must reach the transport with its credentials before local access is removed.
        final PoreloContext context = removalContext("guarded", true);
        runner.answering(" part ", "{\"removed\":\"@alice\"}");
        final Path previous =
                Files.createLink(dir.resolve("previous-members.json"), memberFile(context));
        final byte[] before = Files.readAllBytes(previous);

        final TalkReply reply =
                talk(context, "remove", "-p", "p", "--conversation", "plan-1", "alice");

        assertThat(reply.code()).as("the removal succeeds").isZero();
        assertThat(reply.out())
                .as("the removed account is identified")
                .isEqualTo("removed   alice (@alice)\n");
        final var part = runner.only(" part ");
        assertThat(
                        part.arguments()
                                .subList(part.arguments().indexOf("part"), part.arguments().size()))
                .as(
                        "part receives only the project and person, even when the transport takes login")
                .containsExactly(
                        "part", "--project", "p", "--conversation", "plan-1", "--person", "alice");
        assertThat(part.environment())
                .as("the account and project credentials reach part")
                .containsEntry("ADMIN", "a-1")
                .containsEntry("POLLER", "p-1");
        assertThat(org.fuin.porelo.contracts.base.Json.parse(part.input()))
                .as("the settings reach stdin: none, as the project names no homeserver")
                .isEqualTo(Map.of());
        assertThat(part.describe())
                .as("credentials never become arguments")
                .doesNotContain("a-1", "p-1");
        assertThat(Files.readAllBytes(previous))
                .as("publishing a new list replaces the file rather than modifying its old inode")
                .isEqualTo(before);
        assertThat(Conversations.members(context, project("guarded"), new Chat("p", "plan-1")))
                .as("only the removed person disappears")
                .containsExactlyEntriesOf(Map.of("bob", "@bob"));
        assertThat(talk(context, "members", "-p", "p", "--conversation", "plan-1").out())
                .as("the command reads the changed membership")
                .contains("PERSON", "ACCOUNT", "bob", "@bob")
                .doesNotContain("alice");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {75, 77, 78})
    void aRefusedPartLeavesThePersonListedAndExitsAsJoinDoes(int code) throws Exception {
        // A failed remote revocation must never be reported or recorded as a successful one.
        final PoreloContext context = removalContext("guarded", true);
        runner.failing(" part ", code, "membership cannot be changed");
        runner.failing(" join ", code, "membership cannot be changed");
        final byte[] before = Files.readAllBytes(memberFile(context));

        final TalkReply reply =
                talk(context, "remove", "-p", "p", "--conversation", "plan-1", "alice");
        final TalkReply joined =
                talk(context, "join", "-p", "p", "--conversation", "plan-1", "carol");

        assertThat(reply.code())
                .as("part uses join's transport refusal mapping")
                .isEqualTo(69)
                .isEqualTo(joined.code());
        assertThat(reply.err())
                .as("the transport's refusal reaches the person")
                .contains("membership cannot be changed", "exit " + code);
        assertThat(Files.readAllBytes(memberFile(context)))
                .as("a refused part leaves the list byte for byte unchanged")
                .isEqualTo(before);
        assertThat(Conversations.members(context, project("guarded"), new Chat("p", "plan-1")))
                .as("the refused person stays listed")
                .containsEntry("alice", "@alice");
    }

    @Test
    void aTransportWithoutPartIsNeverAskedToRemoveAPerson() throws Exception {
        // An unsupported lifecycle verb must not cause a destructive fallback.
        final PoreloContext context = removalContext("guarded", false);
        final int before = runner.invocations().size();

        final TalkReply reply =
                talk(context, "remove", "-p", "p", "--conversation", "plan-1", "alice");

        assertThat(reply.code()).as("unsupported removal is unavailable").isEqualTo(69);
        assertThat(reply.err())
                .as("the refusal identifies the transport and missing verb")
                .contains("room", "part");
        assertThat(
                        runner.invocations().subList(before, runner.invocations().size()).stream()
                                // The fence's question to pasta about its options reads only.
                                .filter(command -> !command.arguments().getLast().equals("--help"))
                                .toList())
                .as("only describe may run to discover support")
                .allSatisfy(
                        command ->
                                assertThat(command.arguments())
                                        .as("no lifecycle runs")
                                        .contains("describe"));
        assertThat(Conversations.members(context, project("guarded"), new Chat("p", "plan-1")))
                .as("unsupported removal preserves membership")
                .containsEntry("alice", "@alice");
    }

    @Test
    void aPersonNotListedIsRefusedWithoutRunningTheTransport() throws Exception {
        // A mistyped name must not revoke an account or contact the transport.
        final PoreloContext context = removalContext("guarded", true);
        final int before = runner.invocations().size();

        final TalkReply reply =
                talk(context, "remove", "-p", "p", "--conversation", "plan-1", "nobody");

        assertThat(reply.code()).as("an unknown member is a usage refusal").isEqualTo(64);
        assertThat(reply.err())
                .as("the refusal points to the available member list")
                .isEqualTo(
                        "porelo: 'nobody' has not joined conversation 'plan-1' of p; 'porelo talk"
                                + " members --project p --conversation plan-1' lists who has\n");
        assertThat(runner.invocations())
                .as("no transport command runs for an unknown person")
                .hasSize(before);
    }

    @Test
    void anAccountAlreadyGoneStillRemovesThePersonFromTheList() throws Exception {
        // Retry after remote removal must finish local revocation rather than leave stale access.
        final PoreloContext context = removalContext("guarded", true);
        runner.answering(" part ", "{}");

        final TalkReply reply =
                talk(context, "remove", "-p", "p", "--conversation", "plan-1", "alice");

        assertThat(reply.code()).as("an empty answer completes removal").isZero();
        assertThat(reply.out())
                .as("nothing left is distinct from a newly removed account")
                .isEqualTo("removed   alice (nothing was left in the room)\n");
        assertThat(Conversations.members(context, project("guarded"), new Chat("p", "plan-1")))
                .as("an empty answer also revokes membership")
                .doesNotContainKey("alice");
    }

    @Test
    void membersAndRemovalRefuseAProjectNoTransportKeepsConversationsForAsJoinDoes()
            throws Exception {
        // A project with no conversation must not be mistaken for an empty room or acted on.
        final PoreloContext context = removalContext("guarded", true);
        Files.writeString(
                dir.resolve("project.yml"),
                "project:\n  name: p\n  security_class: guarded\nimage:\n  from: ubuntu:24.04\n");
        Files.delete(TransportDirectory.of(context.paths().messaging()).find("room"));
        final TalkReply joined = join(context, "plan-1");
        assertThat(joined.code()).as("no transport is unavailable").isEqualTo(69);
        assertThat(joined.err()).contains("no installed transport keeps conversations");
        refusedAs(joined, remove(context, "plan-1"));
        refusedAs(joined, members(context, "plan-1"));
    }

    @Test
    void membersAndRemovalRefuseANameNoConversationCanHaveAsJoinDoes() throws Exception {
        // Such a name must not be mistaken for an empty room or acted on.
        final PoreloContext context = removalContext("guarded", true);
        final TalkReply joined = join(context, "../q");
        assertThat(joined.code()).as("no conversation's name is a usage refusal").isEqualTo(64);
        refusedAs(joined, members(context, "../q"));
        refusedAs(joined, remove(context, "../q"));
    }

    private TalkReply join(final PoreloContext context, final String conversation) {
        return talk(context, "join", "-p", "p", "--conversation", conversation, "alice");
    }

    private TalkReply members(final PoreloContext context, final String conversation) {
        return talk(context, "members", "-p", "p", "--conversation", conversation);
    }

    private TalkReply remove(final PoreloContext context, final String conversation) {
        return talk(context, "remove", "-p", "p", "--conversation", conversation, "alice");
    }

    private static void refusedAs(final TalkReply joined, final TalkReply reply) {
        assertThat(reply.err()).as("the same state has join's explanation").isEqualTo(joined.err());
        assertThat(reply.code()).as("and join's exit").isEqualTo(joined.code());
    }

    @Test
    void anEmptyConversationListsNobodyWithoutCallingTheTransport() throws Exception {
        // A local listing must not need network access or confuse no members with a failure.
        final PoreloContext context = removalContext("guarded", true);
        Files.writeString(memberFile(context), "{}");
        final int before = runner.invocations().size();

        final TalkReply reply = talk(context, "members", "-p", "p", "--conversation", "plan-1");

        assertThat(reply.code()).as("empty membership is successful").isZero();
        assertThat(reply.out())
                .as("an empty conversation is identified")
                .isEqualTo("nobody has joined conversation 'plan-1' of p\n");
        assertThat(runner.invocations()).as("listing never runs the transport").hasSize(before);
    }

    @Test
    void aRemovedPersonsIncomingWordsAreNotDeliveredToATask() throws Exception {
        // Revoking membership must also revoke delivery of unsigned person messages.
        final PoreloContext context = removalContext("guarded", true);
        runner.answering(" part ", "{}");
        final Mailbox review = mailbox("porelo-p-review");
        final var group = List.of(member("porelo-p-review", review, "p", "room"));
        final Path inbound =
                Files.createDirectories(
                        context.paths().xdg().state().resolve("transport/room/inbound/p/plan-1"));
        Files.writeString(
                inbound.resolve("before--room-person-one.json"),
                "{\"sender\":\"@alice\",\"body\":\"before\",\"to\":[]}");
        final var conversations =
                new TransportConversations(
                        TransportConversations.Parts.of(context),
                        TransportDirectory.of(context.paths().messaging()));
        assertThat(conversations.pass(group).handed())
                .as("the joined person reaches the task before removal")
                .isNotEmpty();
        final List<Path> delivered;
        try (var files = Files.walk(review.root())) {
            delivered = files.filter(Files::isRegularFile).toList();
        }
        assertThat(talk(context, "remove", "-p", "p", "--conversation", "plan-1", "alice").code())
                .as("the person is removed")
                .isZero();
        Files.writeString(
                inbound.resolve("after--room-person-two.json"),
                "{\"sender\":\"@alice\",\"body\":\"after\",\"to\":[]}");

        final var outcome = conversations.pass(group);

        assertThat(outcome.handed()).as("a removed sender reaches no task").isEmpty();
        assertThat(outcome.failures())
                .as("the membership check explains the dropped line")
                .anySatisfy(
                        said ->
                                assertThat(said)
                                        .as("the sender is no longer admitted")
                                        .contains("@alice", "not in the project's conversation"));
        try (var files = Files.walk(review.root())) {
            assertThat(files.filter(Files::isRegularFile).toList())
                    .as("no file from the removed person reaches the mailbox")
                    .containsExactlyInAnyOrderElementsOf(delivered);
        }
    }

    private PoreloContext removalContext(String securityClass, boolean offersPart)
            throws Exception {
        runner.answering(
                "describe",
                "{"
                        + TransportFixture.SERVICES
                        + "\"scheme\":\"room\",\"poll\":true,\"persons\":true,\"takes\":[\"login\"],\"conversations\":true,\"lifecycle\":[\"setup\",\"join\",\"settings\""
                        + (offersPart ? ",\"part\"" : "")
                        + "]}");
        runner.answering(
                " setup ",
                "{\"account\":{\"ADMIN\":\"a-1\"},\"secrets\":{\"POLLER\":\"p-1\"},\"conversation\":\"!room-p\",\"reaches\":[\"127.0.0.1\"]}");
        runner.answering(" join ", JOINED_ALICE);
        final PoreloContext context = context().asking(prompt -> PASSPHRASE.clone());
        Files.createDirectories(context.vault().path().getParent());
        emptyVault(context);
        assertThat(
                        context.openerAsking(
                                false, new java.io.PrintWriter(java.io.Writer.nullWriter())))
                .as("the fixture opens its vault without a kernel keyring")
                .isPresent();
        final String yaml =
                "project:\n  name: p\n  security_class: "
                        + securityClass
                        + "\nimage:\n  from: ubuntu:24.04\nmail:\n  transports:\n    room: {}\n";
        final Path file = dir.resolve("project.yml");
        Files.writeString(file, yaml);
        new ProjectRegistry(context.paths().projects().projectRegistry()).remember("p", file);
        new TaskConversations(context)
                .join(context, project(securityClass), new Chat("p", "plan-1"), "alice");
        final Map<String, String> members =
                new LinkedHashMap<>(
                        Conversations.members(
                                context, project(securityClass), new Chat("p", "plan-1")));
        members.put("bob", "@bob");
        Files.writeString(memberFile(context), org.fuin.porelo.contracts.base.Json.write(members));
        return context;
    }

    private Path memberFile(PoreloContext context) {
        return context.paths().xdg().state().resolve("transport/room/members/p/plan-1.json");
    }

    private record TalkReply(int code, String out, String err) {}

    private TalkReply talk(PoreloContext context, String... arguments) {
        final var out = new java.io.StringWriter();
        final var err = new java.io.StringWriter();
        final var cli = new picocli.CommandLine(new TalkCommand(), new PoreloFactory(context));
        cli.setOut(new java.io.PrintWriter(out));
        cli.setErr(new java.io.PrintWriter(err));
        return new TalkReply(cli.execute(arguments), out.toString(), err.toString());
    }

    @Test
    void aWordToHelpersIsAnsweredOnceAsTheProjectWithoutWakingAnyTask() throws Exception {
        // A helper mention must not wake tasks or use their credentials to answer for the relay.
        answerToHelpers(0, false);
    }

    @Test
    void aWordToHelpersIsAnsweredWithTheProjectsSecretOnTheInputOfATransportTakingItSo()
            throws Exception {
        answerToHelpers(0, true);
    }

    @Test
    void aFailedHelperAnswerLeavesNoFilesAndWakesNoTaskAndIsNeverRetried() throws Exception {
        // A failed answer must not wake tasks or keep files that send it again on the next pass.
        answerToHelpers(TransportSend.TEMPORARY, false);
    }

    // Move 3: the room showed each task by its account, "porelo-porelo-pi", where the persons
    // wrote to "Agent Pi".
    @Test
    void aTaskIsEnrolledUnderItsAgentNameWhereTheTransportShowsOne() throws Exception {
        runner.answering(
                "describe",
                "{"
                        + TransportFixture.SERVICES
                        + "\"scheme\":\"room\",\"poll\":true,\"display\":true,"
                        + "\"conversations\":true,\"lifecycle\":[\"setup\",\"enroll\"]}");
        runner.answering(
                "setup",
                "{\"account\":{\"ADMIN\":\"a-1\"},\"secrets\":{\"POLLER\":\"p-1\"},\"conversation\":\"!room-p\",\"reaches\":[\"127.0.0.1\"]}");
        runner.answering("enroll", "{\"secrets\":{\"TASK\":\"t-1\"}}");
        final PoreloContext context = context().asking(prompt -> PASSPHRASE.clone());
        Files.createDirectories(context.vault().path().getParent());
        emptyVault(context);
        assertThat(
                        context.openerAsking(
                                false, new java.io.PrintWriter(java.io.Writer.nullWriter())))
                .isPresent();
        final TransportLifecycle lifecycle =
                TransportLifecycle.of(
                        TransportLifecycle.Parts.of(context),
                        TransportDirectory.of(context.paths().messaging()));
        lifecycle.setup("room", new Chat("p", "plan-1"), Map.of());

        lifecycle.enroll("room", new Chat("p", "plan-1"), "porelo-p-unit", Map.of());
        LegacyTaskFixture.record(context, "porelo-porelo-pi", "porelo", "a".repeat(64));
        lifecycle.enroll("room", new Chat("porelo", "plan-1"), "porelo-porelo-pi", Map.of());

        final List<List<String>> enrolled =
                runner.invocations().stream()
                        .map(org.fuin.porelo.core.process.Command::arguments)
                        .filter(arguments -> arguments.contains("enroll"))
                        .toList();
        assertThat(enrolled)
                .extracting(arguments -> arguments.get(arguments.indexOf("--display") + 1))
                .containsExactly("Agent Unit", "Agent Pi");
    }

    /** A room whose transport shows the name it is given for each task, set up for project p. */
    private TransportLifecycle room() throws Exception {
        return room("{\"TASK\":\"t-1\"}");
    }

    /** The stand-in transport, its enroll printing these task secrets. */
    private TransportLifecycle room(final String taskSecrets) throws Exception {
        return room(taskSecrets, "{\"POLLER\":\"p-1\"}", false);
    }

    /** The stand-in transport, whose enroll says the task leaves its room when it stops. */
    private TransportLifecycle roomLeaving() throws Exception {
        return room("{\"TASK\":\"t-1\"}", "{\"POLLER\":\"p-1\"}", true);
    }

    /** The stand-in transport, its setup printing these project secrets, its enroll these. */
    private TransportLifecycle room(
            final String taskSecrets, final String projectSecrets, final boolean leaves)
            throws Exception {
        runner.answering(
                "describe",
                "{"
                        + TransportFixture.SERVICES
                        + "\"scheme\":\"room\",\"poll\":true,\"display\":true,"
                        + "\"conversations\":true,\"lifecycle\":[\"setup\",\"enroll\",\"retire\"]}");
        runner.answering(
                "setup",
                "{\"account\":{\"ADMIN\":\"a-1\"},\"secrets\":"
                        + projectSecrets
                        + ",\"conversation\":\"!room-p\",\"reaches\":[\"127.0.0.1\"]}");
        runner.answering(
                "enroll", "{\"secrets\":" + taskSecrets + (leaves ? ",\"leaves\":true" : "") + "}");
        runner.answering(" retire ", "{}");
        final PoreloContext context = context().asking(prompt -> PASSPHRASE.clone());
        Files.createDirectories(context.vault().path().getParent());
        emptyVault(context);
        assertThat(
                        context.openerAsking(
                                false, new java.io.PrintWriter(java.io.Writer.nullWriter())))
                .as("the fixture opens its vault without a kernel keyring")
                .isPresent();
        final TransportLifecycle lifecycle =
                TransportLifecycle.of(
                        TransportLifecycle.Parts.of(context),
                        TransportDirectory.of(context.paths().messaging()));
        lifecycle.setup("room", new Chat("p", "plan-1"), Map.of());
        return lifecycle;
    }

    /** The name each enroll so far handed the transport, in order. */
    private List<String> shown() {
        return runner.invocations().stream()
                .map(org.fuin.porelo.core.process.Command::arguments)
                .filter(arguments -> arguments.contains("enroll"))
                .map(
                        arguments ->
                                arguments.contains("--display")
                                        ? arguments.get(arguments.indexOf("--display") + 1)
                                        : "")
                .toList();
    }

    /**
     * Writes the names the room already shows the project's tasks by, as earlier enrolls kept them.
     */
    private void holding(final Map<String, String> names) throws IOException {
        final Path file =
                context().paths().xdg().state().resolve("transport/room/displays/p/plan-1.json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, org.fuin.porelo.contracts.base.Json.write(names));
    }

    /** Records a task made under the new container name, with its own task name. */
    private void recorded(final PoreloContext context, final String container, final String task)
            throws IOException {
        LegacyTaskFixture.record(context, container, "p", "b".repeat(64));
        LegacyTaskFixture.inConversation(context, container, "plan-1");
        final Path sidecar = context.paths().tasks().taskRecord(container).resolve("sidecar.json");
        Files.writeString(
                sidecar, Files.readString(sidecar).replace("{", "{\"task\":\"" + task + "\","));
    }

    /** The task name each call of a verb so far handed the transport, in order. */
    private List<String> tasksGiven(final String verb) {
        return runner.invocations().stream()
                .map(org.fuin.porelo.core.process.Command::arguments)
                .filter(arguments -> arguments.contains(verb) && arguments.contains("--task"))
                .map(arguments -> arguments.get(arguments.indexOf("--task") + 1))
                .toList();
    }

    @Test
    void aTaskMadeUnderTheNewNameJoinsAndLeavesUnderTheContractsName() throws Exception {
        // Joined as porelo-p_unit, the room's members read it as nobody's task, and a person or a
        // rehearsal waiting on the project's running tasks finds none.
        final TransportLifecycle lifecycle = room();
        recorded(context(), "porelo-p_unit", "unit");

        lifecycle.enroll("room", new Chat("p", "plan-1"), "porelo-p_unit", "scout", Map.of());
        lifecycle.retire("room", new Chat("p", "plan-1"), "porelo-p_unit", Map.of());

        assertThat(tasksGiven("enroll"))
                .as("enrolled under the transport contract's name")
                .containsExactly("porelo-p-unit");
        assertThat(tasksGiven("retire"))
                .as("retired under the name it was enrolled by")
                .containsExactly("porelo-p-unit");
    }

    @Test
    void aTaskOfAProjectWhoseShortNameBeginsWithTheProjectsJoinsUnderItsOwnTask() throws Exception {
        // porelo-p-a_unit begins 'porelo-p-' and was handed on as the contract's name itself,
        // which reads as project p's task 'a_unit'.
        final TransportLifecycle lifecycle = room();
        recorded(context(), "porelo-p-a_unit", "unit");
        final Path sidecar =
                context().paths().tasks().taskRecord("porelo-p-a_unit").resolve("sidecar.json");
        Files.writeString(
                sidecar, Files.readString(sidecar).replace("{", "{\"projectShort\":\"p-a\","));

        lifecycle.enroll("room", new Chat("p", "plan-1"), "porelo-p-a_unit", "scout", Map.of());
        lifecycle.retire("room", new Chat("p", "plan-1"), "porelo-p-a_unit", Map.of());

        assertThat(tasksGiven("enroll"))
                .as("enrolled under the contract's name of its own task")
                .containsExactly("porelo-p-unit");
        assertThat(tasksGiven("retire"))
                .as("retired under the name it was enrolled by")
                .containsExactly("porelo-p-unit");
    }

    @Test
    void aStoppedTaskOnACentralHomeserverLeavesItsRoomAndItsNextStartBringsItBack()
            throws Exception {
        // Left in the room, a stopped task is counted among the project's running tasks.
        final TransportLifecycle lifecycle = roomLeaving();
        recorded(context(), "porelo-p_unit", "unit");
        lifecycle.enroll("room", new Chat("p", "plan-1"), "porelo-p_unit", "scout", Map.of());

        final boolean left =
                lifecycle.leave("room", new Chat("p", "plan-1"), "porelo-p_unit", Map.of());
        lifecycle.enroll("room", new Chat("p", "plan-1"), "porelo-p_unit", "scout", Map.of());

        assertThat(left).as("it left").isTrue();
        assertThat(tasksGiven("retire"))
                .as("retired at the stop, under the name it was enrolled by")
                .containsExactly("porelo-p-unit");
        assertThat(tasksGiven("enroll"))
                .as("enrolled again at the next start")
                .containsExactly("porelo-p-unit", "porelo-p-unit");
    }

    @Test
    void aTaskWhoseContainerEndedWithoutAStopLeavesItsRoomAtTheSweepOnce() throws Exception {
        // It exited, crashed, or the machine was off: no stop ran, and "@room" waited for it.
        final TransportLifecycle lifecycle = roomLeaving();
        lifecycle.enroll("room", new Chat("p", "plan-1"), "porelo-p-unit", "scout", Map.of());
        lifecycle.enroll("room", new Chat("p", "plan-1"), "porelo-p-other", "scout", Map.of());
        final List<String> failed = new java.util.ArrayList<>();

        final List<String> left =
                lifecycle.leaveEnded(
                        "room",
                        new Chat("p", "plan-1"),
                        Map.of(),
                        "porelo-p-other"::equals,
                        (task, why) -> failed.add(task));
        final List<String> again =
                lifecycle.leaveEnded(
                        "room",
                        new Chat("p", "plan-1"),
                        Map.of(),
                        "porelo-p-other"::equals,
                        (task, why) -> failed.add(task));

        assertThat(left).as("the ended one left").containsExactly("porelo-p-unit");
        assertThat(again).as("a second sweep finds it no more").isEmpty();
        assertThat(tasksGiven("retire")).as("retired once").containsExactly("porelo-p-unit");
        assertThat(lifecycle.enrolled("room", new Chat("p", "plan-1")))
                .as("the running one stays")
                .containsExactly("porelo-p-other");
        assertThat(failed).isEmpty();
    }

    @Test
    void aSweepAsksNothingOfAnEndedTaskOnItsOwnHomeserver() throws Exception {
        // There retire ends the account for good: an ended task keeps it, as a stopped one does.
        final TransportLifecycle lifecycle = room("{\"TASK\":\"t-1\"}");
        lifecycle.enroll("room", new Chat("p", "plan-1"), "porelo-p-unit", "scout", Map.of());

        final List<String> left =
                lifecycle.leaveEnded(
                        "room",
                        new Chat("p", "plan-1"),
                        Map.of(),
                        task -> false,
                        (task, why) -> {});

        assertThat(left).isEmpty();
        assertThat(tasksGiven("retire")).as("no retire").isEmpty();
        assertThat(lifecycle.enrolled("room", new Chat("p", "plan-1")))
                .containsExactly("porelo-p-unit");
    }

    @Test
    void aLockedVaultLeavesNothingAndTheSweepAfterItOpensDoes() throws Exception {
        // A locked vault reads no secret, so it holds no secret to retire the account with.
        roomLeaving().enroll("room", new Chat("p", "plan-1"), "porelo-p-unit", "scout", Map.of());
        context().forgetTyped();
        final PoreloContext locked = context();
        Assumptions.assumeTrue(locked.opener().isEmpty(), "the vault is locked");

        final List<String> whileLocked =
                TransportLifecycle.of(
                                TransportLifecycle.Parts.of(locked),
                                TransportDirectory.of(locked.paths().messaging()))
                        .leaveEnded(
                                "room",
                                new Chat("p", "plan-1"),
                                Map.of(),
                                task -> false,
                                (task, why) -> {});
        final PoreloContext open = context().asking(prompt -> PASSPHRASE.clone());
        assertThat(open.openerAsking(false, new java.io.PrintWriter(java.io.Writer.nullWriter())))
                .as("opened again")
                .isPresent();
        final List<String> opened =
                TransportLifecycle.of(
                                TransportLifecycle.Parts.of(open),
                                TransportDirectory.of(open.paths().messaging()))
                        .leaveEnded(
                                "room",
                                new Chat("p", "plan-1"),
                                Map.of(),
                                task -> false,
                                (task, why) -> {});

        assertThat(whileLocked).as("nothing while locked").isEmpty();
        assertThat(opened).as("left once it opened").containsExactly("porelo-p-unit");
        assertThat(tasksGiven("retire")).containsExactly("porelo-p-unit");
    }

    @Test
    void aStartThatHoldsTheTasksNameIsNotTakenOutOfItsRoom() throws Exception {
        // Looked at and left without the name's lock, a start that enrolled in between had its
        // fresh account forgotten by the retire.
        final TransportLifecycle lifecycle = roomLeaving();
        lifecycle.enroll("room", new Chat("p", "plan-1"), "porelo-p-unit", "scout", Map.of());
        final PoreloContext starting = context();
        final Thread start =
                Thread.ofPlatform()
                        .start(
                                () -> {
                                    try {
                                        new TaskReservations(starting)
                                                .reserve(
                                                        "p",
                                                        "unit",
                                                        "porelo-p-unit",
                                                        java.util.UUID.randomUUID().toString());
                                    } catch (IOException ex) {
                                        throw new java.io.UncheckedIOException(ex);
                                    }
                                });
        start.join(5_000);

        final List<String> left =
                lifecycle.leaveEnded(
                        "room",
                        new Chat("p", "plan-1"),
                        Map.of(),
                        task -> false,
                        (task, why) -> {});

        assertThat(left).as("its start holds the name").isEmpty();
        assertThat(tasksGiven("retire")).as("no retire").isEmpty();
        assertThat(lifecycle.enrolled("room", new Chat("p", "plan-1")))
                .containsExactly("porelo-p-unit");
    }

    @Test
    void aProjectWhoseSweepFailsKeepsNoOtherFromLeaving() throws Exception {
        // One project's failure ended the sweep, and every project after it waited for ever.
        final TransportLifecycle lifecycle = roomLeaving();
        // A context holds its own vault session: the sweep's opens the vault as the lifecycle's
        // did, or it sees no secret to retire a task with and lets none leave.
        final PoreloContext context = context().asking(prompt -> PASSPHRASE.clone());
        assertThat(
                        context.openerAsking(
                                false, new java.io.PrintWriter(java.io.Writer.nullWriter())))
                .as("the sweep's vault is open")
                .isPresent();
        for (final String name : List.of("a", "p")) {
            final Path file = dir.resolve(name + ".yml");
            Files.writeString(
                    file,
                    "project:\n  name: "
                            + name
                            + "\n  security_class: guarded\nimage:\n  from: ubuntu:24.04\n"
                            + "mail:\n  transports:\n    room: {}\n");
            new ProjectRegistry(context.paths().projects().projectRegistry()).remember(name, file);
        }
        lifecycle.setup("room", new Chat("a", "plan-1"), Map.of());
        lifecycle.enroll("room", new Chat("a", "plan-1"), "porelo-a-unit", "scout", Map.of());
        lifecycle.enroll("room", new Chat("p", "plan-1"), "porelo-p-unit", "scout", Map.of());
        final List<String> failed = new java.util.ArrayList<>();

        final List<String> left =
                new TaskConversations(context)
                        .sweep(
                                context,
                                task -> {
                                    if (task.startsWith("porelo-a-")) {
                                        throw new IllegalStateException("a cannot be read");
                                    }
                                    return false;
                                },
                                (key, sentence) -> failed.add(key));

        assertThat(left).as("p's task left all the same").containsExactly("porelo-p-unit room");
        assertThat(failed).as("a's said").containsExactly("porelo-a-unit room");
        assertThat(tasksGiven("retire")).containsExactly("porelo-p-unit");
    }

    @Test
    void aTaskTheTransportCannotRetireNowIsSaidAndTriedAgainAtTheNextSweep() throws Exception {
        final TransportLifecycle lifecycle = roomLeaving();
        lifecycle.enroll("room", new Chat("p", "plan-1"), "porelo-p-unit", "scout", Map.of());
        runner.failing(" retire ", 1, "", "homeserver down");
        final List<String> failed = new java.util.ArrayList<>();

        final List<String> first =
                lifecycle.leaveEnded(
                        "room",
                        new Chat("p", "plan-1"),
                        Map.of(),
                        task -> false,
                        (task, why) -> failed.add(task));
        runner.answering(" retire ", "{}");
        final List<String> second =
                lifecycle.leaveEnded(
                        "room",
                        new Chat("p", "plan-1"),
                        Map.of(),
                        task -> false,
                        (task, why) -> failed.add(task));

        assertThat(first).isEmpty();
        assertThat(failed).containsExactly("porelo-p-unit");
        assertThat(second).containsExactly("porelo-p-unit");
    }

    @Test
    void aStoppedTaskWhoseEnrollSaidNothingOfLeavingStaysInItsRoom() throws Exception {
        // There retire may deactivate the account for good: a stop must never ask for it.
        final TransportLifecycle lifecycle = room("{\"TASK\":\"t-1\"}");
        lifecycle.enroll("room", new Chat("p", "plan-1"), "porelo-p-unit", "scout", Map.of());

        assertThat(lifecycle.leave("room", new Chat("p", "plan-1"), "porelo-p-unit", Map.of()))
                .as("nothing left")
                .isFalse();
        assertThat(tasksGiven("retire")).as("no retire").isEmpty();
    }

    @Test
    void onlyTheTasksOwnEnrollSaysItLeaves() throws Exception {
        // Another task's, or another setup's, record must not make a retire that would end an
        // account for good.
        final TransportLifecycle lifecycle = roomLeaving();
        lifecycle.enroll("room", new Chat("p", "plan-1"), "porelo-p-unit", "scout", Map.of());
        runner.answering("enroll", "{\"secrets\":{\"TASK\":\"t-2\"}}");
        lifecycle.enroll("room", new Chat("p", "plan-1"), "porelo-p-other", "scout", Map.of());

        assertThat(lifecycle.leave("room", new Chat("p", "plan-1"), "porelo-p-other", Map.of()))
                .as("its own enroll did not say it")
                .isFalse();
        assertThat(lifecycle.leave("room", new Chat("p", "plan-1"), "porelo-p-unit", Map.of()))
                .as("its own did")
                .isTrue();
    }

    @Test
    void aTaskMadeBeforeKeepsItsName() throws Exception {
        // Its account exists under the name it has: another would be a second account.
        final TransportLifecycle lifecycle = room();

        lifecycle.enroll("room", new Chat("p", "plan-1"), "porelo-p-unit", "scout", Map.of());

        assertThat(tasksGiven("enroll"))
                .as("a task made before is enrolled as it was")
                .containsExactly("porelo-p-unit");
    }

    @Test
    void aMemberNamedByTheContractsNameIsItsTasksContainer() throws Exception {
        // Read back by the contract's name alone, the member is no recorded container and the
        // whole member list is refused.
        final TransportLifecycle lifecycle = room();
        recorded(context(), "porelo-p_unit", "unit");
        lifecycle.enroll("room", new Chat("p", "plan-1"), "porelo-p_unit", "scout", Map.of());
        runner.answering(
                "describe",
                "{"
                        + TransportFixture.SERVICES
                        + "\"scheme\":\"room\",\"poll\":true,\"display\":true,\"secrets\":\"input\","
                        + "\"conversations\":true,\"lifecycle\":[\"setup\",\"enroll\",\"retire\",\"members\"]}");
        runner.answering(
                " members ",
                "{\"room\":\"!room-p\",\"members\":[{\"id\":\"@porelo-p-unit.me:x\","
                        + "\"shown\":\"Agent Unit\",\"state\":\"join\",\"kind\":\"task\","
                        + "\"task\":\"porelo-p-unit\"}]}");
        // The task runs: podman lists it with the id its record holds.
        runner.answering(
                " ps ",
                "porelo-p_unit\tUp 1 minute\t\t\tp\tguarded\t\t\t" + "b".repeat(64) + "\tunit\n");
        final TransportLifecycle asked =
                TransportLifecycle.of(
                        TransportLifecycle.Parts.of(context().asking(prompt -> PASSPHRASE.clone()))
                                .withFilesAndPrograms(
                                        OrganizationProjects.HOST_FILES,
                                        name -> Path.of("/usr/bin", name)),
                        TransportDirectory.of(context().paths().messaging()));

        assertThat(asked.members("room", new Chat("p", "plan-1"), Map.of(), false).members())
                .as("the member is the task's container")
                .extracting(RoomMembers.Member::task)
                .containsExactly("porelo-p_unit");
    }

    @Test
    void startsAtOnceMakeOneAccountAndEachTakesIt() throws Exception {
        // Each start that gives the transport no account secret has it make one of its own: the
        // first registers the person's account, the next finds it under another password and the
        // task never joins.
        final java.util.concurrent.atomic.AtomicInteger registered =
                new java.util.concurrent.atomic.AtomicInteger();
        final java.util.concurrent.CountDownLatch inside =
                new java.util.concurrent.CountDownLatch(1);
        final org.fuin.porelo.core.process.CommandRunner transport =
                command -> {
                    final List<String> arguments = command.arguments();
                    if (arguments.contains("describe")) {
                        return new org.fuin.porelo.core.process.CommandResult(
                                command,
                                0,
                                "{"
                                        + TransportFixture.named(command)
                                        + "\"scheme\":\"room\",\"poll\":true,"
                                        + "\"conversations\":true,\"lifecycle\":[\"setup\",\"enroll\",\"retire\"]}",
                                "");
                    }
                    if (!arguments.contains("setup")) {
                        return new org.fuin.porelo.core.process.CommandResult(command, 0, "{}", "");
                    }
                    String secret = command.environment().get("ADMIN");
                    if (secret == null) {
                        if (registered.incrementAndGet() > 1) {
                            return new org.fuin.porelo.core.process.CommandResult(
                                    command, 78, "", "the account exists with another password");
                        }
                        secret = "a-" + registered.get();
                        inside.countDown();
                        try {
                            Thread.sleep(1500);
                        } catch (InterruptedException ex) {
                            Thread.currentThread().interrupt();
                        }
                    }
                    return new org.fuin.porelo.core.process.CommandResult(
                            command,
                            0,
                            "{\"account\":{\"ADMIN\":\""
                                    + secret
                                    + "\"},\"secrets\":{\"POLLER\":\"p-1\"},"
                                    + "\"conversation\":\"!room-p\",\"reaches\":[\"127.0.0.1\"]}",
                            "");
                };
        final PoreloContext context = context(transport).asking(prompt -> PASSPHRASE.clone());
        Files.createDirectories(context.vault().path().getParent());
        emptyVault(context);
        assertThat(
                        context.openerAsking(
                                false, new java.io.PrintWriter(java.io.Writer.nullWriter())))
                .as("the fixture opens its vault without a kernel keyring")
                .isPresent();
        final java.util.concurrent.ExecutorService other =
                java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            final java.util.concurrent.Future<?> first =
                    other.submit(
                            () -> {
                                TransportLifecycle.of(
                                                TransportLifecycle.Parts.of(context),
                                                TransportDirectory.of(context.paths().messaging()))
                                        .setup("room", new Chat("p", "plan-1"), Map.of());
                                return null;
                            });
            assertThat(inside.await(10, java.util.concurrent.TimeUnit.SECONDS))
                    .as("the first start is making the account")
                    .isTrue();
            final TransportLifecycle second =
                    TransportLifecycle.of(
                            TransportLifecycle.Parts.of(context),
                            TransportDirectory.of(context.paths().messaging()));

            second.setup("room", new Chat("p", "plan-1"), Map.of());
            first.get(10, java.util.concurrent.TimeUnit.SECONDS);

            assertThat(registered.get()).as("one account is made").isEqualTo(1);
            assertThat(second.secrets("room", "account"))
                    .as("both keep the one account's secret")
                    .containsEntry("ADMIN", "a-1");
        } finally {
            other.shutdownNow();
        }
    }

    /**
     * A transport whose account is made per server: it refuses another server's account as a reset,
     * answers a settings call with the server as the person's instance, and records the account
     * each clear was handed.
     */
    private org.fuin.porelo.core.process.CommandRunner serversTransport(
            final List<String> cleared, final List<String> asked) {
        return command -> {
            final List<String> arguments = command.arguments();
            final Object read =
                    command.input() == null
                            ? Map.of()
                            : org.fuin.porelo.contracts.base.Json.parse(command.input());
            final Map<?, ?> top = read instanceof Map<?, ?> map ? map : Map.of();
            final Object server =
                    top.get("settings") instanceof Map<?, ?> named
                            ? named.get("homeserver")
                            : top.get("homeserver");
            if (arguments.contains("describe")) {
                return new org.fuin.porelo.core.process.CommandResult(
                        command,
                        0,
                        "{"
                                + TransportFixture.named(command)
                                + "\"scheme\":\"room\",\"poll\":true,"
                                + "\"conversations\":true,\"lifecycle\":[\"setup\",\"enroll\",\"settings\",\"clear\"]}",
                        "");
            }
            if (arguments.contains("settings")) {
                asked.add(String.valueOf(server));
                if ("refused".equals(server)) {
                    return new org.fuin.porelo.core.process.CommandResult(
                            command, 0, "{\"refused\":[\"no such server\"]}", "");
                }
                final String text = String.valueOf(server);
                return new org.fuin.porelo.core.process.CommandResult(
                        command,
                        0,
                        text.startsWith("inst:")
                                ? "{\"instance\":\"" + text.substring(5) + "\"}"
                                : "{\"person\":\"" + server + "\"}",
                        "");
            }
            if (arguments.contains("clear")) {
                if (!arguments.contains("--project")) {
                    // As the gate-only transport: every verb names its project.
                    return new org.fuin.porelo.core.process.CommandResult(
                            command, 64, "", "clear needs --project <name>");
                }
                // Which secrets each clear was handed: the one account's, and any relay's by name.
                cleared.add(
                        command.environment().get("ADMIN")
                                + " "
                                + arguments.get(arguments.indexOf("--project") + 1)
                                + java.util.stream.Stream.of("POLLER", "TASK")
                                        .filter(command.environment()::containsKey)
                                        .map(key -> " +" + key)
                                        .collect(java.util.stream.Collectors.joining()));
                return new org.fuin.porelo.core.process.CommandResult(
                        command, 0, "{\"removed\":[\"gone\"]}", "");
            }
            final String own = "acct-" + server;
            final String held = command.environment().get("ADMIN");
            if (held != null && !held.equals(own)) {
                return new org.fuin.porelo.core.process.CommandResult(
                        command,
                        78,
                        "",
                        "the homeserver was reset: its provisioning account is gone");
            }
            return new org.fuin.porelo.core.process.CommandResult(
                    command,
                    0,
                    arguments.contains("setup")
                            ? "{\"account\":{\"ADMIN\":\""
                                    + own
                                    + "\"},\"secrets\":{\"POLLER\":\"p-"
                                    + server
                                    + "\"},\"conversation\":\"!room\","
                                    + "\"reaches\":[\"127.0.0.1\"]}"
                            : "{\"secrets\":{\"TASK\":\"t-" + server + "\"}}",
                    "");
        };
    }

    // Harm: the account one server made is handed to a project on another server, which refuses
    // it as a reset, so the second project can never be set up or started until a person removes
    // the account by hand.
    @Test
    void twoProjectsOnTwoServersOfOneAccountAreEachSetUpAndStartedWithTheirOwnServersAccount()
            throws Exception {
        final org.fuin.porelo.core.process.CommandRunner transport =
                serversTransport(new java.util.ArrayList<>(), new java.util.ArrayList<>());
        final PoreloContext context = context(transport).asking(prompt -> PASSPHRASE.clone());
        Files.createDirectories(context.vault().path().getParent());
        emptyVault(context);
        assertThat(
                        context.openerAsking(
                                false, new java.io.PrintWriter(java.io.Writer.nullWriter())))
                .as("the fixture opens its vault without a kernel keyring")
                .isPresent();
        final TransportLifecycle lifecycle =
                TransportLifecycle.of(
                        TransportLifecycle.Parts.of(context),
                        TransportDirectory.of(context.paths().messaging()));
        final Map<String, Object> central = Map.of("homeserver", "https://central.example/");
        final Map<String, Object> own = Map.of("homeserver", "https://own.example/");

        lifecycle.setup("room", new Chat("a", "plan-1"), central);
        lifecycle.setup("room", new Chat("b", "plan-1"), own);
        LegacyTaskFixture.record(context, "porelo-a-unit", "a", "a".repeat(64));
        LegacyTaskFixture.record(context, "porelo-b-unit", "b", "b".repeat(64));
        lifecycle.enroll("room", new Chat("a", "plan-1"), "porelo-a-unit", central);
        lifecycle.enroll("room", new Chat("b", "plan-1"), "porelo-b-unit", own);

        assertThat(lifecycle.secrets("room", "project/b/plan-1"))
                .as("the project on its own server was set up")
                .containsEntry("POLLER", "p-https://own.example/");
        assertThat(lifecycle.secrets("room", "task/porelo-b-unit"))
                .as("and its task was started")
                .containsEntry("TASK", "t-https://own.example/");
    }

    private PoreloContext serving;

    /** The names of the account records the transport has in the vault. */
    private java.util.Set<String> accounts() {
        serving.vaultEntries().drop();
        final java.util.Set<String> found = new java.util.TreeSet<>();
        serving.vaultEntries()
                .read(serving.vault(), serving.opener().orElseThrow())
                .keySet()
                .forEach(
                        name -> {
                            if (name.startsWith("transport/room/account")) {
                                found.add(name.substring("transport/room/".length()));
                            }
                        });
        return found;
    }

    /** Puts a record in the vault where an account for the whole transport was once kept. */
    private void keepOldAccount(final String json) {
        serving.vault()
                .update(
                        serving.opener().orElseThrow(),
                        all -> {
                            all.put(
                                    "transport/room/account",
                                    org.fuin.porelo.vault.VaultEntry.of(json));
                            return all;
                        });
        serving.vaultEntries().drop();
    }

    /** A lifecycle over the stand-in, with an opened empty vault. */
    private TransportLifecycle serversLifecycle(
            final org.fuin.porelo.core.process.CommandRunner transport) throws Exception {
        final PoreloContext context = context(transport).asking(prompt -> PASSPHRASE.clone());
        Files.createDirectories(context.vault().path().getParent());
        emptyVault(context);
        assertThat(
                        context.openerAsking(
                                false, new java.io.PrintWriter(java.io.Writer.nullWriter())))
                .as("the fixture opens its vault without a kernel keyring")
                .isPresent();
        serving = context;
        return TransportLifecycle.of(
                TransportLifecycle.Parts.of(context),
                TransportDirectory.of(context.paths().messaging()));
    }

    // Harm: a whole clear asked no project's settings, fell back to the one account and forgot the
    // others, so the accounts of other servers were orphaned with their credentials lost.
    @Test
    void aWholeClearHandsTheTransportEveryAccountKeptAndForgetsEachAfterIt() throws Exception {
        final List<String> cleared = new java.util.ArrayList<>();
        final List<String> asked = new java.util.ArrayList<>();
        final TransportLifecycle lifecycle = serversLifecycle(serversTransport(cleared, asked));
        lifecycle.setup(
                "room", new Chat("a", "plan-1"), Map.of("homeserver", "https://central.example/"));
        lifecycle.setup(
                "room", new Chat("b", "plan-1"), Map.of("homeserver", "https://own.example/"));
        asked.clear();

        assertThat(accounts()).hasSize(2);
        keepOldAccount("{\"ADMIN\":\"old\"}");
        final List<String> said = lifecycle.clear("room", null, Map.of());

        assertThat(cleared)
                .as(
                        "each project's clear was handed every account kept once, alone, and no"
                                + " conversation's relay")
                .containsExactlyInAnyOrder(
                        "acct-https://central.example/ a",
                        "acct-https://central.example/ b",
                        "acct-https://own.example/ a",
                        "acct-https://own.example/ b",
                        "old a",
                        "old b");
        assertThat(asked).as("a whole clear asks no settings").isEmpty();
        assertThat(said).as("what each clear removed is said").hasSize(6);
        assertThat(accounts()).as("each is forgotten after").isEmpty();
    }

    @Test
    void aWholeClearThatFailsForOneAccountKeepsItAndForgetsTheOnesClearedBefore() throws Exception {
        final List<String> cleared = new java.util.ArrayList<>();
        final org.fuin.porelo.core.process.CommandRunner inner =
                serversTransport(cleared, new java.util.ArrayList<>());
        final org.fuin.porelo.core.process.CommandRunner failing =
                command -> {
                    if (command.arguments().contains("clear")
                            && "acct-https://own.example/"
                                    .equals(command.environment().get("ADMIN"))) {
                        return new org.fuin.porelo.core.process.CommandResult(
                                command, 1, "", "unreachable");
                    }
                    return inner.run(command);
                };
        final TransportLifecycle lifecycle = serversLifecycle(failing);
        lifecycle.setup(
                "room", new Chat("a", "plan-1"), Map.of("homeserver", "https://central.example/"));
        lifecycle.setup(
                "room", new Chat("b", "plan-1"), Map.of("homeserver", "https://own.example/"));

        assertThatThrownBy(() -> lifecycle.clear("room", null, Map.of()))
                .isInstanceOf(TransportLifecycle.Refused.class);

        assertThat(accounts())
                .as("the account whose clear failed is kept, for the retry")
                .contains("account/https%3A%2F%2Fown.example");
    }

    @Test
    void sameHostOnTwoPortsAndTwoHostsThatSanitizedAlikeAreFourAccounts() throws Exception {
        final TransportLifecycle lifecycle =
                serversLifecycle(
                        serversTransport(new java.util.ArrayList<>(), new java.util.ArrayList<>()));

        lifecycle.setup(
                "room", new Chat("a", "plan-1"), Map.of("homeserver", "https://h.example/"));
        lifecycle.setup(
                "room", new Chat("b", "plan-1"), Map.of("homeserver", "https://h.example:8448/"));
        lifecycle.setup("room", new Chat("c", "plan-1"), Map.of("homeserver", "https://[::1]/"));
        lifecycle.setup("room", new Chat("d", "plan-1"), Map.of("homeserver", "https://1/"));

        assertThat(accounts())
                .containsExactlyInAnyOrder(
                        "account/https%3A%2F%2Fh.example",
                        "account/https%3A%2F%2Fh.example%3A8448",
                        "account/https%3A%2F%2F%5B%3A%3A1%5D",
                        "account/https%3A%2F%2F1");
    }

    // Harm: servers that give no person (a socket, the account's own server) all shared one
    // account, which the second refused as a reset.
    // Harm: a setup again of a conversation without its relay's secrets signed the relay in anew
    // and logged out the poll running with the old ones.
    @Test
    void aSecondSetupOfAConversationIsHandedTheAccountAndTheRelaySecretsTheFirstAnswered()
            throws Exception {
        final List<org.fuin.porelo.core.process.Command> setups = new java.util.ArrayList<>();
        final org.fuin.porelo.core.process.CommandRunner inner =
                serversTransport(new java.util.ArrayList<>(), new java.util.ArrayList<>());
        final TransportLifecycle lifecycle =
                serversLifecycle(
                        command -> {
                            if (command.arguments().contains("setup")) {
                                setups.add(command);
                            }
                            return inner.run(command);
                        });
        final Chat chat = new Chat("a", "plan-1");
        final Map<String, Object> settings = Map.of("homeserver", "https://central.example/");

        lifecycle.setup("room", chat, settings);
        lifecycle.setup("room", chat, settings);

        assertThat(setups).as("both setups ran").hasSize(2);
        assertThat(handedSecrets(setups.get(1)))
                .as("the account's secrets and this conversation's relay's, as the first answered")
                .containsEntry("ADMIN", "acct-https://central.example/")
                .containsEntry("POLLER", "p-https://central.example/");
    }

    /** The secrets a call was handed, in its environment or on its standard input. */
    private static Map<String, String> handedSecrets(
            final org.fuin.porelo.core.process.Command command) {
        final Map<String, String> handed = new java.util.LinkedHashMap<>(command.environment());
        final String input = command.input();
        if (input != null
                && org.fuin.porelo.contracts.base.Json.parse(input) instanceof Map<?, ?> top
                && top.get("secrets") instanceof Map<?, ?> secrets) {
            secrets.forEach((key, value) -> handed.put(String.valueOf(key), String.valueOf(value)));
        }
        return handed;
    }

    @Test
    void serversThatNameOnlyAnInstanceEachKeepTheirOwnAccount() throws Exception {
        final List<String> cleared = new java.util.ArrayList<>();
        final TransportLifecycle lifecycle =
                serversLifecycle(serversTransport(cleared, new java.util.ArrayList<>()));

        lifecycle.setup(
                "room",
                new Chat("a", "plan-1"),
                Map.of("homeserver", "inst:unix:/run/x/gate.sock"));
        lifecycle.setup("room", new Chat("b", "plan-1"), Map.of("homeserver", "inst:own"));
        lifecycle.setup(
                "room",
                new Chat("c", "plan-1"),
                Map.of("homeserver", "inst:https://h.example:443/"));

        assertThat(accounts())
                .containsExactlyInAnyOrder(
                        "account/i-unix%3A%2Frun%2Fx%2Fgate.sock",
                        "account/i-own", "account/i-https%3A%2F%2Fh.example%3A443%2F");
        assertThat(lifecycle.secrets("room", "account/i-own"))
                .containsEntry("ADMIN", "acct-inst:own");
        lifecycle.clear("room", null, Map.of());
        assertThat(cleared)
                .as("each account, for each project, and no conversation's relay")
                .hasSize(9)
                .noneMatch(line -> line.contains(" +"))
                .contains(
                        "acct-inst:unix:/run/x/gate.sock a",
                        "acct-inst:own b",
                        "acct-inst:https://h.example:443/ c");
    }

    @Test
    void anInstanceOfNoTextOrTooLongRefusesTheVerbNamingTheTransport() throws Exception {
        for (final String server : List.of("inst:", "inst:" + "x".repeat(129))) {
            final TransportLifecycle lifecycle =
                    serversLifecycle(
                            serversTransport(
                                    new java.util.ArrayList<>(), new java.util.ArrayList<>()));

            assertThatThrownBy(
                            () ->
                                    lifecycle.setup(
                                            "room",
                                            new Chat("a", "plan-1"),
                                            Map.of("homeserver", server)))
                    .isInstanceOf(TransportLifecycle.Refused.class)
                    .hasMessageContaining("room transport's instance");
        }
    }

    // A function a transport leaves out of its description is never called, so a transport that
    // offers no settings keeps the one account for the whole transport.
    @Test
    void aTransportThatOffersNoSettingsIsNeverAskedThemAndKeepsOneAccount() throws Exception {
        final TransportLifecycle lifecycle = room();

        lifecycle.enroll("room", new Chat("p", "plan-1"), "porelo-p-unit", Map.of());

        assertThat(runner.lines()).noneMatch(line -> line.contains(" settings"));
        assertThat(lifecycle.secrets("room", "account")).containsEntry("ADMIN", "a-1");
    }

    @Test
    void settingsTheTransportRefusesRefuseTheVerbInsteadOfTakingTheSharedAccount()
            throws Exception {
        final TransportLifecycle lifecycle =
                serversLifecycle(
                        serversTransport(new java.util.ArrayList<>(), new java.util.ArrayList<>()));

        assertThatThrownBy(
                        () ->
                                lifecycle.setup(
                                        "room",
                                        new Chat("a", "plan-1"),
                                        Map.of("homeserver", "refused")))
                .isInstanceOf(TransportLifecycle.Refused.class)
                .hasMessageContaining("room transport")
                .hasMessageContaining("no such server");
        assertThat(accounts()).as("nothing was kept").isEmpty();
    }

    @Test
    void aSetupAsksTheTransportItsSettingsOnce() throws Exception {
        final List<String> asked = new java.util.ArrayList<>();
        final TransportLifecycle lifecycle =
                serversLifecycle(serversTransport(new java.util.ArrayList<>(), asked));

        lifecycle.setup(
                "room", new Chat("a", "plan-1"), Map.of("homeserver", "https://central.example/"));

        assertThat(asked).as("one settings run for one setup").hasSize(1);
    }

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

    private void answerToHelpers(int exit, boolean onInput) throws Exception {
        final String line =
                "This is Porelo's technical account; it passes your messages on to the tasks and does not answer itself. Mention a task to reach it.";
        final List<Path> temporary = new java.util.ArrayList<>();
        final List<byte[]> answers = new java.util.ArrayList<>();
        final List<String> signatures = new java.util.ArrayList<>();
        final List<String> shown = new java.util.ArrayList<>();
        runner.answering(
                "describe",
                "{"
                        + TransportFixture.SERVICES
                        + "\"scheme\":\"room\",\"poll\":true,\"persons\":true,\"shown\":true,\"mention\":true,\"conversations\":true,\"lifecycle\":[\"setup\",\"enroll\",\"join\"]"
                        + input(onInput)
                        + "}");
        runner.answering(
                "setup",
                "{\"account\":{\"ADMIN\":\"a-1\"},\"secrets\":{\"POLLER\":\"p-1\"},\"conversation\":\"!room-p\",\"reaches\":[\"127.0.0.1\"]}");
        runner.answering("enroll", "{\"secrets\":{\"TASK\":\"t-1\"},\"address\":\"@review\"}");
        runner.answering("join", JOINED_ALICE);
        runner.failing(" send ", exit, exit == 0 ? "" : "the homeserver is busy");
        final PoreloContext context =
                context(
                                command -> {
                                    final List<String> wrapped = command.arguments();
                                    final int boundary = wrapped.indexOf("--");
                                    final List<String> arguments =
                                            boundary < 0
                                                    ? wrapped
                                                    : wrapped.subList(boundary + 1, wrapped.size());
                                    final int send = arguments.indexOf("send");
                                    if (send >= 0) {
                                        try {
                                            final Path message = Path.of(arguments.get(send + 1));
                                            final Path signature = Path.of(arguments.get(send + 2));
                                            final Path shownFile =
                                                    Path.of(
                                                            arguments.get(
                                                                    arguments.indexOf("--shown")
                                                                            + 1));
                                            temporary.addAll(
                                                    List.of(message, signature, shownFile));
                                            answers.add(Files.readAllBytes(message));
                                            signatures.add(Files.readString(signature));
                                            shown.add(Files.readString(shownFile));
                                        } catch (IOException ex) {
                                            throw new java.io.UncheckedIOException(ex);
                                        }
                                    }
                                    return runner.run(command);
                                })
                        .asking(prompt -> PASSPHRASE.clone());
        Files.createDirectories(context.vault().path().getParent());
        emptyVault(context);
        assertThat(
                        context.openerAsking(
                                false, new java.io.PrintWriter(java.io.Writer.nullWriter())))
                .as("the fixture opens its own vault without a kernel keyring")
                .isPresent();
        final TransportLifecycle lifecycle =
                TransportLifecycle.of(
                        TransportLifecycle.Parts.of(context),
                        TransportDirectory.of(context.paths().messaging()));
        lifecycle.setup("room", new Chat("p", "plan-1"), Map.of());
        lifecycle.enroll("room", new Chat("p", "plan-1"), "porelo-p-review", Map.of());
        final Path projectFile = dir.resolve("project.yml");
        Files.writeString(
                projectFile,
                """
                project: {name: p, security_class: guarded}
                image: {from: 'ubuntu:24.04'}
                mail:
                  transports:
                    room: {}
                """);
        new ProjectRegistry(context.paths().projects().projectRegistry())
                .remember("p", projectFile);
        new TaskConversations(context)
                .join(context, project("guarded"), new Chat("p", "plan-1"), "alice");
        assertThat(lifecycle.people("room", new Chat("p", "plan-1")))
                .as("the fixture admits the sender")
                .containsEntry("alice", "@alice");
        final var key = HostKey.loadOrCreate(context.paths().messaging().messageKey(), "fixture");
        final Mailbox review = mailbox("porelo-p-review");
        final Mailbox build = mailbox("porelo-p-build");
        final Path inbound =
                Files.createDirectories(
                        context.paths().xdg().state().resolve("transport/room/inbound/p/plan-1"));
        final String name = "arrival--room-person-helper.json";
        Files.writeString(
                inbound.resolve(name),
                "{\"sender\":\"@alice\",\"body\":\"Who are you?\",\"to\":[],\"helpers\":true}");
        final List<TransportConversations.Member> members =
                List.of(
                        member("porelo-p-review", review, "p", "room"),
                        member("porelo-p-build", build, "p", "room"));
        final TransportConversations conversations =
                new TransportConversations(
                        TransportConversations.Parts.of(context),
                        TransportDirectory.of(context.paths().messaging()));

        final TransportConversations.Outcome outcome = conversations.pass(members);
        conversations.pass(members);

        final List<org.fuin.porelo.core.process.Command> sends =
                runner.invocations().stream()
                        .filter(command -> command.arguments().contains("send"))
                        .toList();
        assertThat(sends).as("the relay answers exactly once and never queues a retry").hasSize(1);
        final var sent = sends.getFirst();
        handed(sent, onInput, "POLLER", "p-1");
        notHanded(sent, "ADMIN");
        notHanded(sent, "TASK");
        assertThat(sent.arguments())
                .as("the answer goes to the project's room and mentions its author")
                .containsSubsequence("--to", "!room-p")
                .containsSubsequence("--mention", "@alice");
        assertThat(shown)
                .as("the host supplies the standard line while send runs")
                .containsExactly(line);
        final Map<?, ?> answer =
                (Map<?, ?>)
                        org.fuin.porelo.contracts.base.Json.parse(
                                new String(answers.getFirst(), StandardCharsets.UTF_8));
        assertThat(((Map<?, ?>) answer.get("metadata")).get("from"))
                .as("Porelo speaks for its own technical account")
                .isEqualTo("porelo");
        assertThat(((Map<?, ?>) answer.get("metadata")).get("to"))
                .as("the answer addresses the person's account")
                .isEqualTo("@alice");
        assertThat(
                        TransportSend.shown(
                                new String(answers.getFirst(), StandardCharsets.UTF_8), "porelo"))
                .as("the signed message holds the same standard line")
                .isEqualTo(line);
        final byte[] signer = org.fuin.porelo.vault.SshSignature.signerOf(signatures.getFirst());
        assertThat(signer).as("the answer is signed").isNotNull();
        assertThat(
                        org.fuin.porelo.vault.SshSignature.verify(
                                answers.getFirst(),
                                signatures.getFirst(),
                                signer,
                                MessageIntake.NAMESPACE))
                .as("a key of its own signs the exact answer bytes")
                .isTrue();
        assertThat(signer).as("never this machine's message key").isNotEqualTo(key.keyBlob());
        assertThat(outcome.handed()).as("no task is handed the helper mention").isEmpty();
        for (final Mailbox mailbox : List.of(review, build)) {
            try (var files = Files.walk(mailbox.root())) {
                assertThat(files.filter(Files::isRegularFile))
                        .as("no task gains a message or queued answer")
                        .isEmpty();
            }
        }
        try (var files = Files.list(inbound)) {
            assertThat(files).as("the person file and all answer files are removed").isEmpty();
        }
        assertThat(temporary)
                .as("message, signature and shown line were supplied")
                .hasSize(3)
                .allSatisfy(
                        file ->
                                assertThat(file)
                                        .as("an answer file is removed after sending")
                                        .doesNotExist());
        assertThat(outcome.failures())
                .as("the hand-out says whether the person was answered")
                .contains(
                        exit == 0
                                ? "answered " + name + ": it named only the room's helpers"
                                : "could not answer "
                                        + name
                                        + ": the transport refused it, exit 75");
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

    /** Two guarded projects, p and q, each with its room set up and its secrets in the vault. */
    private PoreloContext twoProjects(final FakeCommandRunner supplied) throws Exception {
        supplied.answering(
                "describe",
                "{"
                        + TransportFixture.SERVICES
                        + "\"scheme\":\"room\",\"poll\":true,\"conversations\":true,\"lifecycle\":[\"setup\"]}");
        supplied.answering(
                "setup",
                "{\"secrets\":{\"POLLER\":\"p-1\"},\"conversation\":\"!r\","
                        + "\"reaches\":[\"127.0.0.1\"]}");
        final PoreloContext context = supplied(supplied).asking(prompt -> PASSPHRASE.clone());
        Files.createDirectories(context.vault().path().getParent());
        emptyVault(context);
        assertThat(
                        context.openerAsking(
                                false, new java.io.PrintWriter(java.io.Writer.nullWriter())))
                .as("the fixture opens its own vault without a kernel keyring")
                .isPresent();
        final TransportLifecycle lifecycle =
                TransportLifecycle.of(
                        TransportLifecycle.Parts.of(context),
                        TransportDirectory.of(context.paths().messaging()));
        for (final String name : List.of("p", "q")) {
            lifecycle.setup("room", new Chat(name, "plan-1"), Map.of());
            final Path file = dir.resolve(name + ".yml");
            Files.writeString(
                    file,
                    "project: {name: "
                            + name
                            + ", security_class: guarded}\nimage: {from: 'ubuntu:24.04'}\n");
            new ProjectRegistry(context.paths().projects().projectRegistry()).remember(name, file);
        }
        LegacyTaskFixture.record(context, "porelo-q-review", "q", "b".repeat(64));
        LegacyTaskFixture.inConversation(context, "porelo-q-review", "plan-1");
        for (final String name : List.of("p", "q")) {
            assertThat(lifecycle.secrets("room", "project/" + name + "/plan-1"))
                    .as("the fixture keeps the secrets of project %s", name)
                    .isNotEmpty();
        }
        return context;
    }

    /** One word for a project's tasks, left by its transport's earlier poll. */
    private static Path arrival(final PoreloContext context, final String project)
            throws IOException {
        final Path inbound =
                Files.createDirectories(
                        context.paths()
                                .xdg()
                                .state()
                                .resolve("transport/room/inbound/" + project + "/plan-1"));
        Files.writeString(inbound.resolve(project + "-arrival.json"), "{\"body\":\"hi\"}");
        return inbound;
    }

    private PoreloContext context() throws IOException {
        return context(runner);
    }

    private PoreloContext context(final org.fuin.porelo.core.process.CommandRunner runner)
            throws IOException {
        return supplied(TransportTestRunner.fake(runner));
    }

    /** A context whose runner supplies its own programs and resolver. */
    private PoreloContext supplied(final org.fuin.porelo.core.process.CommandRunner runner)
            throws IOException {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        // An adapter the directory finds: its name after the prefix is the scheme.
        final Path adapters = Files.createDirectories(dir.resolve("data/porelo/adapters"));
        final Path adapter = org.fuin.porelo.testing.Adapters.file(adapters, "room");
        Files.writeString(adapter, TransportFixture.standIn(adapter) + "");
        adapter.toFile().setExecutable(true);
        final PoreloContext context =
                new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        for (String container :
                List.of(
                        "porelo-p-a",
                        "porelo-p-b",
                        "porelo-p-build",
                        "porelo-p-c",
                        "porelo-p-d",
                        "porelo-p-fix",
                        "porelo-p-fix-login",
                        "porelo-p-main",
                        "porelo-p-other",
                        "porelo-p-pi",
                        "porelo-p-pi-2",
                        "porelo-p-review",
                        "porelo-p-scout",
                        "porelo-p-t",
                        "porelo-p-unit",
                        "porelo-p-write",
                        "porelo-p-writer",
                        "porelo-p-x",
                        "porelo-p-y")) {
            LegacyTaskFixture.record(context, container, "p", "a".repeat(64));
            LegacyTaskFixture.inConversation(context, container, "plan-1");
        }
        return context;
    }

    private static Project project(String securityClass) {
        return ProjectReader.read(
                new java.io.StringReader(
                        """
                project:
                  name: "p"
                  security_class: "%s"
                image:
                  from: "ubuntu:24.04"
                mail:
                  transports:
                    room: {}
                  peers:
                    reviewer: { address: "room:", trust: vouched }
                """
                                .formatted(securityClass)),
                "test");
    }

    private Mailbox mailbox(String container) throws IOException {
        final Mailbox mailbox = new Mailbox(dir.resolve("mail").resolve(container));
        mailbox.create();
        return mailbox;
    }

    private static void message(Path directory, String name, Object to) throws IOException {
        Files.createDirectories(directory);
        Files.writeString(
                directory.resolve(name),
                org.fuin.porelo.contracts.base.Json.write(
                        Map.of(
                                "role",
                                MessageIntake.AGENT,
                                "metadata",
                                Map.of("to", to),
                                "body",
                                "hi")),
                StandardCharsets.UTF_8);
        Files.writeString(directory.resolve(name + ".sig"), "sig", StandardCharsets.UTF_8);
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

    private static Stream<Object> namedTaskRecipients() {
        return Stream.of(
                "porelo-p-review",
                "review",
                "Agent Review",
                List.of("review"),
                List.of("", "Agent Review", " "));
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

    private static Stream<Object> otherRecipients() {
        return Stream.of(
                "someone-on-another-machine",
                "porelo-q-review",
                "alice",
                "Review",
                "Agent review",
                "@porelo-p-review:example.org",
                "task:p:review",
                " review ",
                "Agent Review ",
                "",
                List.of());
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

            conversations.pass(members);
            conversations.pass(members);

            final org.fuin.porelo.core.process.Command asked = runner.only(" receipt ");
            assertThat(asked.arguments()).endsWith("receipt", "$e1", "--by", "@review");
            handed(asked, onInput, "TASK", "w-1");
            assertThat(Files.readString(write.record().resolve(MessageRecord.FILE)))
                    .contains("\"event\":\"read\"")
                    .contains("\"peer\":\"review\"");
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

    /** The field of a transport that takes its secrets on its input, or nothing. */
    private static String input(boolean onInput) {
        return onInput ? ",\"secrets\":\"input\"" : "";
    }

    /**
     * Asserts a secret reached the transport the way it takes it: on its input, then never in its
     * environment, where another process of the account reads it - or as before, in its
     * environment.
     */
    private static void handed(
            org.fuin.porelo.core.process.Command command,
            boolean onInput,
            String name,
            String value) {
        if (onInput) {
            assertThat(command.environment())
                    .as("%s kept out of the environment of %s", name, command.describe())
                    .doesNotContainKey(name)
                    .doesNotContainValue(value);
            assertThat(command.input())
                    .as("%s on the input of %s", name, command.describe())
                    .contains("\"secrets\":{")
                    .contains("\"" + name + "\":\"" + value + "\"");
        } else {
            assertThat(command.environment())
                    .as("%s in the environment of %s", name, command.describe())
                    .containsEntry(name, value);
        }
    }

    /** Asserts a secret reached the transport in no way at all. */
    private static void notHanded(org.fuin.porelo.core.process.Command command, String name) {
        assertThat(command.environment()).doesNotContainKey(name);
        assertThat(String.valueOf(command.input())).doesNotContain("\"" + name + "\"");
    }

    // The name's reading: a name no task can carry is shown as nobody, never as a line of its own.
    @Test
    void aNameNoTaskCanCarryIsShownAsNobody() {
        assertThat(TransportLifecycle.agentName("pi\nAdmin")).isNull();
    }

    private static TransportConversations.Member member(
            String container, Mailbox mailbox, String project, String scheme) {
        return member(container, mailbox, project, scheme, null);
    }

    private static TransportConversations.Member member(
            String container,
            Mailbox mailbox,
            String project,
            String scheme,
            @org.jspecify.annotations.Nullable String display) {
        return new TransportConversations.Member(
                container,
                mailbox,
                new Chat(project, "plan-1"),
                scheme,
                display,
                org.fuin.porelo.core.project.ContainerName.taskIn(project, container));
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
