package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.contracts.base.Reading;
import org.fuin.porelo.contracts.daemon.taskcontrol.CanStartRequest;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartRequest;
import org.junit.jupiter.api.Test;

/**
 * How a start's call is read and what Porelo refuses of it.
 *
 * <p>The harm guarded: a caller that sets the note or the mark Porelo's own start sets for itself,
 * printed to a person as Porelo's line or hiding the name it gave; and a start made with something
 * else than its call asked for.
 */
class StartAskedTest {

    private static StartRequest request(final Map<String, Object> fields) {
        return ReadCalls.read(StartRequest::read, fields);
    }

    private static StartAsked asked(final Map<String, Object> fields) {
        return StartAsked.of(request(fields));
    }

    private static void refused(final String field, final Runnable call, final Object sent) {
        assertThatThrownBy(call::run)
                .as("%s", sent)
                .isInstanceOfSatisfying(
                        BadRequest.class, bad -> assertThat(bad.field()).isEqualTo(field));
    }

    @Test
    void aCallNeverSetsTheNoteOrTheMarkPorelosOwnStartSets() {
        final Reading<StartRequest> reading =
                StartRequest.read(
                        Map.of(
                                "task",
                                "t1",
                                "nameNote",
                                "forged",
                                ".nameNote",
                                "forged",
                                "unnamed",
                                true,
                                ".unnamed",
                                true));

        assertThat(reading.unknown()).as("no field of a call is the note or the mark").hasSize(4);
        assertThat(reading.orThrow().toDocument())
                .as("fields no parameter has are not kept")
                .isEqualTo(Map.of("task", "t1"));
    }

    @Test
    void aValueOfAnotherTypeThanTheContractsIsRefusedAsTheCallIsRead() {
        final Map<String, Object> wrong = new LinkedHashMap<>();
        wrong.put("task", 7L);
        wrong.put("agent", 5L);
        wrong.put("model", 5L);
        wrong.put("effort", 5L);
        wrong.put("conversation", 5L);
        wrong.put("tokenHours", 1.5);
        wrong.put("minutes", "30");
        wrong.put("subagents", 1.5);
        wrong.put("noAgent", "true");
        wrong.put("openSession", "yes");
        wrong.put("rights", List.of(5L));
        wrong.put("given", Map.of("p", 5L));
        for (final Map.Entry<String, Object> field : wrong.entrySet()) {
            assertThatThrownBy(() -> request(Map.of(field.getKey(), field.getValue())))
                    .as(field.getKey() + " as " + field.getValue())
                    .isInstanceOfSatisfying(
                            BadRequest.class,
                            bad -> assertThat(bad.field()).startsWith(field.getKey()));
        }
    }

    // Harm: a number cut to 32 bits bounds the task to something nobody asked for.
    @Test
    void aNumberNoTaskCanHaveIsRefusedNamingItsField() {
        final long large = 1L << 32;
        for (final String field : List.of("tokenHours", "maxTurns")) {
            refused(field, () -> asked(Map.of(field, large)), field);
        }
        refused("minutes", () -> asked(Map.of("minutes", large)).minutesAsked(), "minutes");
        refused("subagents", () -> asked(Map.of("subagents", large)).subagentsAsked(), "subagents");
    }

    @Test
    void aModelSentStillCountsAsNamedBesideASettledAgent() {
        final StartRequest settled =
                request(Map.of("model", "m", "noAgent", true)).toBuilder().agent("a").build();

        assertThat(StartAsked.of(settled).noAgentRefusal()).contains("agent, model");
    }

    @Test
    void aModeIsReadExactlyAndAnyOtherTextIsRefused() {
        assertThat(asked(Map.of("mode", "UNATTENDED")).mode())
                .isEqualTo(org.fuin.porelo.wire.TaskMode.UNATTENDED);
        assertThat(asked(Map.of("mode", "UNATTENDED", "noAgent", true)).wrongUse())
                .contains("mode UNATTENDED");
        assertThat(asked(Map.of("mode", "SHELL", "noAgent", true)).wrongUse()).isNull();
        for (final Object mode : List.of("nothing", "", 5L, "unattended", " UNATTENDED ")) {
            refused("mode", () -> request(Map.of("mode", mode)), mode);
        }
    }

