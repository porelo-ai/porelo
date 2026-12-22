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

    private static final String ANSWER =
            "{\"adapter\":\"acme\",\"services\":[{\"name\":\"review\",\"contract\":\"Review\","
                    + "\"version\":\"2.0\",\"functions\":[\"read\"],\"credentialKinds\":[\"token\"]}]}";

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
    void aChildThatHoldsTheOutputAfterTheAdapterEndedIsReportedAndEnded() throws Exception {
        final Path pidFile = directory.resolve("child.pid");
        final Path pidWriting = directory.resolve("child.pid.tmp");
        // The holder is in place, holding the output, before the adapter ends.
        final Path adapter =
                script(
                        "sh -c 'echo $$ > \""
                                + pidWriting
                                + "\"; mv \""
                                + pidWriting
                                + "\" \""
                                + pidFile
                                + "\"; while :; do sleep 1; done' &\n"
                                + "while [ ! -s '"
                                + pidFile
                                + "' ]; do sleep 0.05; done");
        final long started = System.nanoTime();

        assertThatThrownBy(() -> AdapterDescribeContract.printed(adapter, WAIT))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("in time");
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
    void aDescribeAChildWritesAfterTheAdapterEndedIsRead() throws IOException {
        final Path adapter = script("(sleep 0.2; cat <<'EOF'\n" + ANSWER + "\nEOF\n) &\nexit 0");

        assertThat(AdapterDescribeContract.printed(adapter, WAIT).adapter()).isEqualTo("acme");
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
