package org.fuin.porelo.legs;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Holds the leg's machine time and the workflow's limits together: a machine held for less than its
 * step may run is deleted by the hourly sweep of everyone's servers while its suite still runs, and
 * a job no longer than its step leaves no time for the clean-up that deletes what the run created.
 */
class LegTimeLimitTest {

    private static final Path WORKFLOW =
            Path.of("../..").toAbsolutePath().normalize().resolve(".github/workflows/build.yml");

    /** The job that runs the legs: its own limit, then the leg step's. */
    private static final Pattern LIMITS =
            Pattern.compile(
                    "(?s)\\n    legs:\\n.*?\\n        timeout-minutes: (\\d+)\\n"
                            + ".*?- name: Build, install and run the acceptance suite on [^\\n]*\\n"
                            + "              timeout-minutes: (\\d+)\\n");

    @Test
    void theMachineIsHeldAsLongAsTheStepMayRun() throws IOException {
        final Matcher limits = limits();

        assertThat(Long.parseLong(limits.group(2)))
                .as("build.yml's leg step limit, in minutes")
                .isEqualTo(Main.TIME_LIMIT.toMinutes());
    }

    @Test
    void theJobLeavesTheCleanUpItsTimeAfterTheStep() throws IOException {
        final Matcher limits = limits();

        assertThat(Long.parseLong(limits.group(1)))
                .as("the legs job's limit; the clean-up took up to two minutes")
                .isGreaterThanOrEqualTo(Long.parseLong(limits.group(2)) + 10);
    }

    private static Matcher limits() throws IOException {
        final Matcher limits = LIMITS.matcher(Files.readString(WORKFLOW));
        assertThat(limits.find()).as("the legs job and its leg step in " + WORKFLOW).isTrue();
        return limits;
    }
}
