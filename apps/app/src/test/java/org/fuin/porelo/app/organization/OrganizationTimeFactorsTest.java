package org.fuin.porelo.app.organization;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;

/** The organization area's time limits under the account's factors. */
class OrganizationTimeFactorsTest {

    @Test
    void refreshingAgainFollowsTheRetriesFactor() {
        assertThat(OrgRefreshCommand.retry(LimitFactors.parse("retries=2")))
                .isEqualTo(Duration.ofSeconds(20));
        assertThat(OrgRefreshCommand.retry(LimitFactors.DEFAULT)).isEqualTo(Duration.ofSeconds(10));
    }

    @Test
    void aRefreshAndItsWorkersEndFollowTheMachinesFactor() {
        final LimitFactors doubled = LimitFactors.parse("machines=2");

        assertThat(OrgRefreshCommand.refreshLimit(doubled, OrgRefreshCommand.LIMIT))
                .isEqualTo(Duration.ofMinutes(4));
        assertThat(OrgRefreshCommand.workerEnd(doubled)).isEqualTo(Duration.ofSeconds(20));
        assertThat(OrgRefreshCommand.refreshLimit(LimitFactors.DEFAULT, OrgRefreshCommand.LIMIT))
                .isEqualTo(Duration.ofMinutes(2));
        assertThat(OrgRefreshCommand.workerEnd(LimitFactors.DEFAULT))
                .isEqualTo(Duration.ofSeconds(10));
    }
}
