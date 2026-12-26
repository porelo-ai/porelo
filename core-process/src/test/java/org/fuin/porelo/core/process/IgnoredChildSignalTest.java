package org.fuin.porelo.core.process;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Harm: a program whose caller ignores the signal of an ended child is told that a failed git
 * succeeded, and an unsigned commit passes for a signed one.
 */
@DisabledOnOs(value = OS.WINDOWS, disabledReason = "it has no such signal")
class IgnoredChildSignalTest {

    private static final String STARTER =
            """
            import os, signal, sys
            signal.signal(signal.SIGCHLD, getattr(signal, sys.argv[1]))
            os.execvp(sys.argv[2], sys.argv[2:])""";

    @TempDir private Path folder;

    @ParameterizedTest
    @ValueSource(strings = {"SIG_DFL", "SIG_IGN"})
    void aFailingGitIsToldEveryTimeAndOneThatSucceedsToo(final String handling) {
        final List<String> said =
                new ProcessCommandRunner(Duration.ofMinutes(2))
                        .runOrFail(
                                Command.of(
                                                "python3",
                                                "-I",
                                                "-c",
                                                STARTER,
                                                handling,
                                                Path.of(
                                                                System.getProperty("java.home"),
                                                                "bin",
                                                                "java")
                                                        .toString(),
                                                Asking.class.getName())
                                        .in(folder)
                                        .withEnvironment(
                                                Map.of(
                                                        "CLASSPATH",
                                                        System.getProperty("java.class.path"))))
                        .standardOutput()
                        .lines()
                        .toList();

        assertThat(said).containsExactly("failed 40 of 40", "succeeded 1 of 1");
    }

    @Test
    void theStarterLeavesTheSignalIgnored() {
        final String ignored =
                new ProcessCommandRunner(Duration.ofMinutes(1))
                        .runOrFail(
                                Command.of(
                                        "python3",
                                        "-I",
                                        "-c",
                                        STARTER,
                                        "SIG_IGN",
                                        "python3",
                                        "-I",
                                        "-c",
                                        "import signal; print(signal.getsignal(signal.SIGCHLD).name)"))
                        .trimmedOutput();

        assertThat(ignored).isEqualTo("SIG_IGN");
    }

    /** The program that is started so: asks git as Porelo's commands do. */
    static final class Asking {

        public static void main(final String[] given) {
            final CommandRunner runner = new BoundedCommandRunner(Duration.ofSeconds(30));
            int failed = 0;
            for (int n = 0; n < 40; n++) {
                failed +=
                        runner.run(Command.of("git", "no-such-command-here")).successful() ? 0 : 1;
            }
            System.out.println("failed " + failed + " of 40");
            System.out.println(
                    "succeeded "
                            + (runner.run(Command.of("git", "--version")).successful() ? 1 : 0)
                            + " of 1");
        }
    }
}
