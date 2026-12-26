package org.fuin.porelo.vault.oauth;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;

/** The time limits of the calls to an authorization service under the account's factors. */
class OAuthTimeFactorsTest {

    @Test
    void everyAnswerFromAServiceFollowsTheServicesFactor() {
        final LimitFactors doubled = LimitFactors.parse("services=2");

        assertThat(ClientRegistration.requestLimit(doubled)).isEqualTo(Duration.ofSeconds(60));
        assertThat(Grants.requestLimit(doubled)).isEqualTo(Duration.ofSeconds(60));
        assertThat(ServiceMetadata.requestLimit(doubled)).isEqualTo(Duration.ofSeconds(60));
        assertThat(TokenPurchase.requestLimit(doubled)).isEqualTo(Duration.ofSeconds(60));

        final LimitFactors plain = LimitFactors.DEFAULT;
        assertThat(ClientRegistration.requestLimit(plain)).isEqualTo(Duration.ofSeconds(30));
        assertThat(Grants.requestLimit(plain)).isEqualTo(Duration.ofSeconds(30));
        assertThat(ServiceMetadata.requestLimit(plain)).isEqualTo(Duration.ofSeconds(30));
        assertThat(TokenPurchase.requestLimit(plain)).isEqualTo(Duration.ofSeconds(30));
    }

    @Test
    void howLongARefusalIsKeptFollowsThePollingFactor() {
        final LimitFactors doubled = LimitFactors.parse("polling=2");

        assertThat(TokenPurchase.refusalHeld(doubled)).isEqualTo(Duration.ofSeconds(10));
        assertThat(TokenPurchase.refusalHeld(LimitFactors.DEFAULT))
                .isEqualTo(Duration.ofSeconds(5));
    }
}
