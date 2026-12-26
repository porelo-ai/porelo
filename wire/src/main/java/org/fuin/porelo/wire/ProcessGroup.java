package org.fuin.porelo.wire;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Starts a program as the leader of a process group of its own, so that what it leaves running is
 * ended with it, also once nothing says any more who started it.
 */
public final class ProcessGroup {

    private static final Path SETSID = Path.of("/usr/bin/setsid");

    /** macOS has no setsid; its perl makes the group and becomes the program, the id kept. */
    private static final List<String> PERL =
            List.of(
                    "/usr/bin/perl",
                    "-e",
                    "setpgrp(0, 0) or die \"no process group: $!\\n\";"
                            + " exec { $ARGV[0] } @ARGV or die \"$ARGV[0] does not start: $!\\n\";");

    private ProcessGroup() {}

    /**
     * Returns a command that runs as the leader of a group, where the system has a way to.
     *
     * @param command The program and its arguments.
     * @return The command to start; on Windows the same one, since a job holds what it starts.
     */
    public static List<String> leading(final List<String> command) {
        return leading(command, HostSystem.current());
    }

    /** Takes the system, for a test. */
    static List<String> leading(final List<String> command, final HostSystem system) {
        final List<String> all = new ArrayList<>();
        if (system == HostSystem.MACOS) {
            all.addAll(PERL);
        } else if (system == HostSystem.LINUX && Files.isExecutable(SETSID)) {
            all.add(SETSID.toString());
        }
        all.addAll(command);
        return all;
    }

    /**
     * Ends every process of a group.
     *
     * @param leader The process id of its leader, which may have ended.
     */
    public static void end(final long leader) {
        try {
            new ProcessBuilder("kill", "-KILL", "--", "-" + leader)
                    .redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .start()
                    .waitFor(2, TimeUnit.SECONDS);
        } catch (IOException ex) {
            // Nothing more can be done; the process itself was ended.
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}
