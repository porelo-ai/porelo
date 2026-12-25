package org.fuin.porelo.daemon;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.stream.Stream;
import org.fuin.porelo.app.kernel.PoreloBinary;
import org.fuin.porelo.app.testsupport.NetworkServicesStandIn;
import org.fuin.porelo.wire.HelperPid;
import org.junit.jupiter.api.extension.AfterAllCallback;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

/**
 * Stands in for the {@code porelo} a start runs as its task's clearance watcher, while a class's
 * tests run: it makes the watcher's socket, records itself as {@link HelperPid#record} would, and
 * waits. Each one is stopped after its test, by the identity it recorded. The task's resolver and
 * proxy is stood in for as well; any other helper fails, so a test sees a start that asks for one.
 */
final class WatcherStandIn implements BeforeAllCallback, AfterEachCallback, AfterAllCallback {

    /** The program, given where each run of it records itself; one nobody stops ends on its own. */
    private static final String PROGRAM =
            """
            #!/bin/sh
            SERVES
            if [ "$1" != shield ] || [ "$2" != watch ]; then
              echo "no stand-in for: $1 $2" >&2
              exit 1
            fi
            pid_file=
            socket=
            while [ $# -gt 0 ]; do
              case "$1" in
                --socket) socket=$2 ;;
                --pid-file) pid_file=$2 ;;
              esac
              shift
            done
            read -r stat < /proc/$$/stat
            set -- ${stat##*) }
            started=$(( $(sed -n 's/^btime //p' /proc/stat) * 1000 + ${20} * 1000 / $(getconf CLK_TCK) ))
            printf '%s %s' $$ "$started" > 'STARTED'/$$
            printf '%s %s' $$ "$started" > "$pid_file"
            : > "$socket"
            exec sleep 300
            """;

    private @org.jspecify.annotations.Nullable Path directory;

    @Override
    public void beforeAll(final ExtensionContext context) throws IOException {
        directory = Files.createTempDirectory("porelo-watcher-");
        final Path started = Files.createDirectory(directory.resolve("started"));
        final Path program =
                Files.writeString(
                        directory.resolve("porelo"),
                        PROGRAM.replace("STARTED", started.toString())
                                .replace("SERVES", NetworkServicesStandIn.serves()));
        Files.setPosixFilePermissions(program, PosixFilePermissions.fromString("rwx------"));
        System.setProperty(PoreloBinary.NAMED, program.toString());
    }

    @Override
    public void afterEach(final ExtensionContext context) throws IOException {
        if (directory == null) {
            return;
        }
        final List<Path> records;
        try (Stream<Path> found = Files.list(directory.resolve("started"))) {
            records = found.toList();
        }
        for (final Path record : records) {
            HelperPid.verified(record).ifPresent(HelperPid::stop);
            Files.delete(record);
        }
    }

    @Override
    public void afterAll(final ExtensionContext context) throws IOException {
        System.clearProperty(PoreloBinary.NAMED);
        if (directory != null) {
            Files.deleteIfExists(directory.resolve("started"));
            Files.deleteIfExists(directory.resolve("porelo"));
            Files.deleteIfExists(directory);
        }
    }
}
