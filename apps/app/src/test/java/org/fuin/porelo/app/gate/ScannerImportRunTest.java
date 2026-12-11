package org.fuin.porelo.app.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.app.PoreloCli;
import org.fuin.porelo.app.ScannerBudgetChild;
import org.fuin.porelo.build.api.review.ScannerBounds;
import org.fuin.porelo.gate.review.Scanner;
import org.fuin.porelo.gate.review.ScannerImportJournal;
import org.fuin.porelo.gate.review.ScannerImportState;
import org.fuin.porelo.gate.review.ScannerRefused;
import org.fuin.porelo.gate.review.ScannerTarget;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

class ScannerImportRunTest {

    @Test
    void aScannerCannotGainPrivilegesBeforeItsLimitsAreApplied() throws IOException {
        assertThat(ScannerImportRun.limited(List.of("echo", "marker")))
                .containsExactly(
                        org.fuin.porelo.wire.SystemProgram.find("setpriv").toString(),
                        "--no-new-privs",
                        "--",
                        "/usr/bin/prlimit",
                        "--cpu=5:5",
                        "--core=0:0",
                        "--",
                        "echo",
                        "marker");
    }

    @Test
    void theScannerChildHasTheKernelFlag() throws Exception {
        assertThat(ScannerImportRun.limited(List.of("cat", "/proc/self/status")))
                .contains("--no-new-privs");
        final Process child =
                new ProcessBuilder(ScannerImportRun.limited(List.of("cat", "/proc/self/status")))
                        .redirectErrorStream(true)
                        .start();
        try {
            assertThat(child.waitFor(10, TimeUnit.SECONDS)).isTrue();
            assertThat(new String(child.getInputStream().readAllBytes(), StandardCharsets.UTF_8))
                    .containsPattern("(?m)^NoNewPrivs:\\s+1$");
            assertThat(child.exitValue()).isZero();
        } finally {
            assertThat(child.destroyForcibly().waitFor(10, TimeUnit.SECONDS))
                    .as("child cleaned up")
                    .isTrue();
        }
    }

    @Test
    void theScannerChildCannotUseSudo() throws Exception {
        assumeTrue(Files.isExecutable(Path.of("/usr/bin/sudo")), "sudo is not installed");
        assumeTrue(
                !"root".equals(System.getProperty("user.name")),
                "sudo refusal requires an unprivileged user");
        final ProcessBuilder builder =
                new ProcessBuilder(
                        ScannerImportRun.limited(List.of("/usr/bin/sudo", "-n", "true")));
        assertThat(builder.command()).contains("--no-new-privs");
        builder.environment().put("LC_ALL", "C");
        final Process child = builder.redirectErrorStream(true).start();
        try {
            assertThat(child.waitFor(10, TimeUnit.SECONDS)).isTrue();
            assertThat(new String(child.getInputStream().readAllBytes(), StandardCharsets.UTF_8))
                    .contains("sudo:", "no new privileges");
            assertThat(child.exitValue()).isNotZero();
        } finally {
            assertThat(child.destroyForcibly().waitFor(10, TimeUnit.SECONDS))
                    .as("child cleaned up")
                    .isTrue();
        }
    }

    private static final String RUN =
            "{\"invocations\":[{\"executionSuccessful\":true}],\"results\":[]}";
    private static final String PASS = "{\"kind\":\"pass\",\"suppressions\":[{}]}";
    private static final String FINDING =
            "{\"ruleId\":\"rule\",\"message\":{\"text\":\"diagnostic\"},\"locations\":[{\"physicalLocation\":{\"artifactLocation\":{\"uri\":\"src/A.java\"},\"region\":{\"startLine\":1,\"endLine\":1}}}]}";

    @Test
    void exactlySixteenMiBThroughTheHiddenEntryIsCompleteAndPublished() throws Exception {
        final String document = document(RUN);
        succeeds(document + " ".repeat(ScannerBounds.INPUT_BYTES - document.length()), 1);
    }

