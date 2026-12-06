package org.fuin.porelo.build.api.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The suite's {@code describe} mode is read within a wait, whatever the adapter does. */
class AdapterDescribeContractTimeoutTest {

    private static final Duration WAIT = Duration.ofSeconds(2);

    @TempDir Path directory;

    @Test
    void anAdapterThatNeverClosesItsOutputIsReportedWithinTheWait() throws IOException {
        final Path adapter = script("sleep 30");
        final long started = System.nanoTime();

        assertThatThrownBy(() -> AdapterDescribeContract.printed(adapter, WAIT))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("in time");
        assertThat(Duration.ofNanos(System.nanoTime() - started))
                .isLessThan(Duration.ofSeconds(10));
    }

    @Test
    void aDescribeOverTheBoundIsTooLargeNotLate() throws IOException {
        final Path adapter = script("head -c 70000 /dev/zero | tr '\\0' 'x'");

        assertThatThrownBy(() -> AdapterDescribeContract.printed(adapter, WAIT))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("too large")
                .hasMessageNotContaining("in time");
    }

    private Path script(final String body) throws IOException {
        final Path file = directory.resolve("adapter-" + System.nanoTime());
        Files.writeString(file, "#!/bin/sh\n" + body + "\n");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
        return file;
    }
}
