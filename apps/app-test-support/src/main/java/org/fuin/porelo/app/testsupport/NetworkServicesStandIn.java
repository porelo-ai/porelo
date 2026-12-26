package org.fuin.porelo.app.testsupport;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.stream.Stream;
import org.fuin.porelo.app.account.PoreloBinary;
import org.fuin.porelo.wire.HelperPid;
import org.fuin.porelo.wire.HostSystem;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

/**
 * Stands in for the {@code porelo} a start runs as its task's resolver and proxy and as what holds
 * their ports, without which no task starts: it records itself as {@link HelperPid#record} would,
 * and waits. Each one is stopped after its test, by the identity it recorded. Every other helper
 * fails, as it does where no {@code porelo} is found.
 *
 * <p>A test that names a program of its own keeps it.
 */
public final class NetworkServicesStandIn implements BeforeEachCallback, AfterEachCallback {

    /**
     * What a stand-in program does when it is asked for a task's resolver and proxy, with {@code
     * STARTED} for the directory each run records itself in; one nobody stops ends on its own.
     */
    private static final String SERVES =
            """
            if [ "$1 $2" = 'shield serve' ] || [ "$1 $2" = 'shield hold' ]; then
              while [ $# -gt 1 ]; do
                if [ "$1" = --pid-file ]; then pid_file=$2; fi
                shift
              done
              read -r stat < /proc/$$/stat
              set -- ${stat##*) }
              started=${20}
              printf '%s %s' $$ "$started" > 'STARTED'/$$
              printf '%s %s' $$ "$started" > "$pid_file.new"
              mv "$pid_file.new" "$pid_file"
              exec sleep 300
            fi
            """;

    private static @org.jspecify.annotations.Nullable Path directory;

    /** Creates the automatically discovered stand-in. */
    public NetworkServicesStandIn() {}

    /**
     * Returns what a test's own stand-in program begins with, so that its tasks start.
     *
     * @return Shell lines.
     */
    public static String serves() {
        return SERVES.replace("STARTED", directory().resolve("started").toString());
    }

    /**
     * Returns the command a task's record holds for its resolver and proxy, on ports nothing
     * listens on, for a test that brings a task back.
     *
     * @param state The task's state directory.
     * @return The command, which runs this stand-in.
     * @throws IOException If no port is free.
     */
    public static List<String> recorded(final Path state) throws IOException {
        final InetAddress loopback = InetAddress.getLoopbackAddress();
        try (ServerSocket resolver = new ServerSocket(0, 1, loopback);
                ServerSocket lookup = new ServerSocket(0, 1, loopback);
                ServerSocket http = new ServerSocket(0, 1, loopback);
                ServerSocket https = new ServerSocket(0, 1, loopback)) {
            return List.of(
                    program(),
                    "shield",
                    "serve",
                    "--pid-file",
                    state.resolve("egress.pid").toString(),
                    "--resolver-port",
                    String.valueOf(resolver.getLocalPort()),
                    "--lookup-port",
                    String.valueOf(lookup.getLocalPort()),
                    "--http-port",
                    String.valueOf(http.getLocalPort()),
                    "--https-port",
                    String.valueOf(https.getLocalPort()));
        }
    }

    private static synchronized Path directory() {
        Path made = directory;
        if (made == null) {
            try {
                made = Files.createTempDirectory("porelo-network-");
                Files.createDirectory(made.resolve("started"));
                directory = made;
                final Path program =
                        Files.writeString(
                                made.resolve("porelo"),
                                "#!/bin/sh\n"
                                        + serves()
                                        + "echo \"no stand-in for: $1 $2\" >&2\nexit 127\n");
                if (HostSystem.current() != HostSystem.WINDOWS) {
                    Files.setPosixFilePermissions(
                            program, PosixFilePermissions.fromString("rwx------"));
                }
                // In the reverse order: the directory last.
                made.toFile().deleteOnExit();
                made.resolve("started").toFile().deleteOnExit();
                program.toFile().deleteOnExit();
            } catch (IOException ex) {
                throw new UncheckedIOException(ex);
            }
        }
        return made;
    }

    @Override
    public void beforeEach(final ExtensionContext context) {
        if (System.getProperty(PoreloBinary.NAMED) == null) {
            System.setProperty(PoreloBinary.NAMED, program());
        }
    }

    private static String program() {
        return directory().resolve("porelo").toString();
    }

    @Override
    public void afterEach(final ExtensionContext context) throws IOException {
        if (program().equals(System.getProperty(PoreloBinary.NAMED))) {
            System.clearProperty(PoreloBinary.NAMED);
        }
        final List<Path> records;
        try (Stream<Path> found = Files.list(directory().resolve("started"))) {
            records = found.toList();
        }
        for (final Path record : records) {
            HelperPid.verified(record).ifPresent(HelperPid::stop);
            Files.delete(record);
        }
    }
}
