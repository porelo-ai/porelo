package org.fuin.porelo.host;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.fuin.porelo.wire.TestPrograms;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(10)
class HostProgramsTest {
    @TempDir Path directory;

    @Test
    void aChildThatRefusesBeforeReadingStdinKeepsItsExitStatus() throws Exception {
        assertThat(
                        runner().run(
                                        List.of("sh", "-c", "exec 0<&-; exit 65"),
                                        new byte[1024 * 1024],
                                        java.util.Map.of())
                                .exitCode())
                .as("an early refusal is not replaced by the writer's broken pipe")
                .isEqualTo(65);
    }

    @Test
    void aSuccessfulChildCannotSilentlyLoseItsInput() {
        assertThatThrownBy(
                        () ->
                                runner().run(
                                                List.of("sh", "-c", "exec 0<&-; exit 0"),
                                                new byte[1024 * 1024],
                                                java.util.Map.of()))
                .as("a successful command must have accepted the complete supplied input")
                .isInstanceOf(IOException.class);
    }

    @Test
    void privateCommandsKeepStderrOutOfTheirTokenAndUseExactlyTheirEnvironment() throws Exception {
        final var result =
                runner().run(
                                List.of("sh", "-c", "printf token; printf warning >&2"),
                                new byte[0],
                                java.util.Map.of("LC_ALL", "C"));
        assertThat(result.output())
                .as("a warning is never part of a minted token")
                .isEqualTo("token");
        assertThat(
                        runner().run(List.of("env"), new byte[0], java.util.Map.of("LC_ALL", "C"))
                                .output())
                .as("no inherited or additional variable reaches project commands")
                .isEqualTo("LC_ALL=C\n");
        assertThat(result.toString())
                .as("a process result's debug rendering hides credentials")
                .doesNotContain("token");
    }

    private HostPrograms runner() {
        return runner(Duration.ofSeconds(10), 65536);
    }

    @Test
    void streamingTransfersKeepBothTheirInputAndTheirSeparateError() throws Exception {
        final byte[] input =
                "bundle content exceeding capture limit"
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        final var output = new java.io.ByteArrayOutputStream();
        final var result =
                runner(Duration.ZERO, 8)
                        .transfer(
                                List.of("sh", "-c", "cat; printf warning >&2"),
                                new java.io.ByteArrayInputStream(input),
                                output,
                                HostPrograms.ENVIRONMENT);
        assertThat(output.toByteArray()).isEqualTo(input);
        assertThat(result).isEqualTo(new HostPrograms.Result(0, "", "warning"));
    }

    @Test
    void timeoutsKeepTheirFailureKindForPersonCommands() {
        assertThatThrownBy(() -> runner(Duration.ofMillis(100), 100).run(List.of("sleep", "30")))
                .isInstanceOfSatisfying(
                        IOException.class,
                        failure ->
                                assertThat(HostPrograms.failureKind(failure))
                                        .isEqualTo("TimeoutExpired"));
        assertThat(HostPrograms.failureKind(new IOException("unavailable"))).isEqualTo("OSError");
    }

    private HostPrograms runner(Duration timeout, int maximumBytes) {
        return new HostPrograms(timeout, maximumBytes, TestPrograms::find);
    }

    @Test
    void aCheckedHarmlessProgramRunsByNameOrAbsolutePath() throws Exception {
        assertThat(runner().run(List.of("true")))
                .as("distribution programs are found without the caller's PATH")
                .isEqualTo(new HostPrograms.Result(0, ""));
        assertThat(runner().run(List.of(TestPrograms.find("true").toString())).exitCode())
                .as("an absolute program path is checked too")
                .isZero();
    }

    @Test
    void aChildReceivesExactlyTheFixedEnvironment() throws Exception {
        final HostPrograms.Result result = runner().run(List.of("env"));
        assertThat(result.output().lines())
                .as("no caller variable reaches child programs")
                .containsExactlyInAnyOrder("PATH=/usr/sbin:/usr/bin:/sbin:/bin", "LANG=C.UTF-8");
    }

    @Test
    void aWarningOnStandardErrorIsNoPartOfTheAnswer() throws Exception {
        // getent through an NSS module may warn on stderr; the answer is stdout alone.
        assertThat(runner().run(List.of("sh", "-c", "echo answer; echo warning >&2")).output())
                .isEqualTo("answer\n");
    }

    @Test
    void argumentsArePassedLiterallyWithoutAShell() throws Exception {
        final String argument = "$(id); * 'quoted' $HOME";
        assertThat(runner().run(List.of("echo", argument)).output())
                .as("shell metacharacters cannot execute a second program")
                .isEqualTo(argument + "\n");
    }

    @Test
    void theChildDoesNotInheritTheCallersWorkingDirectory() throws Exception {
        assertThat(runner().run(List.of("pwd")).output())
                .as("a caller directory cannot supply relative configuration")
                .isEqualTo("/\n");
    }

    @Test
    void theChildCannotWaitForInputFromTheCaller() throws Exception {
        assertThat(runner().run(List.of("cat")).output())
                .as("stdin is closed instead of inherited")
                .isEmpty();
    }

