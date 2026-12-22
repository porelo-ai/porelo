package org.fuin.porelo.agent.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.fuin.porelo.contracts.adapter.agent.EndedAnswer;
import org.junit.jupiter.api.Test;

/** Tests for {@link AgentEnd} as it crosses the agent protocol. */
class AgentEndTest {

    @Test
    void anEndCrossesTheWireAndComesBackTheSame() {
        final AgentEnd refused =
                new AgentEnd(false, "This request requires more credits", "provider", 402);
        final AgentEnd finished = new AgentEnd(true, "", "agent", null);

        assertThat(crossed(refused)).isEqualTo(refused);
        assertThat(crossed(finished)).isEqualTo(finished);
        assertThat(AgentRecords.ended(finished).toDocument().toString()).doesNotContain("status");
    }

    @Test
    void anAgentThatSaysNothingAboutItsEndAnswersNoEnd() {

        // An adapter built before the method answers nothing, as today: no end is reported rather
        // than a wrong one.
        final Agent quiet =
                new TestAgent() {
                    @Override
                    public String name() {
                        return "quiet";
                    }

                    @Override
                    public AgentDefinition definition() {
                        throw new UnsupportedOperationException();
                    }
                };
        assertThat(quiet.ended("{\"type\":\"result\"}")).isNull();
        assertThat(read(Map.of())).isNull();
    }

    @Test
    void anEndOutOfShapeIsNoEndAndWhatItLeavesOutHasItsDefault() {
        // Harm: a run is reported as ended in a way its agent never said.
        assertThat(read(Map.of("ended", Map.of("error", "it broke")))).isNull();
        assertThat(read(Map.of("ended", Map.of("finished", true, "status", 1.5)))).isNull();
        assertThat(read(Map.of("ended", Map.of("finished", true, "status", 1L << 40)))).isNull();
        assertThat(read(Map.of("ended", Map.of("finished", true))))
                .isEqualTo(new AgentEnd(true, "", AgentEnd.AGENT, null));
    }

    private static AgentEnd crossed(final AgentEnd ended) {
        return read(AgentRecords.ended(ended).toDocument());
    }

    private static AgentEnd read(final Map<String, ?> answer) {
        return AgentRecords.ended(EndedAnswer.read(answer).orThrow());
    }
}
