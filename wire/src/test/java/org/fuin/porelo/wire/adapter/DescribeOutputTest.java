package org.fuin.porelo.wire.adapter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests for {@link DescribeOutput} and the describe run that reads through it. */
class DescribeOutputTest {

    private static final Duration WAIT = Duration.ofSeconds(10);

    private static final String ANSWER =
            "{\"adapter\":\"acme\",\"services\":[{\"name\":\"review\",\"contract\":\"Review\","
                    + "\"version\":2,\"functions\":[\"read\"],\"credentialKinds\":[\"token\"]}]}";

    @TempDir private Path temp;

    @Test
    void aDescribedChildHasTheKernelFlag() throws Exception {
        final DescribePrivilegeProbe result = describePrivilegeProbe("cat", "/proc/self/status");
        assertThat(result.output()).containsPattern("(?m)^NoNewPrivs:\\s+1$");
        assertThat(result.exit()).isZero();
    }

    @Test
    void aDescribedChildCannotUseSudo() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(
                Files.isExecutable(Path.of("/usr/bin/sudo")), "sudo is not installed");
        org.junit.jupiter.api.Assumptions.assumeTrue(
                !"root".equals(System.getProperty("user.name")),
                "sudo refusal requires an unprivileged user");
        final DescribePrivilegeProbe result = describePrivilegeProbe("/usr/bin/sudo", "-n", "true");
        assertThat(result.output()).contains("sudo:", "no new privileges");
        assertThat(result.exit()).isNotZero();
    }

    private record DescribePrivilegeProbe(int exit, String output) {}

    private static DescribePrivilegeProbe describePrivilegeProbe(String... input) throws Exception {
        final ProcessBuilder builder = new ProcessBuilder(DescribeOutput.inOwnSession(input));
        assertThat(builder.command()).contains("--no-new-privs");
        builder.environment().put("LC_ALL", "C");
        final Process child = builder.redirectErrorStream(true).start();
        try {
            assertThat(child.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            return new DescribePrivilegeProbe(
                    child.exitValue(),
                    new String(
                            child.getInputStream().readAllBytes(),
                            java.nio.charset.StandardCharsets.UTF_8));
        } finally {
            assertThat(child.destroyForcibly().waitFor(10, java.util.concurrent.TimeUnit.SECONDS))
                    .as("child cleaned up")
                    .isTrue();
        }
    }

    @Test
    void describingAnAdapterCannotGainPrivileges() {
        assertThat(DescribeOutput.inOwnSession("echo", "marker"))
                .startsWith(
                        org.fuin.porelo.wire.SystemProgram.find("setpriv").toString(),
                        "--no-new-privs",
                        "--")
                .endsWith("echo", "marker");
    }

    @Test
    void a_describe_a_child_writes_after_the_adapter_ended_is_read() throws IOException {
        final Path adapter = script("(sleep 0.2; cat <<'EOF'\n" + ANSWER + "\nEOF\n) &\nexit 0\n");

        final AdapterDescription described = Describe.run(adapter, WAIT);

        assertThat(described.adapter()).isEqualTo("acme");
        assertThat(readers()).as("reader threads left").isZero();
    }

    @Test
    void a_run_leaves_neither_its_pipe_nor_its_reader_behind() throws Exception {
        final Path parent = Files.createDirectory(temp.resolve("parent"));
        final Path adapter = script("cat <<'EOF'\n" + ANSWER + "\nEOF\n");

        try (DescribeOutput output =
                DescribeOutput.start(
                        new ProcessBuilder(adapter.toString()), 100, parent, "mkfifo")) {
            final long deadline = System.nanoTime() + WAIT.toNanos();
            assertThat(output.read(deadline)).isPresent();
            assertThat(output.ended(deadline)).isTrue();
            assertThat(output.exitValue()).isZero();
            output.succeeded();
        }

        assertThat(entries(parent)).as("files left under the parent").isZero();
        assertThat(readers()).as("reader threads left").isZero();
    }

    @Test
    void a_process_that_does_not_start_leaves_neither_its_pipe_nor_its_reader_behind()
            throws IOException {
        final Path parent = Files.createDirectory(temp.resolve("parent"));
        final ProcessBuilder missing = new ProcessBuilder(temp.resolve("missing").toString());

        assertThatThrownBy(() -> DescribeOutput.start(missing, 100, parent, "mkfifo"))
                .isInstanceOf(IOException.class);

        assertThat(entries(parent)).as("files left under the parent").isZero();
        assertThat(readers()).as("reader threads left").isZero();
    }

    // Harm: one adapter that cannot be asked ends the whole listing of every adapter.
    @Test
    void a_describe_without_mkfifo_fails_that_adapter_only() throws IOException {
        final Path adapter = script("cat <<'EOF'\n" + ANSWER + "\nEOF\n");
        final Path parent = Files.createDirectory(temp.resolve("no-tool"));
        final String mkfifo = temp.resolve("no-mkfifo").toString();

        assertThatThrownBy(
                        () ->
                                Describe.run(
                                        adapter,
                                        WAIT,
                                        (builder, most) ->
                                                DescribeOutput.start(
                                                        builder, most, parent, mkfifo)))
                .isInstanceOf(Describe.Failed.class)
                .hasMessageContaining("cannot be asked")
                .hasMessageContaining(mkfifo);
        try (Stream<Path> left = Files.list(parent)) {
            assertThat(left).as("left in the pipe's parent").isEmpty();
        }
    }

    @Test
    void a_missing_mkfifo_fails_loudly_and_leaves_nothing_behind() throws IOException {
        final Path parent = Files.createDirectory(temp.resolve("parent"));
        final Path adapter = script("echo marker\n");
        final String mkfifo = temp.resolve("no-mkfifo").toString();

        assertThatThrownBy(
                        () ->
                                DescribeOutput.start(
                                        new ProcessBuilder(adapter.toString()),
                                        100,
                                        parent,
                                        mkfifo))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(mkfifo)
                .hasMessageContaining("named pipe");

        assertThat(entries(parent)).as("files left under the parent").isZero();
        assertThat(readers()).as("reader threads left").isZero();
    }

    private Path script(final String body) throws IOException {
        final Path file = temp.resolve("adapter-" + System.nanoTime());
        Files.writeString(file, "#!/bin/sh\n" + body);
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
        return file;
    }

    private static long entries(final Path directory) throws IOException {
        try (Stream<Path> all = Files.list(directory)) {
            return all.count();
        }
    }

    private static long readers() {
        return Thread.getAllStackTraces().keySet().stream()
                .filter(Thread::isAlive)
                .filter(thread -> thread.getName().startsWith(DescribeOutput.THREAD))
                .count();
    }
}
