package org.fuin.porelo.app.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.app.PoreloCli;
import org.fuin.porelo.app.ScannerBudgetChild;
import org.fuin.porelo.gate.review.Scanner;
import org.fuin.porelo.gate.review.ScannerImportJournal;
import org.fuin.porelo.gate.review.ScannerImportState;
import org.fuin.porelo.gate.review.ScannerTarget;
import org.junit.jupiter.api.Test;

class ScannerImportsTest {

    private static java.nio.channels.FileChannel alone;

    @org.junit.jupiter.api.BeforeAll
    static void waitForTheOtherClass() throws Exception {
        alone = ScannerImportRunTest.oneClassAtATime();
    }

    @org.junit.jupiter.api.AfterAll
    static void letTheOtherClassGoOn() throws Exception {
        alone.close();
    }

    @org.junit.jupiter.api.AfterEach
    void noWorkersScopeOutlivesItsImport() throws Exception {
        ScannerImportRunTest.noScopeLeft();
    }

    @org.junit.jupiter.api.BeforeEach
    void requiredFacilities() {
        ScannerImportRunTest.facilities();
    }

    @Test
    void publicationRevalidatesTheStagedPageBytes() throws Exception {
        Files.createDirectories(Path.of("target"));
        final Path root = Files.createTempDirectory(Path.of("target"), "scanner-staged-");
        final var journal = new ScannerImportJournal(root);
        final var target = target();
        final var checks = new java.util.concurrent.atomic.AtomicInteger();
        try (final var imports =
                new ScannerImports(
                        journal,
                        () ->
                                new ScannerImportRun(
                                        ScannerImportRunTest.java(PoreloCli.class.getName()),
                                        Duration.ofSeconds(15)),
                        ignored -> {
                            if (checks.incrementAndGet() == 2) {
                                Files.writeString(
                                        root.resolve(target.id()).resolve("page-0.sarif.json"),
                                        "{}");
                            }
                        })) {
            assertThatThrownBy(
                            () ->
                                    imports.importReport(
                                            target,
                                            new ByteArrayInputStream(
                                                    "{\"version\":\"2.1.0\",\"runs\":[{\"invocations\":[{\"executionSuccessful\":true}],\"results\":[]}]}"
                                                            .getBytes(StandardCharsets.UTF_8))))
                    .hasMessage("profile");
            assertThat(checks.get()).isEqualTo(2);
            assertThat(journal.state(target.id()).status())
                    .isEqualTo(ScannerImportState.Status.FAILED);
            assertThat(journal.pages(target.id())).isEmpty();
        }
    }

    @Test
    void aChangedPinCannotPublishACompleteWorkerResult() throws Exception {
        final var journal = journal();
        final var target = target();
        final var checks = new java.util.concurrent.atomic.AtomicInteger();
        try (final var imports =
                new ScannerImports(
                        journal,
                        () ->
                                new ScannerImportRun(
                                        ScannerImportRunTest.java(PoreloCli.class.getName()),
                                        Duration.ofSeconds(15)),
                        ignored -> {
                            if (checks.incrementAndGet() == 2) {
                                throw new java.io.IOException("pin changed");
                            }
                        })) {
            assertThatThrownBy(
                            () ->
                                    imports.importReport(
                                            target,
                                            new ByteArrayInputStream(
                                                    "{\"version\":\"2.1.0\",\"runs\":[{\"invocations\":[{\"executionSuccessful\":true}],\"results\":[]}]}"
                                                            .getBytes(StandardCharsets.UTF_8))))
                    .hasMessage("import-failed");
            assertThat(checks.get()).isEqualTo(2);
            assertThat(journal.state(target.id()).status())
                    .isEqualTo(ScannerImportState.Status.FAILED);
            assertThat(journal.pages(target.id())).isEmpty();
        }
    }

