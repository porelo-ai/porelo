package org.fuin.porelo.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Checks, with a real shell and a folder of its own, that records do not pass between worlds. */
class CredentialRecordsTest {

    @Test
    void aRecordOfOneScenarioIsNotSeenByTheNext(@TempDir Path config) throws Exception {
        final Path registry = config.resolve("porelo/credentials.yml");
        Files.createDirectories(registry.getParent());
        Files.writeString(registry, "- id: provider-a-oauth\n");

        run(config, PoreloSteps.FORGET_RECORDS);

        assertThat(registry).as("what an earlier scenario declared").doesNotExist();
    }

    @Test
    void forgettingWithNoRecordsIsNotAnError(@TempDir Path config) throws Exception {
        assertThat(run(config, PoreloSteps.FORGET_RECORDS)).isZero();
    }

    private static int run(Path config, String script) throws Exception {
        final ProcessBuilder command = new ProcessBuilder("sh", "-c", script);
        command.environment().put("XDG_CONFIG_HOME", config.toString());
        final Process process = command.start();
        try {
            assertThat(process.waitFor(10, TimeUnit.SECONDS)).isTrue();
            return process.exitValue();
        } finally {
            process.destroyForcibly();
        }
    }
}
