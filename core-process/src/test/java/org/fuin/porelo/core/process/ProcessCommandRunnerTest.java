package org.fuin.porelo.core.process;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

/** Tests for {@link ProcessCommandRunner}. */
class ProcessCommandRunnerTest {
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"exit", "timeout", "interrupt"})
    @org.junit.jupiter.api.Timeout(15)
    void waitsForTheInputWriterOnEveryReturnPath(String path) throws Exception {
        final var writing = new java.util.concurrent.CountDownLatch(1);
        final var waited = new java.util.concurrent.CountDownLatch(1);
        final var release = new java.util.concurrent.CountDownLatch(1);
        final var returned = new java.util.concurrent.CountDownLatch(1);
        final var interrupted = new java.util.concurrent.atomic.AtomicBoolean();
        final Process child =
                new Process() {
                    public java.io.OutputStream getOutputStream() {
                        return new java.io.OutputStream() {
                            public void write(int value) {
                                throw new AssertionError("binary write expected");
                            }

                            @Override
                            public void write(byte[] value) throws java.io.IOException {
                                writing.countDown();
                                try {
                                    release.await();
                                } catch (InterruptedException ex) {
                                    throw new java.io.IOException(ex);
                                }
                            }
                        };
                    }

                    public java.io.InputStream getInputStream() {
                        return java.io.InputStream.nullInputStream();
                    }

                    public java.io.InputStream getErrorStream() {
                        return java.io.InputStream.nullInputStream();
                    }

                    public int waitFor() {
                        return 0;
                    }

                    @Override
                    public boolean waitFor(long timeout, java.util.concurrent.TimeUnit unit)
                            throws InterruptedException {
                        writing.await();
                        waited.countDown();
                        if (path.equals("interrupt")) {
                            throw new InterruptedException("interrupted child wait");
                        }
                        return !path.equals("timeout");
                    }

                    public int exitValue() {
                        return 0;
                    }

                    public void destroy() {}

                    @Override
                    public Process destroyForcibly() {
                        return this;
                    }

                    @Override
                    public java.util.stream.Stream<ProcessHandle> descendants() {
                        return java.util.stream.Stream.empty();
                    }
                };
        final var runner =
                new ProcessCommandRunner(Duration.ofMillis(1)) {
                    @Override
                    protected Process start(ProcessBuilder builder) {
                        return child;
                    }
                };
        final var failure = new java.util.concurrent.atomic.AtomicReference<Throwable>();
        final Thread caller =
                Thread.ofPlatform()
                        .start(
                                () -> {
                                    try {
                                        runner.run(
                                                Command.of("unused").withBinaryInput(new byte[32]));
                                    } catch (Throwable ex) {
                                        failure.set(ex);
                                    } finally {
                                        interrupted.set(Thread.currentThread().isInterrupted());
                                        returned.countDown();
                                    }
                                });
        try {
            assertThat(waited.await(5, java.util.concurrent.TimeUnit.SECONDS))
                    .as("the child has ended while its writer still owns the input")
                    .isTrue();
            assertThat(
                            returned.await(
                                    path.equals("exit") ? 2500 : 200,
                                    java.util.concurrent.TimeUnit.MILLISECONDS))
                    .as("%s cannot return while the caller's input is still being written", path)
                    .isFalse();
        } finally {
            release.countDown();
            caller.join();
        }
        if (path.equals("exit")) {
            assertThat(failure.get()).as("normal exit still succeeds").isNull();
        } else {
            assertThat(failure.get())
                    .as("timeout and interruption are reported")
                    .isInstanceOf(CommandException.class);
        }
        assertThat(interrupted.get())
                .as("interruption survives the uninterruptible cleanup")
                .isEqualTo(path.equals("interrupt"));
    }

    /** Git's shell counts its processes by itself there, and says Windows' number beside. */
    private static final boolean WINDOWS =
            org.fuin.porelo.wire.HostSystem.current() == org.fuin.porelo.wire.HostSystem.WINDOWS;

    private final CommandRunner runner = new ProcessCommandRunner(Duration.ofSeconds(20));

    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = "it has no env, and adds variables itself")
    void aChosenEnvironmentIsAllTheProgramIsGiven() {
        // A root helper refuses any variable it does not know, so nothing of this process may pass.
        final CommandResult shown =
                runner.run(
                        Command.of("/usr/bin/env")
                                .withChosenEnvironment(
                                        java.util.Map.of("PATH", "/usr/bin:/bin", "LC_ALL", "C")));

        assertThat(shown.standardOutput().lines().sorted().toList())
                .containsExactly("LC_ALL=C", "PATH=/usr/bin:/bin");
    }

    @Test
    void capturesStandardOutput() {

        final CommandResult result = runner.run(Command.of("echo", "hello"));

        assertThat(result.successful()).isTrue();
        assertThat(result.trimmedOutput()).isEqualTo("hello");
    }

    @Test
    void capturesStandardErrorAndTheExitCode() {

        final CommandResult result = runner.run(Command.of("sh", "-c", "echo boom >&2; exit 3"));

        assertThat(result.exitCode()).isEqualTo(3);
        assertThat(result.standardError()).contains("boom");
        assertThat(result.successful()).isFalse();
    }

    @Test
    void writesBinaryInputWithoutEncodingItAsText() {
        final Command command =
                Command.of("od", "-An", "-t", "u1")
                        .withBinaryInput(new byte[] {0, 10, 13, (byte) 255});
        final CommandResult result = runner.run(command);
        assertThat(result.standardOutput().trim().split("\\s+"))
                .as("stdin keeps every byte, including NUL and invalid UTF-8")
                .containsExactly("0", "10", "13", "255");
        assertThat(command.toString()).as("diagnostics never expose input").doesNotContain("255");
    }

    @Test
    void writesStandardInput() {

        final CommandResult result = runner.run(Command.of("cat").withInput("piped"));

        assertThat(result.trimmedOutput()).isEqualTo("piped");
    }

    @Test
    void doesNotDeadlockOnOutputLargerThanAPipeBuffer() {

        // A pipe buffer is 64 KiB. Without a reader draining it, this hangs instead of failing,
        // which is why the drain exists at all.
        final CommandResult result =
                runner.run(Command.of("sh", "-c", "yes abcdefgh | head -c 500000"));

        assertThat(result.standardOutput()).hasSize(500000);
    }

    @Test
    void reportsTheProgramsOwnErrorOutputWhenFailing() {

        assertThatThrownBy(
                        () ->
                                runner.runOrFail(
                                        Command.of(
                                                "sh", "-c", "echo 'no such image' >&2; exit 125")))
                .isInstanceOf(CommandException.class)
                .hasMessageContaining("exit code 125")
                .hasMessageContaining("no such image");
    }

    @Test
    void reportsAProgramThatCannotBeStarted() {

        assertThatThrownBy(() -> runner.run(Command.of("porelo-no-such-program")))
                .isInstanceOf(CommandException.class)
                .hasMessageContaining("Cannot run");
    }

    @Test
    void killsAProgramThatOutlivesItsTimeout() {

        final CommandRunner impatient = new ProcessCommandRunner(Duration.ofMillis(200));

        assertThatThrownBy(() -> impatient.run(Command.of("sleep", "30")))
                .isInstanceOf(CommandException.class)
                .hasMessageContaining("Timed out");
    }

    @Test
    void aCommandsOwnShorterLimitEndsItAndSaysItWasTheLimit() {

        final java.time.Instant started = java.time.Instant.now();

        assertThatThrownBy(
                        () ->
                                runner.run(
                                        Command.of("sleep", "30")
                                                .withTimeout(Duration.ofMillis(300))))
                .isInstanceOfSatisfying(
                        CommandException.class,
                        ex ->
                                assertThat(ex.timedOut())
                                        .as(
                                                "a caller tells the limit from a failure without the text")
                                        .isTrue())
                .hasMessageContaining("Timed out after");
        assertThat(Duration.between(started, java.time.Instant.now()))
                .as("ended within the command's own limit, not the runner's twenty seconds")
                .isLessThan(Duration.ofSeconds(10));
    }

    @Test
    void aCommandWithALimitInPlaceOfTheRunnersMayOutliveTheRunners() {

        final CommandRunner impatient = new ProcessCommandRunner(Duration.ofMillis(200));

        assertThat(
                        impatient
                                .run(
                                        Command.of("sleep", "1")
                                                .withLimitInstead(Duration.ofSeconds(20)))
                                .successful())
                .as("its own limit holds alone")
                .isTrue();
    }

    @Test
    void theRunnersOwnLimitStillHoldsForACommandWithALongerOne() {

        final CommandRunner impatient = new ProcessCommandRunner(Duration.ofMillis(200));

        assertThatThrownBy(
                        () ->
                                impatient.run(
                                        Command.of("sleep", "30").withTimeout(Duration.ofHours(1))))
                .isInstanceOfSatisfying(
                        CommandException.class,
                        ex ->
                                assertThat(ex.limit())
                                        .as("the limit that ended it, which a message names")
                                        .isEqualTo(Duration.ofMillis(200)));
    }

    @Test
    void aProgramEndedAtItsLimitIsGoneAfterwards(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {

        final java.nio.file.Path pid = dir.resolve("pid");

        assertThatThrownBy(
                        () ->
                                runner.run(
                                        (WINDOWS
                                                        ? namingItselfOnWindows(pid)
                                                        : Command.of(
                                                                "sh",
                                                                "-c",
                                                                "echo $$ > \"$1\"; exec sleep 30",
                                                                "sh",
                                                                pid.toString()))
                                                .withTimeout(
                                                        Duration.ofMillis(WINDOWS ? 12_000 : 500))))
                .isInstanceOfSatisfying(
                        CommandException.class, ex -> assertThat(ex.timedOut()).isTrue());
        final long ended = Long.parseLong(java.nio.file.Files.readString(pid).strip());
        // Said to have timed out is not enough: a push left running would still reach the forge.
        final java.time.Instant until = java.time.Instant.now().plusSeconds(5);
        while (ProcessHandle.of(ended).map(ProcessHandle::isAlive).orElse(false)
                && java.time.Instant.now().isBefore(until)) {
            Thread.onSpinWait();
        }
        assertThat(ProcessHandle.of(ended).map(ProcessHandle::isAlive).orElse(false)).isFalse();
    }

    /**
     * A program of Windows that writes its own process id: a shell of git's counts processes for
     * itself, so the number it names is nobody's to Windows, or somebody else's.
     */
    private static Command namingItselfOnWindows(final java.nio.file.Path pid) {
        return Command.of(
                "powershell",
                "-NoProfile",
                "-Command",
                "[IO.File]::WriteAllText('"
                        + pid.toString().replace("'", "''")
                        + "', $PID); Start-Sleep -Seconds 30");
    }

    @Test
    @org.junit.jupiter.api.Timeout(20)
    void aRunWhoseThreadIsInterruptedEndsItsProgramAndItsChildrenAsACancellation(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {

        // A review whose caller went went on reading git to its end, and said so as a failure.
        final java.nio.file.Path child = dir.resolve("child");
        final java.nio.file.Path started = dir.resolve("started");
        final var failure = new java.util.concurrent.atomic.AtomicReference<Throwable>();
        final Thread caller =
                Thread.ofPlatform()
                        .start(
                                () -> {
                                    try {
                                        runner.run(
                                                WINDOWS
                                                        ? ofWindows(child, started)
                                                        : Command.of(
                                                                "sh",
                                                                "-c",
                                                                "sleep 30 & echo $! > \"$1\";"
                                                                        + " echo $$ > \"$2\";"
                                                                        + " wait",
                                                                "sh",
                                                                child.toString(),
                                                                started.toString()));
                                    } catch (Throwable ex) {
                                        failure.set(ex);
                                    }
                                });
        final java.time.Instant ready = java.time.Instant.now().plusSeconds(WINDOWS ? 12 : 5);
        while ((!java.nio.file.Files.exists(started) || java.nio.file.Files.size(started) == 0)
                && java.time.Instant.now().isBefore(ready)) {
            Thread.sleep(10);
        }
        final long program = Long.parseLong(java.nio.file.Files.readString(started).strip());
        final long grandchild = Long.parseLong(java.nio.file.Files.readString(child).strip());

        caller.interrupt();
        caller.join(Duration.ofSeconds(2));

        assertThat(caller.isAlive()).as("the run ended within two seconds").isFalse();
        assertThat(failure.get())
                .isInstanceOfSatisfying(
                        CommandException.class,
                        ex -> {
                            assertThat(ex.cancelled()).as("said as a cancellation").isTrue();
                            assertThat(ex.timedOut()).as("not as its limit").isFalse();
                        });
        for (final long pid : new long[] {program, grandchild}) {
            final java.time.Instant until = java.time.Instant.now().plusSeconds(2);
            while (ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false)
                    && java.time.Instant.now().isBefore(until)) {
                Thread.sleep(10);
            }
            assertThat(ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false))
                    .as("process %d is gone", pid)
                    .isFalse();
        }
    }

    /**
     * A program of Windows with one of its own: a shell of git's starts its children through a
     * process that ends at once, after which Windows names nobody they came from.
     */
    private static Command ofWindows(
            final java.nio.file.Path child, final java.nio.file.Path started) {
        return Command.of(
                "powershell",
                "-NoProfile",
                "-Command",
                "$c = Start-Process ping -ArgumentList '-n','30','127.0.0.1' -NoNewWindow -PassThru;"
                        + " [IO.File]::WriteAllText('"
                        + child
                        + "', $c.Id); [IO.File]::WriteAllText('"
                        + started
                        + "', $PID); $c.WaitForExit()");
    }

    @Test
    void aFailureIsNotACancellation() {

        assertThatThrownBy(() -> runner.runOrFail(Command.of("sh", "-c", "exit 3")))
                .isInstanceOfSatisfying(
                        CommandException.class, ex -> assertThat(ex.cancelled()).isFalse());
    }

    @Test
    void aFailureIsNotATimeout() {

        assertThatThrownBy(() -> runner.runOrFail(Command.of("sh", "-c", "exit 3")))
                .isInstanceOfSatisfying(
                        CommandException.class, ex -> assertThat(ex.timedOut()).isFalse());
    }

    @org.junit.jupiter.api.Test
    @DisabledOnOs(
            value = OS.WINDOWS,
            disabledReason = "its shell starts programs that are not its children")
    void aChildThatLeavesAGrandchildHoldingItsOutputDoesNotHoldTheCallerToo() {

        // Only the child was ended, and the output was then waited for without a limit: a
        // grandchild that kept it open - a git helper under 'git fetch' against an upstream that
        // feeds slowly - held the caller for ever.
        final java.time.Instant started = java.time.Instant.now();
        new ProcessCommandRunner(java.time.Duration.ofSeconds(1))
                .run(Command.of("sh", "-c", "sleep 8 & exit 0"));
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () ->
                                new ProcessCommandRunner(java.time.Duration.ofSeconds(1))
                                        .run(Command.of("sh", "-c", "sleep 8 & sleep 8")))
                .isInstanceOf(CommandException.class);

        org.assertj.core.api.Assertions.assertThat(
                        java.time.Duration.between(started, java.time.Instant.now()))
                .isLessThan(java.time.Duration.ofSeconds(6));
    }

    @org.junit.jupiter.api.Test
    void aChildThatDoesNotReadItsInputStillSucceeds() {

        // The input was written before the limit ran, and a child that exited without reading it
        // made a successful command fail with "Stream closed".
        org.assertj.core.api.Assertions.assertThat(
                        new ProcessCommandRunner(java.time.Duration.ofSeconds(5))
                                .run(Command.of("true").withInput("x".repeat(1024 * 1024)))
                                .exitCode())
                .isZero();
    }

    @org.junit.jupiter.api.Test
    void outputBeyondItsLimitIsKeptAsItsEndNotHeldWhole() {

        // Collected without a limit, what a hostile server made git print could run the daemon out
        // of memory. END stands on a line of its own: the line the cut falls in is not kept.
        final CommandResult result =
                new ProcessCommandRunner(java.time.Duration.ofSeconds(30))
                        .run(
                                Command.of(
                                        "sh",
                                        "-c",
                                        "head -c 40000000 /dev/zero | tr '\\0' 'x'; echo; echo END"));

        org.assertj.core.api.Assertions.assertThat(result.standardOutput().length())
                .isLessThan(20_000_000);
        org.assertj.core.api.Assertions.assertThat(result.standardOutput())
                .contains("cut")
                .endsWith("END\n");
    }

    @Test
    void aSingleLineOnStandardOutputBeyondTheLimitIsDroppedWhole() {
        // The cut falls inside the line, and the line it falls in is never kept, on either stream:
        // what is left is the marker alone.
        final CommandResult result =
                new ProcessCommandRunner(Duration.ofSeconds(30))
                        .run(
                                Command.of(
                                        "sh",
                                        "-c",
                                        "head -c 40000000 /dev/zero | tr '\\0' 'x'; printf END"));

        assertThat(result.standardOutput()).matches("\\[[0-9]+ bytes cut before this\\]\n");
    }

    @Test
    void aTailCutMidwayThroughALineKeepsNoneOfThatLine() {
        // Cut midway through a forge's "remote:" line, the tail began with what the forge said and
        // without the prefix that marks it as the forge's.
        final CommandResult result =
                new ProcessCommandRunner(Duration.ofSeconds(30))
                        .run(
                                Command.of(
                                        "sh",
                                        "-c",
                                        "{ printf 'remote: '; head -c 20000000 /dev/zero | tr '\\0'"
                                                + " 'x'; echo ' lent-token'; echo 'fatal: the end';"
                                                + " } >&2"));

        assertThat(result.standardError())
                .as("the cut is said")
                .contains("cut")
                .doesNotContain("lent-token")
                .doesNotContain("x")
                .endsWith("fatal: the end\n");
    }

    @Test
    void aLineOfStandardErrorArrivesWhileTheProgramStillRuns(
            @org.junit.jupiter.api.io.TempDir final java.nio.file.Path dir) {
        final java.nio.file.Path seen = dir.resolve("seen");
        final java.util.List<String> lines = new java.util.concurrent.CopyOnWriteArrayList<>();

        // It ends only once the line was taken: kept until the end, the limit ends it instead.
        final CommandResult result =
                new ProcessCommandRunner(Duration.ofSeconds(20))
                        .run(
                                Command.of(
                                        "sh",
                                        "-c",
                                        "echo first >&2; printf 'on stdout\\n';"
                                                + " while [ ! -e \"$0\" ]; do sleep 0.05; done;"
                                                + " printf 'last without an end' >&2",
                                        seen.toString()),
                                line -> {
                                    lines.add(line);
                                    try {
                                        java.nio.file.Files.writeString(seen, "");
                                    } catch (java.io.IOException ex) {
                                        throw new java.io.UncheckedIOException(ex);
                                    }
                                });

        assertThat(lines).containsExactly("first", "last without an end");
        assertThat(result.standardError()).isEqualTo("first\nlast without an end");
        assertThat(result.standardOutput()).isEqualTo("on stdout\n");
    }

    @Test
    void aConsumerThatHoldsItsLineHoldsNeitherTheProgramNorWhatItSaid() throws Exception {
        final java.util.concurrent.CountDownLatch release =
                new java.util.concurrent.CountDownLatch(1);
        final java.util.List<String> lines = new java.util.concurrent.CopyOnWriteArrayList<>();

        final CommandResult result =
                org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(
                        Duration.ofSeconds(15),
                        () ->
                                new ProcessCommandRunner(Duration.ofSeconds(60))
                                        .run(
                                                Command.of(
                                                        "sh", "-c", "seq 1 20000 >&2; echo done"),
                                                line -> {
                                                    lines.add(line);
                                                    try {
                                                        release.await();
                                                    } catch (InterruptedException ex) {
                                                        Thread.currentThread().interrupt();
                                                    }
                                                }));

        assertThat(result.standardOutput()).isEqualTo("done\n");
        assertThat(result.standardError().lines().count())
                .as("all of it, though nobody took more than its first line")
                .isEqualTo(20000);
        release.countDown();
        Thread.sleep(300);
        assertThat(lines).as("nothing is handed over once the run has ended").containsExactly("1");
    }

    @Test
    void aConsumerThatFailsCostsTheProgramNothing() {
        final CommandResult result =
                new ProcessCommandRunner(Duration.ofSeconds(20))
                        .run(
                                Command.of("sh", "-c", "echo one >&2; echo two >&2; echo done"),
                                line -> {
                                    throw new IllegalStateException("no terminal");
                                });

        assertThat(result.exitCode()).isZero();
        assertThat(result.standardError()).isEqualTo("one\ntwo\n");
        assertThat(result.standardOutput()).isEqualTo("done\n");
    }

    @Test
    void aLineTooLongIsNotShownInPieces() {
        final java.util.List<String> lines = new java.util.concurrent.CopyOnWriteArrayList<>();

        new ProcessCommandRunner(Duration.ofSeconds(20))
                .run(
                        Command.of(
                                "sh",
                                "-c",
                                "head -c 100000 /dev/zero | tr '\\0' x >&2; echo >&2; echo after >&2"),
                        lines::add);

        assertThat(lines)
                .as("a secret cut in two would pass any redaction line by line")
                .containsExactly("[a line too long to show]", "after");
    }

    @Test
    void aWantedLineOfStandardOutputArrivesWhileTheProgramRunsAndTheResultIsWhole(
            @org.junit.jupiter.api.io.TempDir final java.nio.file.Path dir) {
        final java.nio.file.Path seen = dir.resolve("seen");
        final java.util.List<String> lines = new java.util.concurrent.CopyOnWriteArrayList<>();

        // It ends only once the line was taken: kept until the end, the limit ends it instead.
        final CommandResult result =
                new ProcessCommandRunner(Duration.ofSeconds(20))
                        .followOutput(
                                Command.of(
                                        "sh",
                                        "-c",
                                        "echo other; echo 'step 1'; echo 'step on stderr' >&2;"
                                                + " while [ ! -e \"$0\" ]; do sleep 0.05; done;"
                                                + " printf 'step 2'",
                                        seen.toString()),
                                line -> line.startsWith("step"),
                                line -> {
                                    lines.add(line);
                                    try {
                                        java.nio.file.Files.writeString(seen, "");
                                    } catch (java.io.IOException ex) {
                                        throw new java.io.UncheckedIOException(ex);
                                    }
                                    throw new IllegalStateException("costs the program nothing");
                                });

        assertThat(lines).containsExactly("step 1", "step 2");
        assertThat(result.exitCode()).isZero();
        assertThat(result.standardOutput()).isEqualTo("other\nstep 1\nstep 2");
        assertThat(result.standardError()).isEqualTo("step on stderr\n");
    }

    @Test
    void aWantedLineIsNeitherLostInAFloodOfOthersNorForItsLength() {
        final java.util.List<String> lines = new java.util.concurrent.CopyOnWriteArrayList<>();

        new ProcessCommandRunner(Duration.ofSeconds(60))
                .followOutput(
                        Command.of(
                                "sh",
                                "-c",
                                "echo 'step 1'; seq 1 200000; printf 'step 2';"
                                        + " head -c 100000 /dev/zero | tr '\\0' x; echo; echo 'step 3'"),
                        line -> line.startsWith("step"),
                        line -> {
                            lines.add(line.substring(0, 6));
                            pause(Duration.ofMillis(200));
                        });

        assertThat(lines).containsExactly("step 1", "step 2", "step 3");
    }

    @Test
    void aRunnerOfNoLinesOfItsOwnHandsThemOverAtTheEnd() {
        final CommandRunner plain = command -> new CommandResult(command, 0, "", "one\r\ntwo\n");
        final java.util.List<String> lines = new java.util.ArrayList<>();

        plain.run(Command.of("x"), lines::add);

        assertThat(lines).containsExactly("one", "two");
    }

    @Test
    void standardOutputBeyondWhatIsKeptSaysItWasCut() {
        // The marker alone is a line like any other: a caller that must have the whole output
        // could not tell it from the program's own.
        final CommandResult cut =
                new ProcessCommandRunner(Duration.ofSeconds(30))
                        .run(Command.of("seq", "1", "3000000"));
        final CommandResult whole = runner.run(Command.of("seq", "1", "3"));

        assertThat(cut.standardOutputCut()).isTrue();
        assertThat(whole.standardOutputCut()).isFalse();
        assertThat(new CommandResult(Command.of("x"), 0, "", "").standardOutputCut()).isFalse();
    }

    @Test
    void everyLineOfAnOutputBeyondWhatIsKeptIsHandedOverInOrder() {
        // Almost 24 MB, past the 16 MiB at which a result's start is cut: its oldest lines are
        // those
        // a cut loses.
        final java.util.List<String> lines = new java.util.ArrayList<>();

        final CommandResult result =
                new ProcessCommandRunner(Duration.ofSeconds(60))
                        .streamOutput(
                                Command.of(
                                        "sh",
                                        "-c",
                                        "awk 'BEGIN { for (n = 1; n <= 3000000; n++) print n }'; echo said >&2"),
                                lines::add);

        assertThat(result.exitCode()).isZero();
        assertThat(result.standardOutput()).as("none of it is kept").isEmpty();
        assertThat(result.standardOutputCut()).isFalse();
        assertThat(result.standardError()).isEqualTo("said\n");
        assertThat(lines).hasSize(3_000_000);
        for (int index = 0; index < lines.size(); index++) {
            if (!lines.get(index).equals(Integer.toString(index + 1))) {
                throw new AssertionError("line " + (index + 1) + " is " + lines.get(index));
            }
        }
    }

    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = "it has no named pipe to read from")
    void aStreamedOutputIsReadOnAThreadThatKeepsNoOtherReaderWaiting() {
        final var virtual = new java.util.concurrent.atomic.AtomicReference<Boolean>();

        runner.streamOutput(
                Command.of("echo", "one"), line -> virtual.set(Thread.currentThread().isVirtual()));

        assertThat(virtual.get())
                .as("on a virtual thread two such reads kept a third from starting in 2 seconds")
                .isFalse();
    }

    @Test
    @EnabledOnOs(value = OS.MAC, disabledReason = "only macOS loses the end of a named pipe")
    void noStreamedOutputIsRefusedWhereTheSystemDoesNotSayThatItEnded() throws Exception {
        // About one of some thousand is met by it, so many are run, side by side as it needs.
        final long until = System.nanoTime() + Duration.ofSeconds(40).toNanos();
        final var refused = new java.util.concurrent.ConcurrentLinkedQueue<Throwable>();
        final var read = new java.util.concurrent.atomic.AtomicInteger();
        final java.util.List<Thread> readers = new java.util.ArrayList<>();
        for (int index = 0; index < 3; index++) {
            readers.add(
                    Thread.ofPlatform()
                            .start(
                                    () -> {
                                        while (refused.isEmpty() && System.nanoTime() < until) {
                                            try {
                                                runner.streamOutput(
                                                        Command.of("echo", "one"), line -> {});
                                                read.incrementAndGet();
                                            } catch (final Throwable ex) {
                                                refused.add(ex);
                                            }
                                        }
                                    }));
        }
        for (final Thread reader : readers) {
            reader.join();
        }

        assertThat(refused).as("the output of a program that ended").isEmpty();
        assertThat(read.get()).as("read often enough to meet it").isGreaterThan(2000);
    }

    @Test
    void theLastLineOfAStreamedOutputArrivesWithoutItsEnd() {
        final java.util.List<String> lines = new java.util.ArrayList<>();

        runner.streamOutput(Command.of("printf", "one\\r\\ntwo"), lines::add);

        assertThat(lines).containsExactly("one", "two");
    }

    @Test
    void aStreamedOutputsConsumerThatFailsEndsTheProgramAndReachesTheCaller() {
        final java.time.Instant started = java.time.Instant.now();

        assertThatThrownBy(
                        () ->
                                new ProcessCommandRunner(Duration.ofSeconds(60))
                                        .streamOutput(
                                                Command.of("sh", "-c", "echo one; exec sleep 30"),
                                                line -> {
                                                    throw new IllegalStateException(
                                                            "not an id: " + line);
                                                }))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("not an id: one");
        assertThat(Duration.between(started, java.time.Instant.now()))
                .as("the program was ended, not waited for")
                .isLessThan(Duration.ofSeconds(10));
    }

    @Test
    void aStreamedLineTooLongToHoldIsRefusedNotCut() {
        final java.util.List<String> lines = new java.util.ArrayList<>();

        assertThatThrownBy(
                        () ->
                                new ProcessCommandRunner(Duration.ofSeconds(60))
                                        .streamOutput(
                                                Command.of(
                                                        "sh",
                                                        "-c",
                                                        "echo first; head -c 3000000 /dev/zero"
                                                                + " | tr '\\0' x; echo; echo after"),
                                                lines::add))
                .isInstanceOf(CommandException.class)
                .hasMessageContaining("longer than");
        assertThat(lines).containsExactly("first");
    }

    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = "its shell counts processes for itself")
    void aStreamedOutputAGrandchildStillHoldsIsRefusedAsUnended() {
        final java.time.Instant started = java.time.Instant.now();

        final long grandchild = streamWithGrandchild("echo one; sleep 8 & echo $!", Duration.ZERO);

        ProcessHandle.of(grandchild).ifPresent(ProcessHandle::destroyForcibly);
        assertThat(Duration.between(started, java.time.Instant.now()))
                .isLessThan(Duration.ofSeconds(6));
    }

    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = "its shell counts processes for itself")
    void aStreamedOutputIsNotTakenAsEndedWhenTheProgramExitsBetweenTwoReadsOfIt() {
        final long grandchild =
                streamWithGrandchild("echo one; sleep 8 & echo $!", Duration.ofMillis(500));

        ProcessHandle.of(grandchild).ifPresent(ProcessHandle::destroyForcibly);
    }

    @Test
    void aGrandchildThatCouldNotStartFailsTheTestWithWhatTheShellSaid() {
        assertThatThrownBy(
                        () ->
                                streamWithGrandchild(
                                        "echo one; echo 0; echo no-such-grandchild >&2",
                                        Duration.ZERO))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("grandchild did not start")
                .hasMessageContaining("no-such-grandchild");
    }

    private static void pause(final Duration pause) {
        try {
            Thread.sleep(pause);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Streams a shell that prints a line and then the id of a grandchild holding its output, checks
     * that the grandchild is alive, and that the runner refuses the output as unended. A shell that
     * could not start the grandchild, as under a process limit, fails with its own error.
     *
     * @return the grandchild's process id, for the caller to end
     */
    private static long streamWithGrandchild(final String script, final Duration pause) {
        final java.util.List<String> lines = new java.util.ArrayList<>();
        CommandException refused = null;
        CommandResult ended = null;
        try {
            ended =
                    new ProcessCommandRunner(Duration.ofSeconds(20))
                            .streamOutput(
                                    Command.of("sh", "-c", script),
                                    line -> {
                                        lines.add(line);
                                        if (lines.size() == 1) {
                                            pause(pause);
                                        }
                                    });
        } catch (CommandException ex) {
            refused = ex;
        }
        final long grandchild =
                lines.size() < 2 || !lines.get(1).matches("[0-9]+")
                        ? -1
                        : Long.parseLong(lines.get(1));
        final boolean alive =
                grandchild > 0
                        && ProcessHandle.of(grandchild).map(ProcessHandle::isAlive).orElse(false);
        if (!alive) {
            if (grandchild > 0) {
                ProcessHandle.of(grandchild).ifPresent(ProcessHandle::destroyForcibly);
            }
            throw new AssertionError(
                    "the grandchild did not start ("
                            + script
                            + "); output "
                            + lines
                            + ", "
                            + (ended == null
                                    ? "refused: " + refused.getMessage()
                                    : "exit "
                                            + ended.exitCode()
                                            + ", standard error: "
                                            + ended.standardError()));
        }
        assertThat(refused).as("the runner's refusal").isNotNull();
        assertThat(refused).hasMessageContaining("did not end");
        return grandchild;
    }

    @Test
    void aRunnerOfNoLinesOfItsOwnStreamsItsWholeOutputAndRefusesACutOne() {
        final CommandRunner whole = command -> new CommandResult(command, 3, "a\nb\n", "why");
        final CommandRunner cut =
                command ->
                        new CommandResult(command, 0, "[9 bytes cut before this]\nb\n", "", true);
        final java.util.List<String> lines = new java.util.ArrayList<>();

        final CommandResult result = whole.streamOutput(Command.of("x"), lines::add);

        assertThat(lines).containsExactly("a", "b");
        assertThat(result.exitCode()).isEqualTo(3);
        assertThat(result.standardOutput()).isEmpty();
        assertThat(result.standardError()).isEqualTo("why");
        assertThatThrownBy(() -> cut.streamOutput(Command.of("x"), lines::add))
                .isInstanceOf(CommandException.class)
                .hasMessageContaining("cut");
        assertThat(lines).as("nothing of a cut output").containsExactly("a", "b");
    }

    // Harm: ssh's option for a file in a folder with a blank reaches it in pieces on Windows.
    @Test
    void aQuoteInAnArgumentIsKeptForAProgramOfWindows() {
        assertThat(ProcessCommandRunner.quoteKept("File=\"C:/Max Muster/known\""))
                .isEqualTo("File=\\\"C:/Max Muster/known\\\"");
        assertThat(ProcessCommandRunner.quoteKept("ends in a backslash\\\""))
                .as("each backslash before a quote counts for two")
                .isEqualTo("ends in a backslash\\\\\\\"");
        assertThat(ProcessCommandRunner.quoteKept("C:\\no quote\\"))
                .as("nothing to keep")
                .isEqualTo("C:\\no quote\\");
    }

    @Test
    void aQuotedOptionWithABlankReachesAProgramInOnePiece() {
        final String option = "UserKnownHostsFile=\"C:/Max Muster/known hosts\"";

        final CommandResult read =
                new ProcessCommandRunner()
                        .run(Command.of("ssh", "-G", "-F", "none", "-o", option, "host.invalid"));

        assertThat(read.standardOutput().lines())
                .as("what the system's own ssh understood")
                .contains("userknownhostsfile C:/Max Muster/known hosts", "hostname host.invalid");
    }

    // Harm: a git ended at its limit leaves its ssh behind, connected and holding the credential.
    @Test
    @org.junit.jupiter.api.Timeout(20)
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = "it has no sh of its own")
    void whatAProgramStartsWhileItIsEndedAtItsLimitIsEndedToo(
            @org.junit.jupiter.api.io.TempDir final java.nio.file.Path dir) throws Exception {
        final java.nio.file.Path started = dir.resolve("started");
        final CommandRunner late =
                new ProcessCommandRunner() {
                    @Override
                    protected Process start(final ProcessBuilder builder)
                            throws java.io.IOException {
                        return new EndedLate(super.start(builder), started);
                    }
                };

        assertThatThrownBy(
                        () ->
                                late.run(
                                        Command.of(
                                                        "sh",
                                                        "-c",
                                                        "for each in 1 2; do sleep 30 &"
                                                                + " echo $! >> \"$1\"; wait; done",
                                                        "sh",
                                                        started.toString())
                                                .withTimeout(Duration.ofSeconds(1))))
                .isInstanceOfSatisfying(
                        CommandException.class, ex -> assertThat(ex.timedOut()).isTrue());

        final java.util.List<String> children = java.nio.file.Files.readAllLines(started);
        assertThat(children).as("one before the limit, one while it was ended").hasSize(2);
        for (final String child : children) {
            final java.util.Optional<ProcessHandle> left =
                    ProcessHandle.of(Long.parseLong(child)).filter(ProcessHandle::isAlive);
            // Dead and not yet collected by the machine counts as alive for a moment.
            left.ifPresent(
                    each ->
                            each.onExit()
                                    .completeOnTimeout(
                                            each, 2, java.util.concurrent.TimeUnit.SECONDS)
                                    .join());
            final boolean alive = left.map(ProcessHandle::isAlive).orElse(false);
            left.ifPresent(ProcessHandle::destroyForcibly);
            assertThat(alive).as("the child %s is still running", child).isFalse();
        }
    }

    /**
     * A real program that goes only once its second child was ended, as one on a busy machine can,
     * or after five seconds where nobody ends that child.
     */
    private static final class EndedLate extends Process {

        private final Process real;

        private final java.nio.file.Path started;

        EndedLate(final Process real, final java.nio.file.Path started) {
            this.real = real;
            this.started = started;
        }

        @Override
        public Process destroyForcibly() {
            Thread.ofPlatform()
                    .daemon()
                    .start(
                            () -> {
                                final long until = System.nanoTime() + 5_000_000_000L;
                                while (!secondChildEnded() && System.nanoTime() < until) {
                                    java.util.concurrent.locks.LockSupport.parkNanos(5_000_000);
                                }
                                real.destroyForcibly();
                            });
            return this;
        }

        private boolean secondChildEnded() {
            try {
                final java.util.List<String> children = java.nio.file.Files.readAllLines(started);
                return children.size() == 2
                        && ProcessHandle.of(Long.parseLong(children.getLast()))
                                .filter(ProcessHandle::isAlive)
                                .isEmpty();
            } catch (final java.io.IOException | NumberFormatException ex) {
                return false;
            }
        }

        @Override
        public java.util.stream.Stream<ProcessHandle> descendants() {
            return real.descendants();
        }

        @Override
        public java.util.concurrent.CompletableFuture<Process> onExit() {
            return real.onExit();
        }

        @Override
        public boolean waitFor(final long timeout, final java.util.concurrent.TimeUnit unit)
                throws InterruptedException {
            return real.waitFor(timeout, unit);
        }

        @Override
        public java.io.OutputStream getOutputStream() {
            return real.getOutputStream();
        }

        @Override
        public java.io.InputStream getInputStream() {
            return real.getInputStream();
        }

        @Override
        public java.io.InputStream getErrorStream() {
            return real.getErrorStream();
        }

        @Override
        public int waitFor() throws InterruptedException {
            return real.waitFor();
        }

        @Override
        public int exitValue() {
            return real.exitValue();
        }

        @Override
        public void destroy() {
            real.destroy();
        }
    }
}