    @Test
    void exactlySixteenRunsThroughTheHiddenEntryAreCompleteAndPublished() throws Exception {
        succeeds(
                document(String.join(",", java.util.Collections.nCopies(ScannerBounds.RUNS, RUN))),
                ScannerBounds.RUNS);
    }

    @Test
    void exactlyTenThousandResultsThroughTheHiddenEntryAreCompleteAndPublished() throws Exception {
        succeeds(
                document(
                        run(
                                String.join(
                                        ",",
                                        java.util.Collections.nCopies(
                                                ScannerBounds.RESULTS, FINDING)))),
                (ScannerBounds.RESULTS + ScannerBounds.PAGE_RESULTS - 1)
                        / ScannerBounds.PAGE_RESULTS);
    }

    @Test
    void anExcessInputByteEndsTheWorkerAndFailsTheImport() throws Exception {
        final String document = document(RUN);
        fails(
                real(),
                document + " ".repeat(ScannerBounds.INPUT_BYTES - document.length() + 1),
                "input-bytes");
    }

    @Test
    void aSeventeenthRunEndsTheWorkerAndFailsTheImport() throws Exception {
        fails(
                real(),
                document(
                        String.join(
                                ",", java.util.Collections.nCopies(ScannerBounds.RUNS + 1, RUN))),
                "runs");
    }

    @Test
    void aTenThousandAndFirstResultEndsTheWorkerAndFailsTheImport() throws Exception {
        final String first = run(String.join(",", java.util.Collections.nCopies(5000, PASS)));
        final String second = run(String.join(",", java.util.Collections.nCopies(5001, PASS)));
        fails(real(), document(first + "," + second), "results");
    }

    @Test
    void aReportWhoseSourceFailsAfterAWholeDocumentFailsTheImport() throws Exception {
        // What arrived is a complete, valid report: only the failed read says it was cut.
        final byte[] whole = document(RUN).getBytes(StandardCharsets.UTF_8);
        final InputStream cut =
                new InputStream() {
                    private int next;

                    @Override
                    public int read() throws IOException {
                        if (next < whole.length) {
                            return whole[next++] & 0xff;
                        }
                        throw new IOException("source failed");
                    }
                };
        fails(real(), cut, "input");
    }

    @Test
    void anUncheckedFailureOfTheSourceAfterAWholeDocumentFailsTheImport() throws Exception {
        // The whole valid report reaches the pipe; only the unchecked failure after it says it was
        // cut, and the worker must not see a clean end of input.
        final byte[] whole = document(RUN).getBytes(StandardCharsets.UTF_8);
        final InputStream cut =
                new InputStream() {
                    private int next;

                    @Override
                    public int read() {
                        final byte[] one = new byte[1];
                        return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
                    }

                    @Override
                    public int read(byte[] buffer, int offset, int length) {
                        if (next >= whole.length) {
                            throw new java.io.UncheckedIOException(
                                    new IOException("source failed"));
                        }
                        final int count = Math.min(length, whole.length - next);
                        System.arraycopy(whole, next, buffer, offset, count);
                        next += count;
                        return count;
                    }
                };
        fails(real(), cut, "input");
    }

    @Test
    void anOutOfOrderPageFailsTheImportAsASequenceFault() throws Exception {
        fails(fixture("reordered", Duration.ofSeconds(15)), "", "sequence");
    }

    @Test
    void theWorkerStartsWithNoPoreloOrTokenVariableOfTheCaller() {
        final var environment = ScannerImportRun.builder(List.of("/usr/bin/true")).environment();
        final var passed = new java.util.HashSet<>(org.fuin.porelo.wire.ChosenEnvironment.PASSED);
        passed.add("LANG");
        assertThat(environment.keySet())
                .as("only the chosen variables, whatever the caller's process holds")
                .isSubsetOf(passed)
                .noneMatch(name -> name.startsWith("PORELO_") || name.endsWith("_TOKEN"));
    }