    @Test
    void aParameterValueOfAnotherShapeIsRefused() {
        final Map<String, Object> value = Map.of("values", List.of("a"), "origin", "client");
        assertThat(asked(Map.of("parameters", Map.of("p", value))).asks().values())
                .containsOnlyKeys("p");
        for (final Object parameters :
                List.of(
                        "x",
                        Map.of("p", "x"),
                        Map.of("p", Map.of("values", List.of("a"))),
                        Map.of("p", Map.of("values", List.of(1L), "origin", "client")),
                        Map.of("p", Map.of("values", List.of("a"), "origin", 5L)))) {
            assertThatThrownBy(() -> request(Map.of("parameters", parameters)))
                    .as("parameters %s", parameters)
                    .isInstanceOfSatisfying(
                            BadRequest.class,
                            bad -> assertThat(bad.field()).startsWith("parameters"));
        }
    }

    @Test
    void everyFieldOnlyAnAgentTakesCountsAsSentWhateverItsValue() {
        // Harm: a start without an agent whose subagents lie beyond their bounds was taken as
        // naming none, or its refusal named another number than the one sent.
        final Map<String, Object> call = new LinkedHashMap<>();
        call.put("noAgent", true);
        call.put("agent", "a");
        call.put("provider", "p");
        call.put("credentialType", "c");
        call.put("prompt", "x");
        call.put("model", "m");
        call.put("effort", "high");
        call.put("credentials", Map.of("e", "https://f"));
        call.put("waitForSignIn", true);
        call.put("maxTurns", 3L);
        call.put("result", "out.txt");
        call.put("tokenHours", 2L);
        call.put("mode", "AGENT");
        call.put("subagents", -1L);

        final StartAsked read = asked(call);

        assertThat(read.subagentsRefusal()).as("the number sent, as sent").endsWith(", not -1");
        assertThat(read.noAgentRefusal())
                .as("each field only an agent takes, the unbounded subagents among them")
                .isEqualTo(
                        "noAgent starts no agent and holds no right, so it takes no agent,"
                                + " provider, credentialType, prompt, model, effort, subagents,"
                                + " credentials, waitForSignIn, maxTurns, result, tokenHours,"
                                + " mode AGENT");
    }

    // Harm: a name no conversation has reaches a transport, or a task starts outside the
    // conversation its caller named.
    @Test
    void aConversationsNameIsTakenAndAnyOtherIsWrongUse() {
        assertThat(asked(Map.of("conversation", "plan-7")).wrongUse())
                .as("a conversation's name")
                .isNull();
        assertThat(asked(Map.of()).wrongUse()).as("none sent").isNull();
        for (final String name : List.of("", "--task", "Plan", "a/b", "a".repeat(49))) {
            assertThat(asked(Map.of("conversation", name)).wrongUse())
                    .as("'%s'", name)
                    .startsWith("conversation: a conversation's name starts with");
        }
    }

    // Harm: a session asked for at once taken by a task that has no attended agent, or one started
    // for a start that never asked for it.
    @Test
    void aSessionAtOnceIsAskedOnlyWhenSentAndTakenOnlyWithModeAgent() {
        assertThat(asked(Map.of()).openSessionAsked()).as("none sent").isFalse();
        assertThat(asked(Map.of("openSession", false)).openSessionAsked()).isFalse();
        assertThat(asked(Map.of("openSession", false, "mode", "SHELL")).wrongUse())
                .as("false asks for nothing, whatever the mode")
                .isNull();
        final StartAsked attended = asked(Map.of("openSession", true, "mode", "AGENT"));
        assertThat(attended.openSessionAsked()).isTrue();
        assertThat(attended.wrongUse()).isNull();
        for (final String mode : List.of("SHELL", "UNATTENDED")) {
            assertThat(asked(Map.of("openSession", true, "mode", mode)).wrongUse())
                    .as(mode)
                    .isEqualTo(
                            "openSession starts an attended agent's session, so it takes mode"
                                    + " AGENT, not "
                                    + mode);
        }
        assertThat(asked(Map.of("openSession", true, "prompt", "echo marker")).wrongUse())
                .as("an omitted mode is no attended agent's")
                .isEqualTo(
                        "openSession starts an attended agent's session, so it takes mode AGENT,"
                                + " not the mode a start naming none gets");
    }

