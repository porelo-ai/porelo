package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;

/** How a connection of the task is carried to the container server. */
class ContainerWayTest {

    private static final String ID = "a".repeat(64);

    @Test
    void oneConnectionGoesOutAsTwoTheAnswersHalfFirst() {
        // Harm: over one connection the network of the task keeps the rest of a longer answer once
        // the client has ended its half.
        final String line = ContainerWay.listener(40000, ID, 5432, 50, LimitFactors.DEFAULT);

        assertThat(line.indexOf(":down.$k." + ID + ":5432,proxyport=50"))
                .as("the half that reads the answer comes first")
                .isPositive()
                .isLessThan(line.indexOf("!!PROXY:"));
        assertThat(line).contains(":up.$k." + ID + ":5432,proxyport=50'");
    }

    @Test
    void theEndOfAnAnswerReachesAClientThatHasNotEndedItsHalf() {
        // Harm: a client that reads an answer to its end waits for ever.
        assertThat(ContainerWay.listener(40000, ID, 5432, 50, LimitFactors.DEFAULT))
                .contains(" FD:0,shut-down PROXY:");
    }

    @Test
    void itListensInTheTaskAlone() {
        assertThat(ContainerWay.listener(2375, ContainerWay.CALLS, 2375, 50, LimitFactors.DEFAULT))
                .contains(" TCP4-LISTEN:2375,bind=127.0.0.1,backlog=256,fork ");
    }

    @Test
    void aTargetThatIsNoFullIdIsRefused() {
        // Harm: a name with a quote in it becomes a command of the task's root.
        assertThatThrownBy(
                        () ->
                                ContainerWay.listener(
                                        40000, ID + "'; id #", 5432, 50, LimitFactors.DEFAULT))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
