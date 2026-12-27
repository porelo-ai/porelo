package org.fuin.porelo.core.process;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

/** Harm: a private key offered on a pipe is read by another program, or never by the right one. */
@EnabledOnOs(OS.WINDOWS)
class OfferedPipeTest {

    private static final byte[] OFFERED =
            "a private key, \0 and more".getBytes(StandardCharsets.UTF_8);

    /** A program that opens the pipe and prints what it read, in hexadecimal. */
    public static final class Reader {

        private Reader() {}

        public static void main(final String[] args) throws IOException {
            try (FileInputStream pipe = new FileInputStream(args[0])) {
                System.out.print(HexFormat.of().formatHex(pipe.readAllBytes()));
            }
        }
    }

    private static Process reader(final String name) throws IOException {
        return new ProcessBuilder(
                        Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                        "-cp",
                        System.getProperty("java.class.path"),
                        Reader.class.getName(),
                        name)
                .redirectErrorStream(true)
                .start();
    }

    private static long opener(final OfferedPipe pipe) throws Exception {
        for (int looks = 0; looks < 500; looks++) {
            final long opener = pipe.opener();
            if (opener != 0) {
                return opener;
            }
            Thread.sleep(20);
        }
        return 0;
    }

    private static String said(final Process process) throws Exception {
        return new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    }

    @Test
    void theBytesReachTheProgramThatOpenedItWhichIsTold() throws Exception {
        try (OfferedPipe pipe = OfferedPipe.open(1024)) {
            assertThat(pipe.opener()).as("nobody yet, and nothing waits").isZero();
            final Process first = reader(pipe.name());
            try {
                assertThat(opener(pipe)).isEqualTo(first.pid());

                pipe.give(OFFERED);

                assertThat(said(first)).isEqualTo(HexFormat.of().formatHex(OFFERED));
            } finally {
                first.destroyForcibly();
            }
        }
    }

    @Test
    void aSecondProgramDoesNotGetIntoAnOpenPipe() throws Exception {
        try (OfferedPipe pipe = OfferedPipe.open(1024)) {
            final Process first = reader(pipe.name());
            try {
                assertThat(opener(pipe)).isEqualTo(first.pid());
                final Process second = reader(pipe.name());

                assertThat(said(second)).contains("Exception");
                assertThat(second.waitFor()).isNotZero();
                assertThat(pipe.opener()).as("still the first").isEqualTo(first.pid());
            } finally {
                first.destroyForcibly();
            }
        }
    }

    @Test
    void aPipeClosedBeforeAnythingIsGivenHoldsNothing() throws Exception {
        final Process first;
        try (OfferedPipe pipe = OfferedPipe.open(1024)) {
            first = reader(pipe.name());
            assertThat(opener(pipe)).isEqualTo(first.pid());
        }

        assertThat(said(first)).doesNotContain(HexFormat.of().formatHex(OFFERED));
    }
}
