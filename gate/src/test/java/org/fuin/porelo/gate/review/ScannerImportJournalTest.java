package org.fuin.porelo.gate.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.fuin.porelo.build.api.review.ScannerBounds;
import org.junit.jupiter.api.Test;

class ScannerImportJournalTest {
    @Test
    void onlyAValidatedTerminalManifestPublishesPages() throws Exception {
        final var journal = journal();
        final var target = target();
        journal.begin(target);
        journal.stage(target.id(), 0, "{}".getBytes(StandardCharsets.UTF_8));
        assertThat(journal.pages(target.id())).isEmpty();
        final var validated = new java.util.concurrent.atomic.AtomicInteger();
        journal.publish(
                target,
                1,
                new ScannerImportJournal.Publication() {
                    @Override
                    public void validate(byte[] bytes) {
                        assertThat(new String(bytes, StandardCharsets.UTF_8)).isEqualTo("{}");
                        validated.incrementAndGet();
                    }

                    @Override
                    public ScannerImportState.Status finish() {
                        return ScannerImportState.Status.PARTIAL;
                    }
                });
        assertThat(validated.get()).isEqualTo(1);
        assertThat(journal.pages(target.id())).hasSize(1);
        assertThat(journal.state(target.id()).status())
                .isEqualTo(ScannerImportState.Status.PARTIAL);
    }

    @Test
    void restartCannotPromoteAnInterruptedImport() throws Exception {
        final var journal = journal();
        final var target = target();
        journal.begin(target);
        journal.stage(target.id(), 0, new byte[] {1});
        journal.recover();
        assertThat(journal.state(target.id()).status()).isEqualTo(ScannerImportState.Status.FAILED);
        assertThat(journal.pages(target.id())).isEmpty();
    }

    @Test
    void failedPartialAndEmptyImportsLeaveRetainedEvidenceReadable() throws Exception {
        for (final var status :
                new ScannerImportState.Status[] {
                    ScannerImportState.Status.PARTIAL,
                    ScannerImportState.Status.FAILED,
                    ScannerImportState.Status.COMPLETE
                }) {
            final var journal = journal();
            final var earlier = target();
            complete(journal, earlier, ScannerImportState.Status.COMPLETE);
            final var hashes = journal.state(earlier.id()).hashes();
            final var later = target();
            journal.begin(later);
            if (status == ScannerImportState.Status.FAILED) {
                journal.finish(later, status, "failed", 0);
            } else {
                journal.stage(later.id(), 0, "{}".getBytes(StandardCharsets.UTF_8));
                publish(journal, later, status);
            }
            assertThat(journal.state(earlier.id()).hashes()).isEqualTo(hashes);
            assertThat(journal.pages(earlier.id())).hasSize(1);
        }
    }

    @Test
    void missingChangedOrLinkedPublishedPagesFailLoudly() throws Exception {
        final var journal = journal();
        final var target = target();
        complete(journal, target, ScannerImportState.Status.COMPLETE);
        final Path page = journal.pages(target.id()).get(0);
        Files.write(page, new byte[] {2});
        assertThatThrownBy(() -> journal.pages(target.id()))
                .isInstanceOf(java.io.IOException.class);
        Files.delete(page);
        assertThatThrownBy(() -> journal.pages(target.id()))
                .isInstanceOf(java.io.IOException.class);
        Files.createSymbolicLink(page, Path.of("missing-canary"));
        assertThatThrownBy(() -> journal.pages(target.id()))
                .isInstanceOf(java.io.IOException.class);
    }

