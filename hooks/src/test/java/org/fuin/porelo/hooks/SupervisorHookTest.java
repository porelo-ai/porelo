package org.fuin.porelo.hooks;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.wire.Sidecar;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for {@link SupervisorHook}. Harm: a helper that runs on after its task's container is gone.
 */
class SupervisorHookTest {

    @Test
    void theDescriptorOfAnEarlierInstallationCallsItBeforeTheStartWhichGoesOnWithItsHelpers(
            @TempDir final Path dir) throws Exception {
        // Harm: an upgrade leaves the descriptor behind, and no task starts, or its resolver and
        // proxy are ended before it runs.
        final Path sidecar = dir.resolve("sidecar.json");
        new Sidecar(
                        Sidecar.VERSION,
                        "uc",
                        "guarded",
                        dir.resolve("ruleset.nft").toString(),
                        "/usr/bin/porelo",
                        dir.toString())
                .writeTo(sidecar);
        Sidecar.recordId(dir, "abc123abc123");
        final Process helper = new ProcessBuilder("sleep", "60").start();
        try {
            org.fuin.porelo.wire.HelperPid.record(dir.resolve("egress.pid"), helper.toHandle());
            final String state =
                    "{\"id\":\"abc123abc123\",\"pid\":0,\"annotations\":{\""
                            + Sidecar.ANNOTATION
                            + "\":\""
                            + sidecar
                            + "\"}}";

            final int exit =
                    new SupervisorHook()
                            .execute(
                                    new String[] {"createRuntime"},
                                    new ByteArrayInputStream(
                                            state.getBytes(StandardCharsets.UTF_8)),
                                    new PrintStream(
                                            new ByteArrayOutputStream(),
                                            true,
                                            StandardCharsets.UTF_8));

            assertThat(exit).as("the container starts").isZero();
            assertThat(helper.waitFor(500, java.util.concurrent.TimeUnit.MILLISECONDS)).isFalse();
            assertThat(dir.resolve("egress.pid")).exists();
        } finally {
            helper.destroyForcibly();
        }
    }

    @Test
    void aSidecarWithoutItsLimitsLineStillReapsTheTasksHelpersAndSaysWhy(@TempDir final Path dir)
            throws Exception {
        // What a Porelo built before the limits line wrote: every field but that one.
        final Path sidecar = dir.resolve("sidecar.json");
        Files.writeString(
                sidecar,
                new Sidecar(
                                Sidecar.VERSION,
                                "uc",
                                "guarded",
                                dir.resolve("ruleset.nft").toString(),
                                "/usr/bin/porelo",
                                dir.toString())
                        .toJson()
                        .replaceAll(",?\"limits\":\"[^\"]*\"", "")
                        .replace("{,", "{"));
        Sidecar.recordId(dir, "abc123abc123");
        final Process helper = new ProcessBuilder("sleep", "60").start();
        try {
            org.fuin.porelo.wire.HelperPid.record(dir.resolve("reader.pid"), helper.toHandle());
            final String state =
                    "{\"id\":\"abc123abc123\",\"pid\":0,\"annotations\":{\""
                            + Sidecar.ANNOTATION
                            + "\":\""
                            + sidecar
                            + "\"}}";

            final int exit =
                    new SupervisorHook()
                            .execute(
                                    new String[] {"poststop"},
                                    new ByteArrayInputStream(
                                            state.getBytes(StandardCharsets.UTF_8)),
                                    new PrintStream(
                                            new ByteArrayOutputStream(),
                                            true,
                                            StandardCharsets.UTF_8));

            assertThat(exit).as("soft-fail").isZero();
            assertThat(helper.waitFor(10, java.util.concurrent.TimeUnit.SECONDS))
                    .as("the task's helper is reaped without the sidecar's other fields")
                    .isTrue();
            assertThat(dir.resolve("reader.pid")).doesNotExist();
            assertThat(Files.readString(dir.resolve("hooks.log")))
                    .as("the operator reads why, and what to do")
                    .contains("poststop")
                    .contains("'limits' is missing")
                    .contains("started by an older Porelo")
                    .contains("must be recreated");
        } finally {
            helper.destroyForcibly();
        }
    }
}
