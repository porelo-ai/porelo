package org.fuin.porelo.app;

import java.nio.file.Path;
import java.util.Map;
import picocli.CommandLine;

/** Runs one of the two connect commands on this process's own standard input and output. */
public final class RelayChild {

    private RelayChild() {}

    /**
     * Entry point.
     *
     * @param args The command, {@code daemon} or {@code service}, and the socket.
     */
    public static void main(String[] args) {
        final Path socket = Path.of(args[1]);
        if ("daemon".equals(args[0])) {
            System.exit(
                    new CommandLine(new DaemonConnectCommand())
                            .execute("--socket", socket.toString()));
        }
        final ServiceConnectCommand service =
                new ServiceConnectCommand(
                        () -> Map.of("served", socket),
                        Map::of,
                        // Everything reads as root's, as on a host.
                        path ->
                                path.equals(socket)
                                        ? Map.of("uid", 0, "mode", 0140755)
                                        : Map.of("uid", 0, "mode", 040755),
                        () -> 0,
                        System.in,
                        System.out);
        System.exit(new CommandLine(service).execute("served"));
    }
}
