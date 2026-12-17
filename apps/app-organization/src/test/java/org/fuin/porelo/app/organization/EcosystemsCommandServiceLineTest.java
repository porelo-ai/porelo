package org.fuin.porelo.app.organization;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The service line of {@code porelo ecosystems} shows the contract's major and minor. */
class EcosystemsCommandServiceLineTest {

    @Test
    void showsTheMinorTheDaemonAnswersAndZeroWhereItAnswersNone() {
        assertThat(
                        EcosystemsCommand.serviceLine(
                                Map.of(
                                        "name",
                                        "build-tool",
                                        "contract",
                                        "Ecosystem",
                                        "version",
                                        4,
                                        "minor",
                                        1,
                                        "functions",
                                        List.of("detect"))))
                .isEqualTo("  service: build-tool Ecosystem 4.1 functions: [detect]");
        assertThat(
                        EcosystemsCommand.serviceLine(
                                Map.of(
                                        "name",
                                        "build-tool",
                                        "contract",
                                        "Ecosystem",
                                        "version",
                                        4,
                                        "functions",
                                        List.of("detect"))))
                .contains("Ecosystem 4.0 functions");
    }
}
