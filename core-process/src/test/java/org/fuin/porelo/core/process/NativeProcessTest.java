package org.fuin.porelo.core.process;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;

/**
 * The process downcalls as an image makes them, built with porelo-core-process's own metadata and
 * nobody else's: {@code getuid}, {@code poll}, and {@code execvp} in a child. A downcall the jar
 * does not register fails, and the test with it.
 *
 * <p>{@code execvp} replaces the process that makes it, so it is never made in the test's own: in
 * an image the child is the image itself, started again with the same arguments and a marker in its
 * environment, and on the JVM it is a JVM running {@link Child}. Either child replaces itself with
 * a shell that prints its pid, which is the child's pid only if the child was replaced.
 */
class NativeProcessTest {

    /** In a child's environment: the child replaces itself rather than running the tests. */
    private static final String CHILD = "PORELO_NATIVE_EXEC_CHILD";

    private static final List<String> SHELL = List.of("sh", "-c", "echo replaced $$");

    @Test
    void readsTheUidThisProcessRunsAs() throws IOException {
        // Uid: real, effective, saved, filesystem.
        final String kernel =
                Files.readAllLines(Path.of("/proc/self/status")).stream()
                        .filter(line -> line.startsWith("Uid:"))
                        .map(line -> line.substring("Uid:".length()).strip().split("\\s+")[0])
                        .findFirst()
                        .orElseThrow();

        assertThat(SocketPeer.ownUid()).isEqualTo(Long.parseLong(kernel));
    }

    @Test
    void asksWhetherADescriptorIsStillRead() throws IOException {
        // The kernel passes over a negative descriptor and knows none so high.
        assertThat(OutputWatch.unread(-1, 0)).isFalse();
        assertThatThrownBy(() -> OutputWatch.unread(1_000_000, 0))
                .hasMessage("poll does not know the descriptor");
    }

    @Test
    void replacesAChildWithAnotherProgram() throws IOException, InterruptedException {
        if (System.getenv(CHILD) != null) {
            Exec.replaceCurrentProcess(SHELL);
            throw new AssertionError("execvp returned; a child must never start another");
        }
        final ProcessBuilder builder = new ProcessBuilder(childCommand()).redirectErrorStream(true);
        builder.environment().put(CHILD, "1");
        final Process child = builder.start();
        final String output;
        final int exit;
        try {
            final CompletableFuture<String> read =
                    CompletableFuture.supplyAsync(() -> readAll(child));
            assertThat(child.waitFor(2, TimeUnit.MINUTES)).as("the child ended").isTrue();
            output = read.get(10, TimeUnit.SECONDS);
            exit = child.exitValue();
        } catch (ExecutionException | TimeoutException ex) {
            throw new AssertionError("Cannot read the child's output", ex);
        } finally {
            child.destroyForcibly();
        }

        assertThat(output.lines().toList())
                .as("the child's output: %s", output)
                .contains("replaced " + child.pid());
        assertThat(exit).as("the shell's exit code").isZero();
    }

    private static String readAll(final Process process) {
        try {
            return new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private static List<String> childCommand() {
        if ("runtime".equals(System.getProperty("org.graalvm.nativeimage.imagecode"))) {
            final ProcessHandle.Info self = ProcessHandle.current().info();
            final List<String> command = new ArrayList<>();
            command.add(self.command().orElseThrow());
            command.addAll(Arrays.asList(self.arguments().orElse(new String[0])));
            return command;
        }
        return List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp",
                System.getProperty("java.class.path"),
                "--enable-native-access=ALL-UNNAMED",
                Child.class.getName());
    }

    /** The JVM's child: replaces itself with the shell. */
    public static final class Child {

        private Child() {
            throw new UnsupportedOperationException("Utility class");
        }

        /**
         * Entry point.
         *
         * @param args Ignored.
         */
        public static void main(String[] args) {
            Exec.replaceCurrentProcess(SHELL);
        }
    }
}
