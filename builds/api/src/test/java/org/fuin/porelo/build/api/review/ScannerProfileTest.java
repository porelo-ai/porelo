package org.fuin.porelo.build.api.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.Objects;
import org.junit.jupiter.api.Test;

class ScannerProfileTest {

    @Test
    void scannerPageCapMatchesTheDerivedBound() throws Exception {
        assertThat(ScannerBounds.PAGES)
                .isEqualTo(
                        (ScannerBounds.RESULTS + ScannerBounds.PAGE_RESULTS - 1)
                                        / ScannerBounds.PAGE_RESULTS
                                + ScannerBounds.RUNS);
        try (final var input =
                Objects.requireNonNull(
                        ScannerProfileTest.class.getResourceAsStream(
                                "/porelo-contracts/json-schema/review/review-profile-3.schema.json"))) {
            final var properties =
                    new com.fasterxml.jackson.databind.ObjectMapper()
                            .readTree(input)
                            .path("properties")
                            .path("runs")
                            .path("items")
                            .path("properties")
                            .path("properties")
                            .path("properties");
            assertThat(properties.path("porelo/pageCount").path("maximum").asInt())
                    .isEqualTo(ScannerBounds.PAGES);
            assertThat(properties.path("porelo/pageIndex").path("maximum").asInt())
                    .isEqualTo(ScannerBounds.PAGES - 1);
        }
    }

    @Test
    void onlyTheScannerChannelAcceptsAScannerDocument() throws Exception {
        final var page = SarifReading.read(fixture().getBytes(StandardCharsets.UTF_8));
        assertThat(ProfileCheck.check(ProfileCheck.Channel.SCANNER, page)).isSameAs(page);
        for (final var channel :
                new ProfileCheck.Channel[] {
                    ProfileCheck.Channel.ADAPTER, ProfileCheck.Channel.TASK
                }) {
            assertThatThrownBy(() -> ProfileCheck.check(channel, page))
                    .isInstanceOf(SarifRefused.class);
        }
    }

    @Test
    void scannerDocumentsRequireExplicitCompletenessAndClosedFields() throws Exception {
        final String fixture = fixture();
        for (final String status : new String[] {"complete", "partial", "failed", "unknown"}) {
            assertThat(
                            SarifReading.read(
                                            fixture.replace("\"complete\"", "\"" + status + "\"")
                                                    .getBytes(StandardCharsets.UTF_8))
                                    .getRuns())
                    .hasSize(1);
        }
        assertThatThrownBy(
                        () ->
                                SarifReading.read(
                                        fixture.replace(
                                                        "\"porelo/completeness\": \"complete\",",
                                                        "")
                                                .getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(SarifRefused.class);
        assertThatThrownBy(
                        () ->
                                SarifReading.read(
                                        fixture.replace(
                                                        "\"ruleId\":",
                                                        "\"codeFlows\": [], \"ruleId\":")
                                                .getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(SarifRefused.class);
    }

    @Test
    void scannerCannotSupplyAResolveProducerOrUnsafeText() throws Exception {
        final String fixture = fixture();
        for (final String altered :
                new String[] {
                    fixture.replace(
                            "\"porelo/sourceKind\": \"scanner\"",
                            "\"porelo/sourceKind\": \"task\""),
                    fixture.replace(
                            "\"porelo/inputResults\": 1",
                            "\"porelo/resolveThreads\": [\"thread\"], \"porelo/inputResults\": 1"),
                    fixture.replace("Validate the input.", "[embedded link](https://example.test)"),
                    fixture.replace("\"porelo/pageIndex\": 0", "\"porelo/pageIndex\": 1")
                }) {
            assertThatThrownBy(
                            () ->
                                    ProfileCheck.check(
                                            ProfileCheck.Channel.SCANNER,
                                            SarifReading.read(
                                                    altered.getBytes(StandardCharsets.UTF_8))))
                    .isInstanceOf(SarifRefused.class);
        }
    }

    private static String fixture() throws Exception {
        try (final var in =
                Objects.requireNonNull(
                        ScannerProfileTest.class.getResourceAsStream(
                                "fixtures/scanner-complete.sarif.json"))) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
