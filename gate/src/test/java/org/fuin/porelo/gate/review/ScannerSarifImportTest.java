package org.fuin.porelo.gate.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class ScannerSarifImportTest {

    @Test
    void errorNotificationsMakeSuccessfulInvocationsPartial() throws Exception {
        for (final String property :
                new String[] {"toolExecutionNotifications", "toolConfigurationNotifications"}) {
            final String notifications =
                    "\""
                            + property
                            + "\":[{\"level\":\"error\",\"message\":{\"text\":\"discarded-canary\"}}]";
            final String successful =
                    "{\"invocations\":[{\"executionSuccessful\":true,"
                            + notifications
                            + "}],\"results\":[]}";
            assertThat(read(successful).runs().get(0).completeness())
                    .isEqualTo(Completeness.PARTIAL);
            assertThat(read(successful).toString()).doesNotContain("discarded-canary");
            assertThatThrownBy(
                            () ->
                                    read(
                                            successful.replace(
                                                    "\"executionSuccessful\":true",
                                                    "\"executionSuccessful\":false")))
                    .hasMessage("execution-failed");
        }
    }

    private static final Path ROOT = Path.of("/verified/repository");

    @Test
    void snippetsAndSuppressionAuthorityAreNotImported() throws Exception {
        final var report =
                read(
                        """
                        {"invocations":[{"executionSuccessful":true}],"results":[
                          {"ruleId":"rule","message":{"text":"retained"},"baselineState":"absent",
                           "suppressions":[{"status":"accepted","justification":"discarded-canary"}],
                           "locations":[{"physicalLocation":{"artifactLocation":{"uri":"src/A.java"},
                             "contextRegion":{"snippet":{"text":"discarded-canary"}},
                             "region":{"startLine":1,"endLine":1,"snippet":{"text":"discarded-canary"},"startColumn":1}}}]},
                          {"kind":"pass"}]}
                        """);
        assertThat(report.runs().get(0).inputResults()).isEqualTo(2);
        assertThat(report.runs().get(0).diagnostics())
                .singleElement()
                .satisfies(
                        d -> {
                            assertThat(d.suppressed()).isTrue();
                            assertThat(d.path()).isEqualTo("src/A.java");
                            assertThat(d.withheld()).isFalse();
                        });
        assertThat(report.runs().get(0).completeness()).isEqualTo(Completeness.COMPLETE);
        assertThat(report.toString()).doesNotContain("discarded-canary", "accepted", "absent");
    }

    @Test
    void missingResultsDifferFromAnExplicitEmptySuccessfulRun() throws Exception {
        assertThat(
                        read("{\"invocations\":[{\"executionSuccessful\":true}]}")
                                .runs()
                                .get(0)
                                .completeness())
                .isEqualTo(Completeness.PARTIAL);
        assertThat(
                        read("{\"invocations\":[{\"executionSuccessful\":true}],\"results\":[]}")
                                .runs()
                                .get(0)
                                .completeness())
                .isEqualTo(Completeness.COMPLETE);
    }

    @Test
    void missingOrFailedInvocationEvidenceCannotBecomeComplete() throws Exception {
        assertThat(read("{\"results\":[]}").runs().get(0).completeness())
                .isEqualTo(Completeness.PARTIAL);
        assertThatThrownBy(
                        () ->
                                read(
                                        "{\"invocations\":[{\"executionSuccessful\":false}],\"results\":[]}"))
                .isInstanceOf(ScannerRefused.class)
                .hasMessage("execution-failed");
    }

    @Test
    void strippedPropertiesNeverEnterTheProjection() throws Exception {
        final String result =
                "{\"ruleId\":\"safe-rule\",\"message\":{\"text\":\"retained-canary\"},\"suppressions\":[{\"justification\":\"secret-canary\"}],\"codeFlows\":[{\"secret\":\"secret-canary\"}],\"fixes\":[{\"secret\":\"secret-canary\"}]}";
        final var report =
                read(
                        "{\"invocations\":[{\"executionSuccessful\":true,\"commandLine\":\"secret-canary\",\"environmentVariables\":{\"secret\":\"secret-canary\"}}],\"artifacts\":[{\"contents\":{\"text\":\"secret-canary\"}}],\"results\":["
                                + result
                                + "]}");
        assertThat(report.toString()).contains("retained-canary").doesNotContain("secret-canary");
        assertThat(report.runs().get(0).diagnostics())
                .singleElement()
                .satisfies(d -> assertThat(d.suppressed()).isTrue());
    }

    @Test
    void limitsAreGlobalAndCountSuppressedOrPassResults() {
        final String runs = "{\"results\":[]},".repeat(16) + "{\"results\":[]}";
        assertThatThrownBy(() -> parse("{\"version\":\"2.1.0\",\"runs\":[" + runs + "]}"))
                .hasMessage("runs");
        final String result = "{\"kind\":\"pass\",\"suppressions\":[{}]}";
        assertThatThrownBy(
                        () ->
                                parse(
                                        "{\"version\":\"2.1.0\",\"runs\":[{\"results\":["
                                                + (result + ",").repeat(4999)
                                                + result
                                                + "]},{\"results\":["
                                                + (result + ",").repeat(5000)
                                                + result
                                                + "]}]}"))
                .hasMessage("results");
    }

    @Test
    void exactInputRunAndResultLimitsRemainAdmissible() throws Exception {
        final String run = "{\"invocations\":[{\"executionSuccessful\":true}],\"results\":[]}";
        assertThat(
                        parse(
                                        "{\"version\":\"2.1.0\",\"runs\":["
                                                + (run + ",").repeat(15)
                                                + run
                                                + "]}")
                                .runs())
                .hasSize(16);
        final String result = "{\"kind\":\"pass\"}";
        assertThat(
                        read("{\"invocations\":[{\"executionSuccessful\":true}],\"results\":["
                                        + (result + ",").repeat(9999)
                                        + result
                                        + "]}")
                                .runs()
                                .get(0)
                                .inputResults())
                .isEqualTo(10000);
        final String document = "{\"version\":\"2.1.0\",\"runs\":[" + run + "]}";
        assertThat(
                        parse(
                                        document
                                                + " "
                                                        .repeat(
                                                                ScannerSarifImport.MAX_BYTES
                                                                        - document.length()))
                                .runs())
                .hasSize(1);
    }

    @Test
    void limitsAreCheckedBeforeTheUnreadRemainder() throws Exception {
        final String prefix =
                "{\"version\":\"2.1.0\",\"runs\":[" + "{\"results\":[]},".repeat(16) + "{";
        final byte[] bytes = (prefix + " ".repeat(1_000_000)).getBytes(StandardCharsets.UTF_8);
        final var stream = new ByteArrayInputStream(bytes);
        assertThatThrownBy(() -> ScannerSarifImport.read(stream, ROOT)).hasMessage("runs");
        assertThat(stream.available()).isGreaterThan(900_000);
    }

    @Test
    void externalFragmentsLeaveTheRunPartialWithoutAccess() throws Exception {
        final var report =
                read(
                        "{\"invocations\":[{\"executionSuccessful\":true}],\"externalPropertyFileReferences\":{\"results\":[{\"location\":{\"uri\":\"file:///unreadable/scanner-canary\"}}]},\"results\":[]}");
        assertThat(report.runs().get(0).completeness()).isEqualTo(Completeness.PARTIAL);
        assertThat(report.toString()).doesNotContain("scanner-canary");
    }

    @Test
    void eachStrippedPayloadIsAbsentFromWrittenPages() throws Exception {
        final var target =
                new ScannerTarget(
                        new Scanner("test-scanner"),
                        java.util.UUID.randomUUID().toString(),
                        "urn:porelo:repository:project:repository",
                        "a".repeat(40),
                        ROOT);
        for (final String property :
                new String[] {
                    "attachments",
                    "graphs",
                    "graphTraversals",
                    "codeFlows",
                    "stacks",
                    "fixes",
                    "fingerprints",
                    "partialFingerprints",
                    "properties",
                    "relatedLocations",
                    "analysisTarget"
                }) {
            final String result =
                    "{\"ruleId\":\"rule\",\"message\":{\"text\":\"retained-canary\",\"markdown\":\"discarded-canary\",\"arguments\":[\"discarded-canary\"]},\""
                            + property
                            + "\":{\"payload\":\"discarded-canary\"}}";
            final var report =
                    read(
                            "{\"invocations\":[{\"executionSuccessful\":true}],\"results\":["
                                    + result
                                    + "]}");
            final java.util.List<byte[]> pages = new java.util.ArrayList<>();
            new ReviewSarif().scannerPages(target, report, pages::add);
            assertThat(new String(pages.get(0), StandardCharsets.UTF_8))
                    .as("%s", property)
                    .contains("retained-canary")
                    .doesNotContain("discarded-canary");
        }
    }

    @Test
    void hostileJsonFailsWithoutRepeatingItsText() {
        for (final String document :
                new String[] {
                    "{\"secret-canary\":",
                    "{\"version\":\"2.1.0\",\"runs\":[],\"runs\":[]}",
                    "{} {}"
                }) {
            assertThatThrownBy(() -> parse(document))
                    .isInstanceOf(ScannerRefused.class)
                    .hasMessageNotContaining("secret-canary");
        }
    }

    private static ScannerReport read(String run) throws Exception {
        return parse("{\"version\":\"2.1.0\",\"runs\":[" + run + "]}");
    }

    static ScannerReport parse(String json) throws Exception {
        return ScannerSarifImport.read(
                new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)), ROOT);
    }
}
