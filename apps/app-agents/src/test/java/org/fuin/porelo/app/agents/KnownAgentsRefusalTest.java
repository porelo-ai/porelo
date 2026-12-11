package org.fuin.porelo.app.agents;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.concurrent.TimeoutException;
import org.fuin.porelo.agent.api.AgentException;
import org.fuin.porelo.wire.varlink.VarlinkTimeoutException;
import org.junit.jupiter.api.Test;

/** Which start refusals the daemon keeps until a program changes, and which it asks again. */
class KnownAgentsRefusalTest {

    @Test
    void aTimeoutOrAFailedStartMayPassAndIsAskedAgain() {
        // Prevents an agent that was slow once, or whose start failed once, staying refused.
        assertThat(KnownAgents.lasting(new AgentException("not ready", new TimeoutException())))
                .isFalse();
        assertThat(
                        KnownAgents.lasting(
                                new AgentException(
                                        "no answer",
                                        new VarlinkTimeoutException(
                                                "find", java.time.Duration.ofSeconds(1)))))
                .isFalse();
        assertThat(KnownAgents.lasting(new AgentException("Cannot start", new IOException())))
                .isFalse();
    }

    @Test
    void aRefusalOfWhatTheProgramSaidLasts() {
        // Prevents an agent that will never start being started on every call.
        assertThat(KnownAgents.lasting(new AgentException("exited without becoming ready")))
                .isTrue();
    }
}