    @Test
    void onlyTheNewestThreeImportsOfAPairRemainAcrossRecovery() throws Exception {
        final Path root = root();
        ScannerImportJournal journal = new ScannerImportJournal(root);
        final List<ScannerTarget> targets = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            final var target = target();
            targets.add(target);
            complete(journal, target, ScannerImportState.Status.COMPLETE);
        }
        journal.close();
        journal = new ScannerImportJournal(root);
        journal.recover();
        assertThat(imports(root)).isEqualTo(ScannerImportJournal.KEPT_PER_PAIR);
        for (int i = 0; i < targets.size(); i++) {
            assertThat(Files.exists(root.resolve(targets.get(i).id()))).isEqualTo(i >= 4);
        }
        final var latest = target();
        complete(journal, latest, ScannerImportState.Status.PARTIAL);
        assertThat(Files.exists(root.resolve(targets.get(4).id()))).isFalse();
        assertThat(journal.pages(latest.id())).hasSize(1);
    }

    @Test
    void finishedImportsAcrossDifferentPairsAreGloballyBounded() throws Exception {
        final Path root = root();
        final var journal = new ScannerImportJournal(root);
        final List<ScannerTarget> targets = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            final var original = target();
            final var target =
                    new ScannerTarget(
                            new Scanner("scanner-" + i),
                            original.id(),
                            original.repository(),
                            original.head(),
                            original.root());
            targets.add(target);
            journal.begin(target);
            journal.finish(target, ScannerImportState.Status.FAILED, "failed", 0);
        }
        assertThat(imports(root)).isEqualTo(ScannerImportJournal.KEPT_TOTAL);
        for (int i = 0; i < targets.size(); i++) {
            assertThat(Files.exists(root.resolve(targets.get(i).id()))).isEqualTo(i >= 4);
        }
    }

    @Test
    void failedImportsNeverRemoveThePublishedImportOfTheirPair() throws Exception {
        final Path root = root();
        final var journal = new ScannerImportJournal(root);
        final var published = target();
        complete(journal, published, ScannerImportState.Status.COMPLETE);
        final var hashes = journal.state(published.id()).hashes();
        for (int i = 0; i < ScannerImportJournal.KEPT_PER_PAIR + 2; i++) {
            final var failed = target();
            journal.begin(failed);
            journal.finish(failed, ScannerImportState.Status.FAILED, "failed", 0);
            assertThat(journal.state(failed.id()).status())
                    .isEqualTo(ScannerImportState.Status.FAILED);
        }
        assertThat(journal.state(published.id()).hashes()).isEqualTo(hashes);
        assertThat(journal.pages(published.id())).hasSize(1);
        assertThat(imports(root)).isEqualTo(ScannerImportJournal.KEPT_PER_PAIR);
    }

    @Test
    void failedImportsOfOtherPairsNeverRemoveAPairsPublishedImport() throws Exception {
        final Path root = root();
        final var journal = new ScannerImportJournal(root);
        final var published = target();
        complete(journal, published, ScannerImportState.Status.PARTIAL);
        for (int i = 0; i < ScannerImportJournal.KEPT_TOTAL + 4; i++) {
            final var original = target();
            final var failed =
                    new ScannerTarget(
                            new Scanner("scanner-" + i),
                            original.id(),
                            original.repository(),
                            original.head(),
                            original.root());
            journal.begin(failed);
            journal.finish(failed, ScannerImportState.Status.FAILED, "failed", 0);
        }
        assertThat(journal.pages(published.id())).hasSize(1);
        assertThat(imports(root)).isEqualTo(ScannerImportJournal.KEPT_TOTAL);
    }

    @Test
    void aCloseAfterTheLastCheckStillWithholdsThePublication() throws Exception {
        final var journal = journal();
        final var target = target();
        journal.begin(target);
        journal.stage(target.id(), 0, "{}".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(
                        () ->
                                journal.publish(
                                        target,
                                        1,
                                        new ScannerImportJournal.Publication() {
                                            @Override
                                            public void validate(byte[] document) {}

                                            @Override
                                            public ScannerImportState.Status finish() {
                                                // A close between this check and the move.
                                                journal.withhold();
                                                return ScannerImportState.Status.COMPLETE;
                                            }
                                        }))
                .isInstanceOf(ScannerRefused.class)
                .hasMessage("cancelled");
        assertThat(journal.state(target.id()).status()).isEqualTo(ScannerImportState.Status.HELD);
        assertThat(journal.pages(target.id())).isEmpty();
    }

    @Test
    void aSyncThatFailsAfterTheManifestMovedLeavesTheImportFailed() throws Exception {
        final Path root = root();
        final var armed = new java.util.concurrent.atomic.AtomicReference<Path>();
        final var journal =
                new ScannerImportJournal(
                        root,
                        directory -> {
                            if (directory.equals(armed.getAndSet(null))) {
                                throw new java.io.IOException("sync failed");
                            }
                        });
        final var target = target();
        journal.begin(target);
        journal.stage(target.id(), 0, "{}".getBytes(StandardCharsets.UTF_8));
        armed.set(root.toAbsolutePath().normalize().resolve(target.id()));
        assertThatThrownBy(() -> publish(journal, target, ScannerImportState.Status.COMPLETE))
                .isInstanceOf(java.io.IOException.class)
                .hasMessage("sync failed");
        assertThat(armed.get()).as("the failing sync ran").isNull();
        assertThat(journal.state(target.id()).status()).isEqualTo(ScannerImportState.Status.FAILED);
        assertThat(journal.state(target.id()).reason()).isEqualTo("storage");
        assertThat(journal.pages(target.id())).isEmpty();
    }

    @Test
    void aSecondJournalCannotOpenAnOwnedRoot() throws Exception {
        final Path root = root();
        final var owner = new ScannerImportJournal(root);
        assertThatThrownBy(() -> new ScannerImportJournal(root))
                .isInstanceOf(java.io.IOException.class)
                .hasMessage("scanner state root is owned by another journal");
        owner.close();
        assertThatThrownBy(() -> owner.begin(target())).isInstanceOf(java.io.IOException.class);
        try (final var next = new ScannerImportJournal(root)) {
            next.recover();
        }
    }

    @Test
    void theDerivedPageCapRefusesStagingOrPublishingMorePages() throws Exception {
        final var journal = journal();
        final var target = target();
        journal.begin(target);
        assertThat(ScannerBounds.PAGES).isEqualTo(116);
        assertThatThrownBy(() -> journal.stage(target.id(), ScannerBounds.PAGES, new byte[] {1}))
                .isInstanceOf(java.io.IOException.class);
        assertThatThrownBy(
                        () ->
                                journal.publish(
                                        target,
                                        ScannerBounds.PAGES + 1,
                                        new ScannerImportJournal.Publication() {
                                            @Override
                                            public void validate(byte[] document) {
                                                throw new AssertionError(
                                                        "must refuse before reading pages");
                                            }

                                            @Override
                                            public ScannerImportState.Status finish() {
                                                throw new AssertionError(
                                                        "must refuse before publication");
                                            }
                                        }))
                .isInstanceOf(java.io.IOException.class);
        assertThat(journal.pages(target.id())).isEmpty();
    }

    private static void complete(
            ScannerImportJournal journal, ScannerTarget target, ScannerImportState.Status status)
            throws Exception {
        journal.begin(target);
        journal.stage(target.id(), 0, "{}".getBytes(StandardCharsets.UTF_8));
        publish(journal, target, status);
    }

    private static void publish(
            ScannerImportJournal journal, ScannerTarget target, ScannerImportState.Status status)
            throws Exception {
        journal.publish(
                target,
                1,
                new ScannerImportJournal.Publication() {
                    @Override
                    public void validate(byte[] document) {}

                    @Override
                    public ScannerImportState.Status finish() {
                        return status;
                    }
                });
    }

    /** The import directories in a root, without the journal's lock file. */
    private static long imports(Path root) throws Exception {
        try (final var entries = Files.list(root)) {
            return entries.filter(Files::isDirectory).count();
        }
    }

    private static ScannerImportJournal journal() throws Exception {
        return new ScannerImportJournal(root());
    }

    private static Path root() throws Exception {
        Files.createDirectories(Path.of("target"));
        return Files.createTempDirectory(Path.of("target"), "scanner-journal-");
    }

    private static ScannerTarget target() {
        return new ScannerTarget(
                new Scanner("scanner-test"),
                UUID.randomUUID().toString(),
                "urn:porelo:repository:project:repository",
                "a".repeat(40),
                Path.of("/verified/repository"));
    }
}
