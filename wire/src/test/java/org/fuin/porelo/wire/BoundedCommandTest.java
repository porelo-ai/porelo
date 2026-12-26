package org.fuin.porelo.wire;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Harm: a program the daemon starts takes the machine's memory. */
class BoundedCommandTest {

    private static final long BYTES = 64L << 20;

    @Test
    void theStartedProgramRunsUnderTheBound() throws Exception {
        final Process process =
                new ProcessBuilder(
                                BoundedCommand.of(
                                        BYTES,
                                        List.of("grep", "Max data size", "/proc/self/limits")))
                        .start();

        final String limits =
                new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);

        assertThat(process.waitFor()).as("the exit code of the bounded program").isZero();
        assertThat(limits.split("\\s+"))
                .as("the limits the kernel holds the program to")
                .containsSequence("size", Long.toString(BYTES), Long.toString(BYTES));
    }

    @Test
    void aBoundedCommandKeepsItsFirstBound() throws Exception {
        final List<String> held = BoundedCommand.of(BYTES, List.of("git", "gc", "--", "x"));

        assertThat(BoundedCommand.of(2 * BYTES, held)).as("a command held twice").isEqualTo(held);
        assertThat(held.get(BoundedCommand.programIn(held)))
                .as("the program behind the bound")
                .endsWith("/git");
    }

    /** Harm: the system ends the daemon instead of the git it started. */
    @Test
    void whatTheDaemonStartsIsEndedBeforeIt() throws Exception {
        final List<String> held = started("100");

        assertThat(held)
                .as("the words before a program of the daemon")
                .containsSequence("--", "/usr/bin/choom", "-n", "200", "--", "/usr/bin/git");
        assertThat(held.get(BoundedCommand.programIn(held)))
                .as("the program behind both")
                .isEqualTo("/usr/bin/git");
        assertThat(BoundedCommand.of(BYTES, held)).as("a command held twice").isEqualTo(held);
    }

    @ParameterizedTest
    @ValueSource(strings = {"200", "0", ""})
    void whatAnyOtherProcessStartsKeepsItsScore(final String own) {
        final List<String> held = started(own);

        assertThat(held)
                .as("the words before a program of a process that is not the daemon")
                .containsExactly(
                        "/usr/bin/prlimit",
                        "--data=" + BYTES,
                        "--",
                        "/usr/bin/git",
                        "gc",
                        "--",
                        "x");
        assertThat(BoundedCommand.programIn(held)).as("where the program stands").isEqualTo(3);
    }

    private static List<String> started(final String own) {
        final List<String> words =
                BoundedCommand.prefix(BoundedCommand.PRLIMIT, BYTES, List.of(), own);
        words.addAll(List.of("/usr/bin/git", "gc", "--", "x"));
        return words;
    }

    @Test
    void aCommandWithoutABoundIsNotTakenForAHeldOne() {
        assertThat(BoundedCommand.isBounded(List.of("git", "log", "--", "/usr/bin/prlimit")))
                .as("a git that names a path after its options")
                .isFalse();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "java.lang.OutOfMemoryError: Java heap space",
                "Exception in thread \"main\" java.lang.OutOfMemoryError: Could not allocate",
                "starting; fatal error: out of memory",
                "# There is insufficient memory for the Java Runtime Environment to continue.",
                "adapter: Cannot allocate memory"
            })
    void anAdapterThatGotNoMoreMemorySaysSo(final String said) {
        assertThat(BoundedCommand.exhausted("a first line\n" + said)).isTrue();
    }

    /** Harm: a native program at its bound is told as one that broke. Each is what one printed. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "Fatal error: com.oracle.svm.core.genscavenge.HeapChunkAllocationException: Could not"
                        + " commit an aligned heap chunk. Either the OS/container is out of memory or"
                        + " another system-level resource limit was reached (such as the number of"
                        + " memory mappings).",
                "Exception: java.lang.OutOfMemoryError thrown from the UncaughtExceptionHandler in"
                        + " thread \"main\"",
                "Uncaught exception while initializing isolate: java.lang.OutOfMemoryError: Unable to"
                        + " create native thread: possibly out of memory or process/resource limits"
                        + " reached"
            })
    void aNativeProgramAtItsBoundIsHeardWhereverItMeetsIt(final String said) {
        assertThat(BoundedCommand.exhausted(said + "\n  0: a line of its dump")).isTrue();
    }

    /** Harm: an adapter's own failure is told as a lack of memory. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "cannot open 'out of memory.txt'",
                "no project named OutOfMemoryError",
                "the ticket 'Could not commit an aligned heap chunk' is closed",
                "the ticket 'Cannot allocate memory' is closed"
            })
    void anAdapterThatOnlySpeaksOfMemoryDidNotRunOutOfIt(final String said) {
        assertThat(BoundedCommand.exhausted(said)).isFalse();
    }

    @Test
    void aProgramThatIsNotThereFailsAsItDoesWithoutTheBound() throws Exception {
        final List<String> absent = List.of("porelo-no-such-program");

        assertThat(BoundedCommand.of(BYTES, absent)).as("an absent program").isEqualTo(absent);
    }

    /** Harm: on a Mac no adapter starts at all, since the program that sets the bound is Linux'. */
    @Test
    void aMacRunsAProgramWithoutABound() throws Exception {
        final List<String> git = List.of("git", "gc");

        assertThat(BoundedCommand.of(BYTES, git, HostSystem.MACOS)).isEqualTo(git);
    }

    /** Harm: a program runs without a bound on Windows and nothing says so. */
    @Test
    void windowsRefusesACommandThatWouldCarryNoBound() {
        assertThatThrownBy(() -> BoundedCommand.of(BYTES, List.of("git"), HostSystem.WINDOWS))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("without a bound of memory");
    }

    /** Harm: a program Windows would not bound goes on running. */
    @Test
    void aProcessThatCannotBeHeldIsEnded() throws Exception {
        final Process process = new ProcessBuilder("sleep", "30").start();

        assertThatThrownBy(
                        () ->
                                BoundedCommand.held(
                                        BYTES,
                                        process,
                                        () -> {
                                            throw new IOException("no bound here");
                                        }))
                .hasMessageContaining("no bound here");

        assertThat(process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
    }
}