    @Test
    @Tag("slow")
    void fiveCpuSecondsEndTheWorkerAndFailTheImport() throws Exception {
        facilities();
        final var worker = fixture("cpu", Duration.ofSeconds(45));
        inspectedFailure(
                worker,
                pid -> {
                    assertThat(ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false))
                            .isTrue();
                    assertThat(kernel(Path.of("/proc", Long.toString(pid), "limits")))
                            .containsPattern("(?m)^Max cpu time\\s+5\\s+5\\s+seconds\\s*$");
                });
        assertThat(worker.receivedPages()).isEqualTo(1);
        assertThat(worker.exitCode())
                .as(
                        "SIGXCPU or SIGKILL from the installed CPU limit; not the 45-second wall"
                                + " deadline")
                .isIn(152, 137);
    }

    @Test
    @Tag("slow")
    @Tag("memory-limit")
    void excessResidentMemoryEndsTheWorkerAndFailsTheImport() throws Exception {
        facilities();
        final var worker = fixture("memory", Duration.ofSeconds(45));
        inspectedFailure(
                worker,
                pid -> {
                    final String membership =
                            kernel(Path.of("/proc", Long.toString(pid), "cgroup")).strip();
                    assertThat(membership).startsWith("0::/");
                    final Path group =
                            Path.of("/sys/fs/cgroup").resolve(membership.substring(4)).normalize();
                    assertThat(kernel(group.resolve("memory.max")).strip()).isEqualTo("268435456");
                    assertThat(kernel(group.resolve("memory.swap.max")).strip()).isEqualTo("0");
                });
        assertThat(worker.receivedPages()).isEqualTo(1);
        assertThat(worker.exitCode())
                .as(
                        "SIGKILL with the verified memory cap; a Java OutOfMemoryError exit does"
                                + " not qualify")
                .isEqualTo(137);
        // No memory.events counter is observed, so this test makes no oom_kill-counter claim.
    }

    @Test
    void elapsedTimeEndsASleepingWorkerAndFailsTheImport() throws Exception {
        fails(fixture("sleep", Duration.ofSeconds(2)), "", "timeout");
    }

    @Test
    void aFailedWorkerCannotPublishItsEarlierCompletePage() throws Exception {
        fails(fixture("fail", Duration.ofSeconds(15)), "", "worker-failed");
    }

    @Test
    void aMissingOrRepeatedOutputPageFailsTheWholeImport() throws Exception {
        fails(fixture("duplicate", Duration.ofSeconds(15)), "", "sequence");
        fails(fixture("missing", Duration.ofSeconds(15)), "", "sequence");
    }

    @Test
    void malformedOutputEndsTheWorkerAndFailsTheImport() throws Exception {
        fails(fixture("malformed", Duration.ofSeconds(15)), "", "profile");
    }

    @Test
    void oversizedOutputEndsTheWorkerAndFailsTheImport() throws Exception {
        fails(fixture("oversized", Duration.ofSeconds(15)), "", "output");
    }

    @Test
    void aWorkerRequiresAnExplicitResolvedLocalExecutable() throws Exception {
        assertThatThrownBy(() -> ScannerImportRun.resolvedBinary("porelo"))
                .isInstanceOf(IOException.class);
        Files.createDirectories(Path.of("target"));
        final Path directory = Files.createTempDirectory(Path.of("target"), "scanner-executable-");
        final Path executable = directory.resolve("porelo");
        Files.write(executable, new byte[] {1});
        Files.setPosixFilePermissions(
                executable, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        assertThat(ScannerImportRun.resolvedBinary(executable.toString()))
                .isEqualTo(executable.toRealPath());
        Files.setPosixFilePermissions(
                executable, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
        assertThatThrownBy(() -> ScannerImportRun.resolvedBinary(executable.toString()))
                .isInstanceOf(IOException.class);
    }

    private static void succeeds(String report, int expectedPages) throws Exception {
        facilities();
        final var worker = real();
        final var journal = journal();
        final var target = target();
        try (final var imports = new ScannerImports(journal, () -> worker, ignored -> {})) {
            final var result =
                    imports.importReport(
                            target,
                            new ByteArrayInputStream(report.getBytes(StandardCharsets.UTF_8)));
            assertThat(result.status()).isEqualTo(ScannerImportState.Status.COMPLETE);
            assertThat(journal.pages(target.id())).hasSize(expectedPages);
            assertThat(worker.receivedPages()).isEqualTo(expectedPages);
            assertThat(worker.exitCode()).isZero();
            assertDead(worker);
        }
    }

    private static void fails(ScannerImportRun worker, String report, String reason)
            throws Exception {
        fails(worker, new ByteArrayInputStream(report.getBytes(StandardCharsets.UTF_8)), reason);
    }

    private static void fails(ScannerImportRun worker, InputStream report, String reason)
            throws Exception {
        facilities();
        final var journal = journal();
        final var target = target();
        try (final var imports = new ScannerImports(journal, () -> worker, ignored -> {})) {
            assertThatThrownBy(() -> imports.importReport(target, report))
                    .isInstanceOf(ScannerRefused.class)
                    .hasMessage(reason);
            assertDead(worker);
            assertThat(journal.state(target.id()).status())
                    .isEqualTo(ScannerImportState.Status.FAILED);
            assertThat(journal.state(target.id()).reason()).isEqualTo(reason);
            assertThat(journal.pages(target.id())).isEmpty();
        }
    }

    @FunctionalInterface
    private interface Inspect {
        void running(long pid) throws Exception;
    }

    private static void inspectedFailure(ScannerImportRun worker, Inspect inspect)
            throws Exception {
        final var release = new CountDownLatch(1);
        final InputStream source =
                new InputStream() {
                    @Override
                    public int read() throws IOException {
                        try {
                            if (!release.await(30, TimeUnit.SECONDS)) {
                                throw new IOException("inspection deadline");
                            }
                        } catch (InterruptedException ex) {
                            Thread.currentThread().interrupt();
                            throw new IOException("inspection interrupted");
                        }
                        return -1;
                    }

                    @Override
                    public void close() {
                        release.countDown();
                    }
                };
        try (final var executor = Executors.newSingleThreadExecutor()) {
            final var outcome =
                    executor.submit(
                            () -> {
                                fails(worker, source, "worker-failed");
                                return null;
                            });
            long actualPid = -1;
            try {
                final long launcher = worker.firstPage().get(10, TimeUnit.SECONDS);
                actualPid = helperPid(launcher);
                inspect.running(actualPid);
            } finally {
                release.countDown();
            }
            outcome.get(55, TimeUnit.SECONDS);
            assertThat(ProcessHandle.of(actualPid).map(ProcessHandle::isAlive).orElse(false))
                    .isFalse();
        }
    }

    private static long helperPid(long launcher) throws Exception {
        final var parent = ProcessHandle.of(launcher).orElseThrow();
        final List<ProcessHandle> candidates = new ArrayList<>();
        candidates.add(parent);
        candidates.addAll(parent.descendants().toList());
        final Path java = Path.of(System.getProperty("java.home"), "bin", "java");
        final List<ProcessHandle> helpers = new ArrayList<>();
        for (final ProcessHandle candidate : candidates) {
            final var command = candidate.info().command();
            if (command.isPresent() && Files.isSameFile(java, Path.of(command.get()))) {
                helpers.add(candidate);
            }
        }
        assertThat(helpers)
                .as("the gated Java helper, distinct from a systemd-run launcher")
                .hasSize(1);
        return helpers.getFirst().pid();
    }

    private static void assertDead(ScannerImportRun worker) {
        assertThat(worker.pid()).as("a real child started under the required scope").isPositive();
        assertThat(ProcessHandle.of(worker.pid()).map(ProcessHandle::isAlive).orElse(false))
                .isFalse();
    }

    private static String kernel(Path path) throws IOException {
        try (final var input = Files.newInputStream(path)) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static ScannerImportJournal journal() throws Exception {
        Files.createDirectories(Path.of("target"));
        return new ScannerImportJournal(
                Files.createTempDirectory(Path.of("target"), "scanner-run-"));
    }

    private static ScannerTarget target() {
        return new ScannerTarget(
                new Scanner("test-scanner"),
                UUID.randomUUID().toString(),
                "urn:porelo:repository:project:repository",
                "a".repeat(40),
                Path.of("/verified/repository"));
    }

    private static String document(String runs) {
        return "{\"version\":\"2.1.0\",\"runs\":[" + runs + "]}";
    }

    private static String run(String results) {
        return "{\"invocations\":[{\"executionSuccessful\":true}],\"results\":[" + results + "]}";
    }

    private static ScannerImportRun real() {
        return new ScannerImportRun(java(PoreloCli.class.getName()), Duration.ofSeconds(15));
    }

    private static ScannerImportRun fixture(String mode, Duration wall) {
        final List<String> command = java(ScannerBudgetChild.class.getName());
        command.add(mode);
        return new ScannerImportRun(command, wall);
    }

    static List<String> java(String main) {
        return new ArrayList<>(
                List.of(
                        Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                        "-XX:-UsePerfData",
                        "-D" + org.fuin.porelo.core.config.RealAccount.REFUSED + "=true",
                        "--enable-native-access=ALL-UNNAMED",
                        "-XX:+UseSerialGC",
                        "-Xms16m",
                        "-Xmx64m",
                        "-XX:MaxMetaspaceSize=96m",
                        "-XX:ReservedCodeCacheSize=32m",
                        "-Djava.io.tmpdir="
                                + Path.of("../../target/tmp").toAbsolutePath().normalize(),
                        "-cp",
                        System.getProperty("java.class.path"),
                        main));
    }

    /**
     * No worker's scope outlives its import: a worker killed before systemd moved it into its new
     * scope would leave that scope empty and active, one per import, until the user manager ends.
     */
    @org.junit.jupiter.api.AfterEach
    void noWorkersScopeOutlivesItsImport() throws Exception {
        noScopeLeft();
    }

    static void noScopeLeft() throws Exception {
        final String runtime = System.getenv("XDG_RUNTIME_DIR");
        if (runtime == null || !Files.exists(Path.of(runtime, "systemd", "private"))) {
            return;
        }
        List<String> left = List.of();
        for (int i = 0; i < 50; i++) {
            final Process list =
                    new ProcessBuilder(
                                    "/usr/bin/systemctl",
                                    "--user",
                                    "list-units",
                                    "--type=scope",
                                    "--all",
                                    "--no-legend",
                                    "--plain")
                            .redirectErrorStream(true)
                            .start();
            final String units =
                    new String(list.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            list.waitFor(10, TimeUnit.SECONDS);
            left =
                    units.lines()
                            .filter(line -> line.contains("porelo scanner import"))
                            .filter(line -> !line.contains(" inactive "))
                            .toList();
            if (left.isEmpty()) {
                return;
            }
            Thread.sleep(100);
        }
        assertThat(left).as("scanner import scopes still loaded").isEmpty();
    }

    static void facilities() {
        assumeTrue(Files.isExecutable(Path.of("/usr/bin/prlimit")), "no prlimit");
        final String runtime = System.getenv("XDG_RUNTIME_DIR");
        assumeTrue(
                runtime != null && Files.exists(Path.of(runtime, "systemd", "private")),
                "no user manager");
    }
}
