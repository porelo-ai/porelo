package org.fuin.porelo.app.account;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.junit.jupiter.api.Test;

/** Tests for {@link AdapterRows}. */
class AdapterRowsTest {

    private static AdapterDescription described(final int minor) {
        return new AdapterDescription(
                "acme",
                List.of(
                        new AdapterDescription.Service(
                                "review", "Review", 3, minor, List.of("read"), List.of("token"))),
                List.of("https://git.acme.example/"));
    }

    @Test
    void aServicesVersionIsAnsweredAsTwoNumbersAndTheMinorOnlyAboveZero() {
        // Harm: a client that reads the version as a number gets the describe's text.
        assertThat(AdapterRows.services(described(1)))
                .containsExactly(
                        Map.of(
                                "name",
                                "review",
                                "contract",
                                "Review",
                                "version",
                                3,
                                "minor",
                                1,
                                "functions",
                                List.of("read"),
                                "credentialKinds",
                                List.of("token")));
        assertThat(AdapterRows.services(described(0)).getFirst()).doesNotContainKey("minor");
    }

    @Test
    void everyOtherMemberIsTheDescribesOwn() {
        assertThat(AdapterRows.of(described(1)))
                .containsEntry("adapter", "acme")
                .containsEntry("git", Map.of("addresses", List.of("https://git.acme.example/")))
                .containsOnlyKeys("adapter", "services", "git");
    }
}