    @Test
    void aNonzeroExitIsPreserved() throws Exception {
        assertThat(runner().run(List.of("false")).exitCode())
                .as("a failed program must not appear successful")
                .isEqualTo(1);
    }

    @Test
    void aLongRunningProgramIsStoppedAtItsTimeout() {
        // A dependency must not hold the privileged invocation open forever.
        assertThatThrownBy(() -> runner(Duration.ofMillis(100), 100).run(List.of("sleep", "30")))
                .as("the execution deadline bounds a child that prints nothing")
                .isInstanceOf(IOException.class)
                .hasMessageContaining("timeout");
    }

    @Test
    void excessiveOutputIsRefusedRatherThanTruncatedOrRetained() {
        // A noisy program must not exhaust memory or return a partial account record.
        assertThatThrownBy(() -> runner(Duration.ofSeconds(2), 100).run(List.of("yes")))
                .as("output limits apply while the child is still running")
                .isInstanceOf(IOException.class)
                .hasMessageContaining("limit");
    }

    @Test
    void outputExactlyAtTheLimitIsComplete() throws Exception {
        assertThat(runner(Duration.ofSeconds(2), 4).run(List.of("echo", "abc")).output())
                .as("the limit includes the newline and accepts complete output")
                .isEqualTo("abc\n");
    }

    @Test
    void aCallerOwnedExecutableIsRefused() throws Exception {
        // A path must not bypass root ownership checks.
        final Path file = Files.writeString(directory.resolve("program"), "untrusted");
        assertThatThrownBy(
                        () ->
                                new HostPrograms(org.fuin.porelo.wire.LimitFactors.DEFAULT)
                                        .run(List.of(file.toString())))
                .as("the runner checks absolute paths through SystemProgram")
                .isInstanceOf(IOException.class)
                .hasMessageContaining("Refusing");
    }

    @Test
    void aMissingProgramDoesNotFallBackToTheCallersPath() {
        // A missing tool must not run an attacker-supplied PATH substitute.
        assertThatThrownBy(
                        () ->
                                new HostPrograms(org.fuin.porelo.wire.LimitFactors.DEFAULT)
                                        .run(List.of("porelo-host-missing-test-tool")))
                .as("missing distribution tools fail closed")
                .isInstanceOf(IOException.class);
    }

