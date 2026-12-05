package org.fuin.porelo.app.gate;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ScannerImportWorkerTest {
    private static final String REPORT =
            "{\"version\":\"2.1.0\",\"runs\":[{\"invocations\":[{\"executionSuccessful\":true}],\"results\":[]}]}";

    @Test
    void pagesThatReachTheParentEndTheWorkerWithSuccess() {
        final var pages = new ByteArrayOutputStream();
        final var error = new ByteArrayOutputStream();

        final int exit = serve(new PrintStream(pages, true, StandardCharsets.UTF_8), error);

        assertThat(exit).isZero();
        assertThat(pages.size()).isPositive();
        assertThat(error.size()).isZero();
    }

    @Test
    void aPageThePrintStreamFailedToWriteEndsTheWorkerAsAnOutputFailure() {
        // A PrintStream swallows the failed write and only remembers it.
        final var broken =
                new PrintStream(
                        new OutputStream() {
                            @Override
                            public void write(int value) throws IOException {
                                throw new IOException("parent closed the pipe");
                            }
                        },
                        false,
                        StandardCharsets.UTF_8);
        final var error = new ByteArrayOutputStream();

        final int exit = serve(broken, error);

        assertThat(exit).isEqualTo(70);
        assertThat(error.toString(StandardCharsets.UTF_8).strip()).isEqualTo("output");
    }

    private static int serve(PrintStream output, ByteArrayOutputStream error) {
        return ScannerImportWorker.serve(
                new String[] {
                    ScannerImportWorker.MODE,
                    "--import",
                    UUID.randomUUID().toString(),
                    "--scanner",
                    "worker-test",
                    "--repository",
                    "urn:porelo:repository:project:repository",
                    "--head",
                    "a".repeat(40),
                    "--root",
                    "/verified/repository",
                    "--protocol",
                    "1"
                },
                new ByteArrayInputStream(REPORT.getBytes(StandardCharsets.UTF_8)),
                output,
                new PrintStream(error, true, StandardCharsets.UTF_8));
    }
}
