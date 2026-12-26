package org.fuin.porelo.containers;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Runs what is meant for a container with this machine's own shell and tar. */
final class LocalTools {

    static final String LOADER = "ld-linux.so.2";

    private LocalTools() {
        throw new UnsupportedOperationException("Utility class");
    }

    /** Tools of which each named one is there. */
    static CarriedTools carried(final Path folder, final String... names) {
        try {
            Files.createDirectories(folder);
            for (final String each : names) {
                Files.writeString(folder.resolve(each), "");
            }
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        return new CarriedTools(new ContainerPolicy.Carrier(folder, LOADER));
    }

    /** The same command without the loader of a container. */
    static List<String> here(final List<String> command) {
        final List<String> here = new ArrayList<>();
        for (int i = 0; i < command.size(); i++) {
            if (command.get(i).equals(CarriedTools.MOUNT + "/" + LOADER)) {
                i += 3;
                here.add(command.get(i).substring(CarriedTools.MOUNT.length() + 1));
            } else {
                here.add(command.get(i));
            }
        }
        return here;
    }

    /** A program at work, whose end a test can look at. */
    record Local(Process process) implements Transfer {

        static Local of(final List<String> command) {
            try {
                return new Local(new ProcessBuilder(here(command)).start());
            } catch (IOException ex) {
                throw new UncheckedIOException(ex);
            }
        }

        @Override
        public InputStream output() {
            return process.getInputStream();
        }

        @Override
        public InputStream errors() {
            return process.getErrorStream();
        }

        @Override
        public OutputStream input() {
            return process.getOutputStream();
        }

        @Override
        public void endInput() {
            try {
                process.getOutputStream().close();
            } catch (IOException ex) {
                // It has ended.
            }
        }

        @Override
        public int exitCode() throws InterruptedException {
            return process.waitFor();
        }

        @Override
        public void close() {
            process.destroyForcibly();
        }
    }
}
