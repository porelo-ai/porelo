package org.fuin.porelo.supervisor;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** What the broker's record prints of itself, as a line must never carry what it holds. */
class SecretRecordTextTest {

    private static final String SECRET = "s3cret-value";

    @Test
    void aGrantedTokenDoesNotPrintTheCredential() {
        assertThat(new TokenExchange.Granted(SECRET, "route").toString())
                .contains("route")
                .doesNotContain(SECRET);
    }
}