    @Test
    void importsAreSerializedOnCallerOwnedThreads() throws Exception {
        final var command = ScannerImportRunTest.java(ScannerBudgetChild.class.getName());
        command.add("sleep");
        final var worker = new ScannerImportRun(command, Duration.ofSeconds(15));
        final var journal = journal();
        final var first = target();
        final var pumping = new CountDownLatch(1);
        final var release = new CountDownLatch(1);
        final var checks = new java.util.concurrent.atomic.AtomicInteger();
        final var secondStarted = new CountDownLatch(1);
        final var secondRead = new java.util.concurrent.atomic.AtomicBoolean();
        final var source =
                new java.io.InputStream() {
                    @Override
                    public int read() throws java.io.IOException {
                        pumping.countDown();
                        try {
                            if (!release.await(20, TimeUnit.SECONDS)) {
                                throw new java.io.IOException("test deadline");
                            }
                        } catch (InterruptedException ex) {
                            Thread.currentThread().interrupt();
                            throw new java.io.IOException("interrupted");
                        }
                        return -1;
                    }

                    @Override
                    public void close() {
                        release.countDown();
                    }
                };
        try (final var imports =
                        new ScannerImports(
                                journal, () -> worker, ignored -> checks.incrementAndGet());
                final var executor = Executors.newFixedThreadPool(2)) {
            final var one =
                    executor.submit(
                            () ->
                                    assertThatThrownBy(() -> imports.importReport(first, source))
                                            .hasMessage("cancelled"));
            assertThat(pumping.await(10, TimeUnit.SECONDS)).isTrue();
            final var two =
                    executor.submit(
                            () -> {
                                secondStarted.countDown();
                                assertThatThrownBy(
                                                () ->
                                                        imports.importReport(
                                                                target(),
                                                                new ByteArrayInputStream(
                                                                        new byte[0]) {
                                                                    @Override
                                                                    public synchronized int read(
                                                                            byte[] b,
                                                                            int offset,
                                                                            int length) {
                                                                        secondRead.set(true);
                                                                        return -1;
                                                                    }
                                                                }))
                                        .hasMessage("cancelled");
                            });
            assertThat(secondStarted.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(checks.get()).isEqualTo(1);
            assertThat(secondRead.get()).isFalse();
            imports.close();
            one.get(10, TimeUnit.SECONDS);
            two.get(10, TimeUnit.SECONDS);
            assertThat(journal.state(first.id()).status())
                    .isEqualTo(ScannerImportState.Status.FAILED);
        }
    }

    @Test
    void reportCommandsAndEnvironmentsNeverReachAProcess() throws Exception {
        final var journal = journal();
        final var target = target();
        final Path directory =
                Files.createTempDirectory(Path.of("target"), "scanner-command-").toAbsolutePath();
        final Path marker = directory.resolve("command-canary");
        Files.writeString(marker, "positive control");
        assertThat(Files.exists(marker)).isTrue();
        Files.delete(marker);
        final String report =
                org.fuin.porelo.contracts.base.Json.write(
                        java.util.Map.of(
                                "version",
                                "2.1.0",
                                "runs",
                                java.util.List.of(
                                        java.util.Map.of(
                                                "invocations",
                                                java.util.List.of(
                                                        java.util.Map.of(
                                                                "executionSuccessful",
                                                                true,
                                                                "commandLine",
                                                                "/usr/bin/touch " + marker,
                                                                "environmentVariables",
                                                                java.util.Map.of(
                                                                        "SCANNER_CANARY",
                                                                        "discarded-environment"))),
                                                "results",
                                                java.util.List.of()))));
        try (final var imports =
                new ScannerImports(
                        journal,
                        () ->
                                new ScannerImportRun(
                                        ScannerImportRunTest.java(PoreloCli.class.getName()),
                                        Duration.ofSeconds(15)),
                        ignored -> {})) {
            assertThat(
                            imports.importReport(
                                            target,
                                            new ByteArrayInputStream(
                                                    report.getBytes(StandardCharsets.UTF_8)))
                                    .status())
                    .isEqualTo(ScannerImportState.Status.COMPLETE);
            assertThat(Files.exists(marker)).isFalse();
            assertThat(Files.readString(journal.pages(target.id()).get(0)))
                    .doesNotContain("command-canary", "discarded-environment");
        }
    }

    @Test
    void aRealHiddenEntryImportsAnExplicitEmptySuccessfulRun() throws Exception {
        final var journal = journal();
        final ScannerTarget target = target();
        final var worker =
                new ScannerImportRun(
                        ScannerImportRunTest.java(PoreloCli.class.getName()),
                        Duration.ofSeconds(15));
        try (final var imports = new ScannerImports(journal, () -> worker, ignored -> {})) {
            final var result =
                    imports.importReport(
                            target,
                            new ByteArrayInputStream(
                                    "{\"version\":\"2.1.0\",\"runs\":[{\"invocations\":[{\"executionSuccessful\":true}],\"results\":[]}]}"
                                            .getBytes(StandardCharsets.UTF_8)));
            assertThat(result.status()).isEqualTo(ScannerImportState.Status.COMPLETE);
            assertThat(journal.pages(target.id())).hasSize(1);
            assertThat(worker.exitCode()).isZero();
            assertThat(ProcessHandle.of(worker.pid()).map(ProcessHandle::isAlive).orElse(false))
                    .isFalse();
        }
    }

    @Test
    void closingCancelsTheRunningImportAndRecordsFailure() throws Exception {
        final var command = ScannerImportRunTest.java(ScannerBudgetChild.class.getName());
        command.add("sleep");
        final var worker = new ScannerImportRun(command, Duration.ofSeconds(15));
        final var journal = journal();
        final var target = target();
        final var pumping = new CountDownLatch(1);
        final var source =
                new ByteArrayInputStream(new byte[0]) {
                    @Override
                    public synchronized int read(byte[] bytes, int offset, int length) {
                        pumping.countDown();
                        return super.read(bytes, offset, length);
                    }
                };
        try (final var imports = new ScannerImports(journal, () -> worker, ignored -> {});
                final var executor = Executors.newSingleThreadExecutor()) {
            final var result =
                    executor.submit(
                            () ->
                                    assertThatThrownBy(() -> imports.importReport(target, source))
                                            .hasMessage("cancelled"));
            assertThat(pumping.await(10, TimeUnit.SECONDS)).isTrue();
            imports.close();
            result.get(10, TimeUnit.SECONDS);
            assertThat(journal.state(target.id()).status())
                    .isEqualTo(ScannerImportState.Status.FAILED);
            assertThat(journal.pages(target.id())).isEmpty();
            assertThat(ProcessHandle.of(worker.pid()).map(ProcessHandle::isAlive).orElse(false))
                    .isFalse();
        }
    }

    private static ScannerImportJournal journal() throws Exception {
        Files.createDirectories(Path.of("target"));
        return new ScannerImportJournal(
                Files.createTempDirectory(Path.of("target"), "scanner-imports-"));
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
