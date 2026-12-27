package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import org.fuin.porelo.wire.HelperPid;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The one wait for a helper of a task. Harm: a start gives up on a helper that is only slow, or
 * waits out the patience for one that ended.
 */
class HelperWaitTest {

    @TempDir private Path dir;

    private Process helper;

    @AfterEach
    void endTheHelper() {
        helper.destroyForcibly();
    }

    @Test
    void aTokenIsReturnedOnceTheHelperWroteIt() throws IOException {
        final Path token = dir.resolve("token");

        assertThat(begun("sleep 1; echo invented > '" + token + "'; exec sleep 60").token(token))
                .isEqualTo("invented");
    }

    @Test
    void whatAHelperBroughtAboutRightBeforeItEndedIsThere() throws Exception {
        final Path token = dir.resolve("token");
        final HelperWait wait = begun("echo invented > '" + token + "'");
        helper.waitFor();

        assertThat(wait.token(token)).isEqualTo("invented");
    }

    @Test
    void aHelperThatEndedIsNotWaitedForAndItsExitCodeIsSaid() throws IOException {
        final long before = System.nanoTime();
        final HelperWait wait = begun("exit 3");

        assertThat(wait.token(dir.resolve("token"))).isNull();
        assertThat(Duration.ofNanos(System.nanoTime() - before))
                .as("far less than the patience")
                .isLessThan(Duration.ofSeconds(20));
        assertThat(wait.failed("it did not come up"))
                .isEqualTo("it did not come up: it ended with exit code 3");
    }

    @Test
    void aHelperThatStillRunsIsSaidToWithTheSettingThatGivesItLonger() throws IOException {
        assertThat(begun("exec sleep 60").failed("it did not come up"))
                .matches(
                        "it did not come up: it still ran after \\d+ seconds; on a slow machine set"
                                + " 'limits\\.machines' higher");
    }

    @Test
    void aHelperIsRecordedOnlyByItsOwnRecord() throws IOException {
        final Path pid = dir.resolve("helper.pid");
        final HelperWait wait = begun("exec sleep 60");
        HelperPid.record(pid, helper.toHandle());

        assertThat(wait.recorded(pid)).isTrue();

        helper.destroyForcibly().onExit().join();
        assertThat(wait.recorded(pid)).as("once it ended").isFalse();
    }

    private HelperWait begun(final String script) throws IOException {
        helper = new ProcessBuilder("/bin/sh", "-c", script).start();
        return new HelperWait(helper, LimitFactors.DEFAULT);
    }
}
