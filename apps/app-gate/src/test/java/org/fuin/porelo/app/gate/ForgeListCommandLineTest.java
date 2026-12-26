package org.fuin.porelo.app.gate;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.fuin.porelo.app.account.ForgeAdapters;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.junit.jupiter.api.Test;

/** The line of {@code porelo forge list} shows each service's major and minor. */
class ForgeListCommandLineTest {

    @Test
    void showsTheMajorAndTheMinorOfEachService() {
        final AdapterDescription description =
                AdapterDescription.of(
                        "acme",
                        List.of(),
                        new AdapterDescription.Service(
                                "review", "Review", 2, 1, List.of("read"), List.of("token")),
                        new AdapterDescription.Service(
                                "build", "Build", 3, List.of("read-status"), List.of("token")));

        assertThat(
                        ForgeListCommand.line(
                                new ForgeAdapters.Described("acme", false, description, null)))
                .isEqualTo(
                        "adapter   acme: review Review 2.1 read (takes token); build Build 3.0"
                                + " read-status (takes token)");
    }
}
