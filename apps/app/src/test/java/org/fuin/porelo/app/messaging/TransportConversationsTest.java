package org.fuin.porelo.app.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.LegacyTaskFixture;
import org.fuin.porelo.app.TransportFixture;
import org.fuin.porelo.app.account.OrganizationProjects;
import org.fuin.porelo.app.account.ProjectRegistry;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.mailbox.TransportDirectory;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.app.testsupport.TransportLogin;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Scenarios sharing the same command fixture. */
@org.junit.jupiter.api.extension.ExtendWith(TransportLogin.class)
class TransportConversationsTest extends TransportConversationsSupport {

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
}
