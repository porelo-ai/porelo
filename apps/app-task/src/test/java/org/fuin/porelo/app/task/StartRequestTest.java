package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.junit.jupiter.api.Test;

/**
 * How a start's call is read and how Porelo's own start settles it.
 *
 * <p>The harm guarded: a caller that sets the note or the mark Porelo's own start sets for itself,
 * printed to a person as Porelo's line or hiding the name it gave; and a value Porelo settled that
 * is still refused as the caller's malformed one.
 */
class StartRequestTest {

    @Test
    void aCallNeverSetsTheNoteOrTheMarkPorelosOwnStartSets() {
        final StartRequest read =
                StartRequest.from(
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

        assertThat(read.nameNote()).as("no field of a call is the note").isNull();
        assertThat(read.unnamed()).as("no field of a call is the mark").isFalse();
        assertThat(read.unread()).as("keys no parameter has are not kept").isEmpty();
    }

    @Test
    void aValueOfAnotherTypeThanTheContractsIsRefusedAsTheCallIsRead() {
        final Map<String, Object> wrong = new LinkedHashMap<>();
        wrong.put("task", 7L);
        wrong.put("agent", 5L);
        wrong.put("model", 5L);
        wrong.put("effort", 5L);
        wrong.put("conversation", 5L);
        wrong.put("tokenHours", 1.0);
        wrong.put("minutes", "30");
        wrong.put("subagents", 1.5);
        wrong.put("noAgent", "true");
        wrong.put("rights", List.of(5L));
        wrong.put("given", Map.of("p", 5L));
        for (final Map.Entry<String, Object> field : wrong.entrySet()) {
            assertThatThrownBy(() -> StartRequest.from(Map.of(field.getKey(), field.getValue())))
                    .as(field.getKey() + " as " + field.getValue())
                    .isInstanceOfSatisfying(
                            BadRequest.class,
                            bad -> assertThat(bad.field()).isEqualTo(field.getKey()));
        }
    }

    @Test
    void aSettledNameAgentAndModelReplaceWhatTheCallSent() {
        final StartRequest read =
                StartRequest.from(Map.of("task", "uc", "agent", "b", "model", "n"));

        final StartRequest settled =
                read.settled("uc-2", true).withNameNote("name uc is held").withAgent("a", "m");

        assertThat(settled.task()).isEqualTo("uc-2");
        assertThat(settled.unnamed()).isTrue();
        assertThat(settled.nameNote()).isEqualTo("name uc is held");
        assertThat(settled.agent()).isEqualTo("a");
        assertThat(settled.model()).isEqualTo("m");
        assertThat(settled.unread()).isEmpty();
    }

    @Test
    void anAgentSettledWithoutAModelKeepsTheModelTheCallSent() {
        final StartRequest settled = StartRequest.from(Map.of("model", "m")).withAgent("a", null);

        assertThat(settled.model()).isEqualTo("m");
        assertThat(settled.noAgentRefusal()).isNull();
        assertThat(
                        StartRequest.from(Map.of("model", "m", "noAgent", true))
                                .withAgent("a", null)
                                .noAgentRefusal())
                .as("a model sent still counts as one named")
                .contains("agent, model");
    }

    @Test
    void aModeIsReadInAnyCaseAndNamedAsSentAndAnyOtherTextIsRefused() {
        final StartRequest lower = StartRequest.from(Map.of("mode", " unattended "));

        assertThat(lower.mode()).isEqualTo(org.fuin.porelo.wire.TaskMode.UNATTENDED);
        assertThat(StartRequest.from(Map.of("mode", " unattended ", "noAgent", true)).wrongUse())
                .contains("mode  unattended ");
        assertThat(StartRequest.from(Map.of("mode", "SHELL", "noAgent", true)).wrongUse()).isNull();
        for (final Object mode : List.of("nothing", "", 5L)) {
            assertThatThrownBy(() -> StartRequest.from(Map.of("mode", mode)))
                    .as("mode %s", mode)
                    .isInstanceOfSatisfying(
                            BadRequest.class, bad -> assertThat(bad.field()).isEqualTo("mode"));
        }
    }

    @Test
    void aParameterValueOfAnotherShapeIsRefused() {
        assertThat(
                        StartRequest.from(
                                        Map.of(
                                                "parameters",
                                                Map.of(
                                                        "p",
                                                        Map.of(
                                                                "values",
                                                                List.of("a"),
                                                                "origin",
                                                                "client"))))
                                .values())
                .containsOnlyKeys("p");
        for (final Object parameters :
                List.of(
                        "x",
                        Map.of("p", "x"),
                        Map.of("p", Map.of("values", List.of("a"))),
                        Map.of("p", Map.of("values", List.of(1L), "origin", "client")),
                        Map.of("p", Map.of("values", List.of("a"), "origin", 5L)))) {
            assertThatThrownBy(() -> StartRequest.from(Map.of("parameters", parameters)))
                    .as("parameters %s", parameters)
                    .isInstanceOfSatisfying(
                            BadRequest.class,
                            bad -> assertThat(bad.field()).isEqualTo("parameters"));
        }
    }

    @Test
    void onlyAModeAPlaceLandedWorkAndBoundedNumbersAreKeptUnreadAndCountAsSent() {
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
        call.put("mode", " shell ");
        call.put("subagents", -1L);
        call.put("minutes", 0L);
        call.put("readLanded", List.of("../x"));
        call.put("fromLanded", Map.of("task", "../x"));
        call.put("goesOnIn", "pull/7");
        call.put("place", Map.of("pullRequest", "1", "ownPullRequest", true));

        final StartRequest read = StartRequest.from(call);

        assertThat(read.unread().keySet())
                .as("every field a value of the contract's type can be kept unread in")
                .containsExactlyInAnyOrder(
                        "mode",
                        "subagents",
                        "minutes",
                        "readLanded",
                        "fromLanded",
                        "goesOnIn",
                        "place");
        assertThat(read.subagentsRefusal()).as("the number sent, as sent").endsWith(", not -1");
        assertThat(read.noAgentRefusal())
                .as("each field only an agent takes, the unbounded subagents among them")
                .isEqualTo(
                        "noAgent starts no agent and holds no right, so it takes no agent,"
                                + " provider, credentialType, prompt, model, effort, subagents,"
                                + " credentials, waitForSignIn, maxTurns, result, tokenHours,"
                                + " mode  shell ");
    }

    // Harm: a name no conversation has reaches a transport, or a task starts outside the
    // conversation its caller named.
    @Test
    void aConversationIsKeptAsSentWhilePoreloSettlesTheStart() {
        final StartRequest read = StartRequest.from(Map.of("conversation", "plan-7"));

        assertThat(read.wrongUse()).as("a conversation's name").isNull();
        assertThat(read.settled("uc", true).withNameNote("n").withAgent("a", "m").conversation())
                .as("kept while Porelo settles the start")
                .isEqualTo("plan-7");
        assertThat(StartRequest.from(Map.of()).conversation()).as("none sent").isNull();
    }

    @Test
    void aNameThatIsNoConversationsIsWrongUse() {
        for (final String name : List.of("", "--task", "Plan", "a/b", "a".repeat(49))) {
            assertThat(StartRequest.from(Map.of("conversation", name)).wrongUse())
                    .as("'%s'", name)
                    .startsWith("conversation: a conversation's name starts with");
        }
    }

    // Harm: a session asked for at once taken by a task that has no attended agent, or one started
    // for a start that never asked for it.
    @Test
    void aSessionAtOnceIsAskedOnlyWhenSentAndTakenOnlyWithModeAgent() {
        assertThat(StartRequest.from(Map.of()).openSessionAsked()).as("none sent").isFalse();
        assertThat(StartRequest.from(Map.of("openSession", false)).openSessionAsked()).isFalse();
        assertThat(StartRequest.from(Map.of("openSession", false, "mode", "SHELL")).wrongUse())
                .as("false asks for nothing, whatever the mode")
                .isNull();
        assertThat(
                        StartRequest.from(Map.of("openSession", true, "mode", "AGENT"))
                                .openSessionAsked())
                .isTrue();
        assertThat(StartRequest.from(Map.of("openSession", true, "mode", "AGENT")).wrongUse())
                .isNull();
        for (final String mode : List.of("SHELL", "UNATTENDED")) {
            assertThat(StartRequest.from(Map.of("openSession", true, "mode", mode)).wrongUse())
                    .as(mode)
                    .isEqualTo(
                            "openSession starts an attended agent's session, so it takes mode"
                                    + " AGENT, not "
                                    + mode);
        }
        assertThat(
                        StartRequest.from(Map.of("openSession", true, "prompt", "echo marker"))
                                .wrongUse())
                .as("an omitted mode is no attended agent's")
                .isEqualTo(
                        "openSession starts an attended agent's session, so it takes mode AGENT,"
                                + " not the mode a start naming none gets");
        assertThatThrownBy(() -> StartRequest.from(Map.of("openSession", "yes")))
                .isInstanceOf(BadRequest.class);
    }

    @Test
    void theTaskWhoseWorkAStartIsMadeOnIsReadAsWell() {
        final Map<String, Object> call = new LinkedHashMap<>();
        call.put("fromLanded", Map.of("task", "a", "commit", "a".repeat(40)));
        call.put("readLanded", List.of("b"));

        final StartRequest read = StartRequest.from(call);

        assertThat(read.fromLandedAsked()).isEqualTo(new LandedBase("a", null, "a".repeat(40)));
        assertThat(read.parts().readLanded()).containsExactly("b", "a");
        assertThat(
                        StartRequest.from(Map.of("fromLanded", Map.of("task", "a")))
                                .parts()
                                .readLanded())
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
            final StartRequest read = StartRequest.from(Map.of("fromLanded", landed));
            assertThatThrownBy(read::fromLandedAsked)
                    .as("%s", landed)
                    .isInstanceOfSatisfying(
                            BadRequest.class,
                            bad -> assertThat(bad.field()).isEqualTo("fromLanded"));
        }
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
            assertThatThrownBy(() -> StartRequest.from(Map.of("goesOnIn", address)).goesOnInAsked())
                    .as("'%s'", address)
                    .isInstanceOfSatisfying(
                            BadRequest.class, bad -> assertThat(bad.field()).isEqualTo("goesOnIn"));
            assertThatThrownBy(
                            () -> CanStartRequest.from(Map.of("goesOnIn", address)).goesOnInAsked())
                    .as("asked first: '%s'", address)
                    .isInstanceOf(BadRequest.class);
        }
    }

    @Test
    void theAddressIsKeptAsSentWhilePoreloSettlesTheStart() {
        final String address = "https://forge.example/a/b/pull/7";
        final StartRequest read = StartRequest.from(Map.of("goesOnIn", address));
        assertThat(read.settled("uc", true).withNameNote("n").withAgent("a", "m").goesOnInAsked())
                .isEqualTo(address);
        assertThat(CanStartRequest.from(Map.of("goesOnIn", address)).goesOnInAsked())
                .isEqualTo(address);
        assertThat(StartRequest.from(Map.of()).goesOnInAsked()).as("none sent").isNull();
    }
}
