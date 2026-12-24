package org.fuin.porelo.build.api;

import static org.assertj.core.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;

/** A parent's arbitrary settings cannot configure an adapter or leak credentials to it. */
class AdapterProcessEnvironmentTest {
    private static final String VARIABLE = "PORELO_ADAPTER_PARENT_MARKER";

    @Test
    void serve_drops_a_variable_set_in_its_parent_environment() throws Exception {
        final Path directory =
                Files.createTempDirectory(Path.of("target").toAbsolutePath(), "environment-");
        final Path observed = directory.resolve("observed");
        final Path adapter =
                Files.writeString(
                        directory.resolve("adapter"),
                        "#!/bin/sh\nif [ \"${"
                                + VARIABLE
                                + "+x}\" = x ]; then echo inherited; else echo absent; fi > "
                                + Launcher.quoted(observed.toString())
                                + "\nexit 1\n");
        Files.setAttribute(adapter, "unix:mode", 0700);
        final ProcessBuilder parent =
                new ProcessBuilder(
                        Path.of(System.getProperty("java.home"), "bin/java").toString(),
                        "-cp",
                        System.getProperty("java.class.path"),
                        Parent.class.getName(),
                        adapter.toString(),
                        directory.resolve("a.sock").toString());
        parent.environment().put(VARIABLE, "echo marker");
        final Path output = directory.resolve("parent.log");
        final Process process =
                parent.redirectErrorStream(true).redirectOutput(output.toFile()).start();
        try {
            assertThat(process.waitFor(10, TimeUnit.SECONDS))
                    .as("the environment probe ends")
                    .isTrue();
            assertThat(process.exitValue()).as(Files.readString(output)).isZero();
            assertThat(Files.readString(observed))
                    .as("serve receives none of the parent's arbitrary environment")
                    .isEqualTo("absent\n");
        } finally {
            process.destroyForcibly();
        }
    }

    /** Runs with a known parent variable; the test process itself needs no environment mutation. */
    public static final class Parent {
        /** Starts the real shared serve process, which records its environment before failing. */
        public static void main(String[] args) {
            if (System.getenv(VARIABLE) == null)
                throw new AssertionError("the parent must hold the marker");
            try (var ignored =
                    new AdapterProcess(
                            Path.of(args[0]),
                            Path.of(args[1]),
                            LimitFactors.DEFAULT,
                            null,
                            client -> {})) {
                throw new AssertionError("the probe exits without becoming ready");
            } catch (BuildReaderException expected) {
                // The environment is observed before a handshake, without needing a socket.
            }
        }
    }
}
