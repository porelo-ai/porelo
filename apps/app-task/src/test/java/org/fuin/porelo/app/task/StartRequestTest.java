package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
    void aSettledNameAgentAndModelReplaceWhatTheCallSentOfAnotherType() {
        final StartRequest read =
                StartRequest.from(Map.of("task", 7, "agent", 5, "model", 5, "effort", 5));

        final StartRequest settled =
                read.settled("uc-2", true).withNameNote("name uc is held").withAgent("a", "m");

        assertThat(settled.task()).isEqualTo("uc-2");
        assertThat(settled.unnamed()).isTrue();
        assertThat(settled.nameNote()).isEqualTo("name uc is held");
        assertThat(settled.agent()).isEqualTo("a");
        assertThat(settled.model()).isEqualTo("m");
        assertThat(settled.unread())
                .as("what Porelo settled is no longer the caller's malformed value")
                .containsOnlyKeys("effort");
        assertThatThrownBy(settled::effortAsked)
                .isInstanceOfSatisfying(
                        BadRequest.class, bad -> assertThat(bad.field()).isEqualTo("effort"));
    }

    @Test
    void anAgentSettledWithoutAModelKeepsTheModelTheCallSent() {
        final StartRequest settled = StartRequest.from(Map.of("model", 5)).withAgent("a", null);

        assertThat(settled.unread()).containsOnlyKeys("model");
        assertThat(settled.noAgentRefusal()).isNull();
        assertThat(
                        StartRequest.from(Map.of("model", 5, "noAgent", true))
                                .withAgent("a", null)
                                .noAgentRefusal())
                .as("a model of another type still counts as one named")
                .contains("agent, model");
    }

    @Test
    void aModeIsReadAsTheLaunchReadsItAndNamedAsSent() {
        final StartRequest lower = StartRequest.from(Map.of("mode", " unattended "));

        assertThat(lower.mode()).isEqualTo(org.fuin.porelo.wire.TaskMode.UNATTENDED);
        assertThat(StartRequest.from(Map.of("mode", " unattended ", "noAgent", true)).wrongUse())
                .contains("mode  unattended ");
        assertThat(StartRequest.from(Map.of("mode", "SHELL", "noAgent", true)).wrongUse()).isNull();
        assertThat(StartRequest.from(Map.of("mode", "nothing")).mode()).isNull();
    }

    @Test
    void aMalformedParameterValueIsRefusedButOneThatIsNoMapIsPassedOver() {
        assertThat(StartRequest.from(Map.of("parameters", Map.of("p", "x"))).values()).isEmpty();
        assertThat(StartRequest.from(Map.of("parameters", "x")).values()).isEmpty();
        assertThat(
                        StartRequest.from(
                                        Map.of(
                                                "parameters",
                                                Map.of("p", Map.of("values", List.of("a")))))
                                .values())
                .containsOnlyKeys("p");
        assertThatThrownBy(
                        () ->
                                StartRequest.from(
                                                Map.of(
                                                        "parameters",
                                                        Map.of("p", Map.of("values", List.of(1)))))
                                        .values())
                .isInstanceOfSatisfying(
                        BadRequest.class, bad -> assertThat(bad.field()).isEqualTo("parameters"));
    }
}