    @Test
    void interruptionIsPreservedAndTheChildIsStopped() {
        // Cancellation must not leave the host program waiting on a child.
        try {
            Thread.currentThread().interrupt();
            assertThatThrownBy(() -> runner().run(List.of("sleep", "30")))
                    .as("interruption ends a running child")
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("interrupted");
            assertThat(Thread.currentThread().isInterrupted())
                    .as("the caller retains cancellation")
                    .isTrue();
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void aCapturedCredentialNeverAppearsInTheResultDescription() {
        assertThat(new HostPrograms.Result(0, "private-fixture-value").toString())
                .as(
                        "forge token generation must not introduce an automatically printable credential")
                .isEqualTo("Result[exitCode=0, output withheld]");
    }

    // Harm: git goes on with the push token of a porelo-host that was killed.
    @Test
    @Timeout(60)
    void aProgramWithATokenEndsWithItsKilledCaller() throws Exception {
        final List<String> namespace = TokenProgramCaller.processNamespace();
        final var unshare = new java.util.ArrayList<>(List.of("unshare"));
        unshare.addAll(namespace);
        unshare.addAll(List.of("--", "true"));
        final var made = runner().run(unshare);
        assumeTrue(
                made.exitCode() == 0,
                () ->
                        "NOT SHOWN HERE: that the helpers of a program with a token end with its"
                                + " killed caller, since this account may make no process"
                                + " namespace"
                                + made.words()
                                + "; run this test as root");

        final String time = time();
        final var command =
                new java.util.ArrayList<>(
                        List.of(
                                Path.of(System.getProperty("java.home"), "bin/java").toString(),
                                "-XX:-UsePerfData",
                                "-Djava.io.tmpdir=" + System.getProperty("java.io.tmpdir"),
                                "-cp",
                                System.getProperty(
                                        "surefire.test.class.path",
                                        System.getProperty("java.class.path")),
                                TokenProgramCaller.class.getName(),
                                time));
        command.addAll(namespace);
        final Path log = directory.resolve("caller.log");
        final Process caller =
                new ProcessBuilder(command)
                        .redirectErrorStream(true)
                        .redirectOutput(log.toFile())
                        .start();
        try {
            // The helper is a process of its own, whose command is its alone.
            while (sleeping(time).stream().noneMatch(each -> command(each).endsWith("p " + time))) {
                assertThat(caller.isAlive()).as(Files.readString(log)).isTrue();
                Thread.sleep(20);
            }
            caller.destroyForcibly().waitFor();

            assertThat(left(time)).as("the shell and its helper end with their caller").isEmpty();
        } finally {
            caller.destroyForcibly();
            sleeping(time).forEach(ProcessHandle::destroyForcibly);
        }
    }

    /** What still runs 5 seconds later, or nothing as soon as nothing does. */
    private static List<String> left(String time) throws InterruptedException {
        final long until = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (true) {
            final List<String> left =
                    sleeping(time).stream().map(HostProgramsTest::command).toList();
            if (left.isEmpty() || System.nanoTime() >= until) {
                return left;
            }
            Thread.sleep(20);
        }
    }

    private static String command(ProcessHandle process) {
        return process.info().commandLine().orElse("");
    }

    /** A time to sleep that names this test's processes alone. */
    private static String time() {
        return "300." + System.nanoTime();
    }

    private static List<ProcessHandle> sleeping(String time) {
        return ProcessHandle.allProcesses()
                .filter(process -> !process.equals(ProcessHandle.current()))
                .filter(process -> command(process).contains("sleep " + time))
                .toList();
    }

    // Harm: a push reads as done, or its refusal is lost, because it runs bound to its caller.
    @Test
    void aProgramWithATokenKeepsItsInputItsAnswersAndItsExitCode() throws Exception {
        final var result =
                TokenProgramCaller.run(
                        List.of(),
                        Duration.ofSeconds(10),
                        "input".getBytes(java.nio.charset.StandardCharsets.UTF_8),
                        "sh",
                        "-c",
                        "cat; printf \"$1\" >&2; exit 65",
                        "sh",
                        "refused $HOME");

        assertThat(result).isEqualTo(new HostPrograms.Result(65, "input", "refused $HOME"));
        assertThat(
                        TokenProgramCaller.run(
                                        List.of(),
                                        Duration.ofSeconds(10),
                                        new byte[0],
                                        "sh",
                                        "-c",
                                        "kill $$")
                                .exitCode())
                .as("a program ended by a signal reads as one")
                .isEqualTo(143);
    }

    // Harm: a push goes on with its token after its time limit.
    @Test
    void aProgramWithATokenLeavesNothingAtItsTimeLimit() throws Exception {
        final String time = time();
        try {
            assertThatThrownBy(
                            () ->
                                    TokenProgramCaller.run(
                                            List.of(),
                                            Duration.ofSeconds(1),
                                            new byte[0],
                                            "sh",
                                            "-c",
                                            "sleep " + time + " & wait"))
                    .hasMessageContaining("timeout");

            assertThat(left(time)).isEmpty();
        } finally {
            sleeping(time).forEach(ProcessHandle::destroyForcibly);
        }
    }

    // Harm: a caller killed before the kernel's signal was set leaves the program running.
    @Test
    void aProgramWithATokenDoesNotStartOnceItsCallerIsGone() throws Exception {
        final var command = new java.util.ArrayList<>(List.of("sh", "-c", "\"$@\"; exit $?", "sh"));
        // Its parent is that shell, as it is another process once the caller died.
        command.addAll(
                TokenProgramCaller.bound(List.of())
                        .command(List.of("echo", "ran"), TokenProgramCaller.ENVIRONMENT));

        assertThat(runner().run(command, new byte[0], TokenProgramCaller.ENVIRONMENT))
                .isEqualTo(new HostPrograms.Result(125, ""));
    }

    // Harm: a token on a command line is readable to every account of the host.
    @Test
    void onlyAProgramWithATokenIsBoundAndItsTokenStaysInItsEnvironment() throws Exception {
        final var bound = TokenProgramCaller.bound(List.of());

        assertThat(bound.command(List.of("echo"), TokenProgramCaller.ENVIRONMENT))
                .hasSizeGreaterThan(1)
                .noneMatch(
                        argument ->
                                argument.contains(
                                        TokenProgramCaller.ENVIRONMENT.get("GIT_CONFIG_VALUE_0")));
        assertThat(bound.command(List.of("echo"), HostPrograms.ENVIRONMENT))
                .containsExactly("echo");
    }

    // Harm: the host's own calls run a program with a token unbound.
    @Test
    void theHostsRuntimeRunsNoProgramWithATokenInItsOwnNamespace() throws Exception {
        final var runtime =
                new ProjectRuntime(
                        new ProjectFiles(directory, 0), org.fuin.porelo.wire.LimitFactors.DEFAULT);
        final List<String> argv = List.of("/usr/bin/readlink", "/proc/self/ns/pid");
        final String own = Files.readSymbolicLink(Path.of("/proc/self/ns/pid")) + "\n";

        assertThat(
                        runtime.run(
                                        argv,
                                        new byte[0],
                                        HostPrograms.ENVIRONMENT,
                                        Duration.ofSeconds(10))
                                .output())
                .isEqualTo(own);
        // A plain account gets no answer at all, since only root may make the namespace so.
        assertThat(
                        runtime.run(
                                        argv,
                                        new byte[0],
                                        TokenProgramCaller.ENVIRONMENT,
                                        Duration.ofSeconds(10))
                                .output())
                .isNotEqualTo(own);
    }

    @Test
    void aCommandWithoutADeadlineCanFinishNormally() throws Exception {
        assertThat(runner(Duration.ZERO, 65536).run(List.of("sh", "-c", "sleep 0.1; printf done")))
                .isEqualTo(new HostPrograms.Result(0, "done"));
    }
}
