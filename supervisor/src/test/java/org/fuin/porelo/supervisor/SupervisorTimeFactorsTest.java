package org.fuin.porelo.supervisor;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;

/** The supervisor's time limits under the account's factors. */
class SupervisorTimeFactorsTest {

    @Test
    void everyAnswerFromAServiceFollowsTheServicesFactor() {
        final LimitFactors doubled = LimitFactors.parse("services=2");

        assertThat(UnixHttp.idle(doubled)).isEqualTo(Duration.ofMinutes(20));
        assertThat(VaultProxy.connect(doubled)).isEqualTo(Duration.ofSeconds(60));
        assertThat(VaultProxy.answering(doubled)).isEqualTo(Duration.ofSeconds(60));
        assertThat(VaultProxy.upstream(doubled)).isEqualTo(Duration.ofMinutes(20));

        final LimitFactors plain = LimitFactors.DEFAULT;
        assertThat(UnixHttp.idle(plain)).isEqualTo(Duration.ofMinutes(10));
        assertThat(VaultProxy.connect(plain)).isEqualTo(Duration.ofSeconds(30));
        assertThat(VaultProxy.answering(plain)).isEqualTo(Duration.ofSeconds(30));
        assertThat(VaultProxy.upstream(plain)).isEqualTo(Duration.ofMinutes(10));
    }

    @Test
    void aBrokersConnectAndClosingFollowTheMachinesFactor() {
        final LimitFactors doubled = LimitFactors.parse("machines=2");

        assertThat(RepositoryProxy.connect(doubled)).isEqualTo(Duration.ofSeconds(60));
        assertThat(VaultProxy.closing(doubled)).isEqualTo(Duration.ofSeconds(4));
        assertThat(RepositoryProxy.connect(LimitFactors.DEFAULT)).isEqualTo(Duration.ofSeconds(30));
        assertThat(VaultProxy.closing(LimitFactors.DEFAULT)).isEqualTo(Duration.ofSeconds(2));
    }

    @Test
    void aTasksConnectionsFollowTheMachinesFactorHereAndTheServicesFactorOutside() {
        assertThat(EgressProxy.Waits.of(LimitFactors.DEFAULT))
                .isEqualTo(
                        new EgressProxy.Waits(
                                Duration.ofSeconds(10),
                                Duration.ofSeconds(30),
                                Duration.ofHours(1),
                                Duration.ofMinutes(10),
                                Duration.ofSeconds(5)));
        assertThat(EgressProxy.Waits.of(LimitFactors.parse("machines=2,services=3")))
                .isEqualTo(
                        new EgressProxy.Waits(
                                Duration.ofSeconds(20),
                                Duration.ofSeconds(90),
                                Duration.ofHours(3),
                                Duration.ofMinutes(30),
                                Duration.ofSeconds(10)));
    }
}
