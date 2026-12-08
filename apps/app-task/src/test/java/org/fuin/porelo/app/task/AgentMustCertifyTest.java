package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** When a start's own agent must be able to certify its task before the workspace opens. */
class AgentMustCertifyTest {

    @Test
    void aStartOnAHostWithAWorkspaceNeedsItsAgentToCertify() {
        assertThat(TaskLaunch.agentMustCertify(true, true, false)).isTrue();
    }

    @Test
    void aStartThatDrewAKeyCertifiedAheadNeedsNoAgentOnAHost() {
        assertThat(TaskLaunch.agentMustCertify(true, true, true))
                .as("the drawn key certifies the task itself")
                .isFalse();
    }

    @Test
    void aMachineThatIsNoHostOrAStartWithoutAWorkspaceNeedsNoAgent() {
        assertThat(TaskLaunch.agentMustCertify(true, false, false)).isFalse();
        assertThat(TaskLaunch.agentMustCertify(false, true, false)).isFalse();
    }
}
