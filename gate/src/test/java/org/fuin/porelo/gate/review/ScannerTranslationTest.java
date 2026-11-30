package org.fuin.porelo.gate.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ScannerTranslationTest {
    private static ScannerTarget target() {
        return new ScannerTarget(
                new Scanner("test-scanner"),
                UUID.randomUUID().toString(),
                "urn:porelo:repository:project:repository",
                "a".repeat(40),
                Path.of("/verified/repository"));
    }

    @Test
    void aScannerPageBecomesChannelStampedFindingsOnly() throws Exception {
        final ScannerTarget target = target();
        final var diagnostic =
                new ScannerReport.Diagnostic(
                        "unsafe-input",
                        "warning",
                        "Literal [braces] {text} \\ value",
                        "src/A.java",
                        2,
                        3,
                        0,
                        true,
                        false);
        final List<byte[]> pages = new ArrayList<>();
        new ReviewSarif()
                .scannerPages(
                        target,
                        new ScannerReport(
                                List.of(
                                        new ScannerReport.ScanRun(
                                                List.of(diagnostic), 1, Completeness.COMPLETE))),
                        pages::add);
        final var result = new ProfileTranslator().readScanner(pages.get(0), target);
        assertThat(result.completeness()).isEqualTo(Completeness.COMPLETE);
        assertThat(result.page())
                .isNotNull()
                .satisfies(
                        page ->
                                assertThat(page.findings())
                                        .singleElement()
                                        .satisfies(
                                                finding -> {
                                                    assertThat(finding.scanner())
                                                            .isEqualTo(target.scanner());
                                                    assertThat(finding.body().text())
                                                            .isEqualTo(diagnostic.text());
                                                    assertThat(finding.importedSuppression())
                                                            .isTrue();
                                                    assertThat(finding.anchor())
                                                            .isEqualTo(
                                                                    new LineAnchor(
                                                                            "src/A.java",
                                                                            Side.NEW,
                                                                            2,
                                                                            3));
                                                }));
        assertThatThrownBy(() -> new ProfileTranslator().readScanner(pages.get(0), target()))
                .isInstanceOf(ProfileRefused.class)
                .hasMessageContaining("channel");
    }

    @Test
    void scannerPagesPreserveCountsCompletenessAndProfileBounds() throws Exception {
        final ScannerTarget target = target();
        final List<ScannerReport.Diagnostic> diagnostics = new ArrayList<>();
        for (int i = 0; i < 201; i++) {
            diagnostics.add(
                    new ScannerReport.Diagnostic(
                            "rule", "note", "retained", null, 0, 0, i, false, true));
        }
        final List<byte[]> pages = new ArrayList<>();
        new ReviewSarif()
                .scannerPages(
                        target,
                        new ScannerReport(
                                List.of(
                                        new ScannerReport.ScanRun(
                                                diagnostics, 201, Completeness.PARTIAL))),
                        pages::add);
        assertThat(pages).hasSize(3);
        int count = 0;
        for (int i = 0; i < pages.size(); i++) {
            assertThat(pages.get(i).length).isLessThan(1024 * 1024);
            final var translated = new ProfileTranslator().readScanner(pages.get(i), target);
            assertThat(translated.completeness()).isEqualTo(Completeness.PARTIAL);
            final ScannerPage page = java.util.Objects.requireNonNull(translated.page());
            assertThat(page.pageIndex()).isEqualTo(i);
            assertThat(page.pageCount()).isEqualTo(3);
            assertThat(page.findings()).hasSizeLessThanOrEqualTo(100);
            count += page.findings().size();
        }
        assertThat(count).isEqualTo(201);
    }

    @Test
    void scannerEvidenceHasSeparateTypes() {
        assertThat(Producer.class.isAssignableFrom(Scanner.class)).isFalse();
        // No comment channel carries a scanner: the comment paths exclude it by type.
        assertThat(ProfileChannel.class.getPermittedSubclasses())
                .allSatisfy(
                        channel ->
                                assertThat(
                                                java.util.Arrays.stream(
                                                                channel.getRecordComponents())
                                                        .map(
                                                                java.lang.reflect.RecordComponent
                                                                        ::getType))
                                        .doesNotContain(Scanner.class, ScannerTarget.class));
        assertThat(ReviewItem.class.isAssignableFrom(ScannerFinding.class)).isFalse();
        assertThat(
                        java.util.Arrays.stream(ProfileRead.class.getRecordComponents())
                                .map(java.lang.reflect.RecordComponent::getType))
                .doesNotContain(ScannerPage.class, ScannerRead.class);
        assertThat(
                        java.util.Arrays.stream(ScannerRead.class.getRecordComponents())
                                .map(java.lang.reflect.RecordComponent::getName))
                .containsExactly("page", "completeness");
    }
}