    @Test
    void theTaskWhoseWorkAStartIsMadeOnIsReadAsWell() {
        final Map<String, Object> call = new LinkedHashMap<>();
        call.put("fromLanded", Map.of("task", "a", "commit", "a".repeat(40)));
        call.put("readLanded", List.of("b"));

        final StartAsks read = asked(call).asks();

        assertThat(read.fromLandedAsked()).isEqualTo(new LandedBase("a", null, "a".repeat(40)));
        assertThat(read.parts().readLanded()).containsExactly("b", "a");
        assertThat(asked(Map.of("fromLanded", Map.of("task", "a"))).asks().parts().readLanded())
                .as("named by fromLanded alone")
                .containsExactly("a");
    }

    @Test
    void landedWorkNamedByNoTaskOrNoFullCommitIsRefusedNamingTheField() {
        // Harm: a path or a ref pattern reaches the gate's refs, or a short commit matches another.
        for (final Map<String, Object> landed :
                List.<Map<String, Object>>of(
                        Map.of("task", "../a"),
                        Map.of("task", "a", "commit", "main"),
                        Map.of("task", "a", "commit", "a".repeat(39)))) {
            final StartAsks read = asked(Map.of("fromLanded", landed)).asks();
            refused("fromLanded", read::fromLandedAsked, landed);
        }
        final StartAsks read = asked(Map.of("readLanded", List.of("../x"))).asks();
        refused("readLanded", read::parts, "readLanded");
    }

    // Harm: an address that is none is taken for a start without one, on a branch of its own.
    @Test
    void anAddressThatIsNoPullRequestsIsRefusedNamingTheField() {
        for (final String address :
                List.of(
                        "",
                        "7",
                        "http://forge.example/a/b/pull/7",
                        "https://u@f.example/a/b/7",
                        "https://forge.example/a/b/pull/x",
                        "https://forge.example/a/b c/7")) {
            final Map<String, Object> call = Map.of("goesOnIn", address);
            refused("goesOnIn", () -> asked(call).asks().goesOnInAsked(), address);
            refused(
                    "goesOnIn",
                    () -> StartAsks.of(ReadCalls.read(CanStartRequest::read, call)).goesOnInAsked(),
                    "asked first: " + address);
        }
    }

    @Test
    void aPullRequestsAddressIsKeptAsSent() {
        final String address = "https://forge.example/a/b/pull/7";
        final Map<String, Object> call = Map.of("goesOnIn", address);
        assertThat(asked(call).asks().goesOnInAsked()).isEqualTo(address);
        assertThat(StartAsks.of(ReadCalls.read(CanStartRequest::read, call)).goesOnInAsked())
                .isEqualTo(address);
        assertThat(asked(Map.of()).asks().goesOnInAsked()).as("none sent").isNull();
    }

    // Harm: a start placed at none or at two places works somewhere its caller did not mean.
    @Test
    void aPlaceNamesExactlyOneOfItsThree() {
        refused("place", () -> asked(Map.of("place", Map.of())).asks().placeAsked(), "none");
        refused(
                "place",
                () ->
                        asked(Map.of("place", Map.of("pullRequest", "1", "ownPullRequest", true)))
                                .asks()
                                .placeAsked(),
                "two");
        assertThat(asked(Map.of("place", Map.of("ownPullRequest", true))).asks().placeAsked())
                .isNotNull();
    }

    // Harm: git takes an address that starts with a dash for an option.
    @Test
    void anAddressThatStartsWithADashIsRefused() {
        refused("upstream", () -> asked(Map.of("upstream", "--marker")), "upstream");
        refused(
                "sources",
                () -> asked(Map.of("sources", List.of(Map.of("address", "--marker")))),
                "sources");
    }

    // Harm: a caller of an older client believes its task got a role that no start has any more.
    @Test
    void aFieldNoStartHasAnyMoreIsRefusedNamingIt() {
        for (final String gone : StartAsks.GONE) {
            refused(gone, () -> StartAsks.refuseGone(java.util.Set.of("task", gone)), gone);
        }
        StartAsks.refuseGone(java.util.Set.of("task"));
    }
}
