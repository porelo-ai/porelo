package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.List;
import org.fuin.porelo.build.api.BuildReaderException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** How an installed adapter's {@code describe} mode is read: bounded in time and in size. */
class ForgeAdaptersTest {

    private static final Duration WAIT = Duration.ofSeconds(2);

    @TempDir Path dir;

    private ForgeAdapters adapters() {
        return new ForgeAdapters(List.of(dir));
    }

    private void script(final String name, final String body) throws IOException {
        final Path file = dir.resolve(name);
        Files.writeString(file, "#!/bin/sh\n" + body + "\n");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
    }

    @Test
    void anAdapterThatNeverClosesItsOutputIsGivenUpOnAtTheWait() throws IOException {
        script("silent", "sleep 30");
        final long started = System.nanoTime();

        assertThatThrownBy(() -> adapters().describe("silent", WAIT))
                .isInstanceOf(BuildReaderException.class)
                .hasMessageContaining("did not describe itself in time");
        assertThat(Duration.ofNanos(System.nanoTime() - started))
                .isLessThan(Duration.ofSeconds(10));
    }

    @Test
    void aChildHoldingTheOutputAfterTheAdapterEndedIsGivenUpOnAndEnded() throws Exception {
        final Path pidFile = dir.resolve("child.pid");
        script("forking", "(sleep 30 & echo $! > '" + pidFile + "')");
        final long started = System.nanoTime();

        assertThatThrownBy(() -> adapters().describe("forking", WAIT))
                .isInstanceOf(BuildReaderException.class)
                .hasMessageContaining("did not describe itself in time");
        assertThat(Duration.ofNanos(System.nanoTime() - started))
                .isLessThan(Duration.ofSeconds(10));
        final long child = Long.parseLong(Files.readString(pidFile).strip());
        for (int i = 0;
                i < 50 && ProcessHandle.of(child).map(ProcessHandle::isAlive).orElse(false);
                i++) {
            Thread.sleep(100);
        }
        assertThat(ProcessHandle.of(child).map(ProcessHandle::isAlive).orElse(false))
                .as("the child that held the output is ended")
                .isFalse();
    }

    @Test
    void aDescribeOverTheBoundIsTooLargeNotLate() throws IOException {
        script("large", "head -c 70000 /dev/zero | tr '\\0' 'x'");

        assertThatThrownBy(() -> adapters().describe("large", WAIT))
                .isInstanceOf(BuildReaderException.class)
                .hasMessageContaining("too large")
                .hasMessageNotContaining("in time");
    }
}
