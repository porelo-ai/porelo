package org.fuin.porelo.app.task;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandRunner;
import org.jspecify.annotations.Nullable;

/**
 * Which boot of the machine this is, and whether it is going down: a shutdown ends a run's client
 * and its agent, and neither's exit code tells that from a run that ended.
 */
final class MachineBoot {

    private static final Path BOOT = Path.of("/proc/sys/kernel/random/boot_id");

    private static final String STOPPING = "stopping";

    /** What a manager that is there and not going down answers. */
    private static final Set<String> UP =
            Set.of("initializing", "starting", "running", "degraded", "maintenance");

    private MachineBoot() {}

    /**
     * Returns the boot the machine is in.
     *
     * @return Its id, or {@code null} when it cannot be read.
     */
    static @Nullable String current() {
        // A stream: the file reports no size.
        try (InputStream in = Files.newInputStream(BOOT)) {
            final String boot = new String(in.readNBytes(64), StandardCharsets.US_ASCII).strip();
            return boot.matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}") ? boot : null;
        } catch (IOException ex) {
            return null;
        }
    }

    /**
     * Says whether the machine, or this account's part of it, is going down.
     *
     * @param runner Asks the service manager.
     * @return {@code true} when it says so, {@code false} when it says otherwise, {@code null} when
     *     it cannot be asked.
     */
    static @Nullable Boolean goingDown(CommandRunner runner) {
        final String machine = asked(runner, Command.of("systemctl", "is-system-running"));
        if (STOPPING.equals(machine)
                || STOPPING.equals(
                        asked(runner, Command.of("systemctl", "--user", "is-system-running")))) {
            return Boolean.TRUE;
        }
        return UP.contains(machine) ? Boolean.FALSE : null;
    }

    /**
     * Says whether a run's client ended because the machine goes down.
     *
     * @param runner Asks the service manager.
     * @param state The task's state directory.
     * @param code The exit code its waiter saw.
     * @param kept The exit code the client kept, or {@code null} when it kept none.
     * @return Whether it is the machine that goes down; where that cannot be asked, whether a
     *     signal ended the client itself, as a shutdown does.
     */
    static boolean endedByShutdown(
            CommandRunner runner, Path state, int code, @Nullable Integer kept) {
        final Boolean down = goingDown(runner);
        return down != null ? down : kept == null && code >= 128 && Files.isDirectory(state);
    }

    private static String asked(CommandRunner runner, Command command) {
        try {
            // Its exit code says only whether all is well; its word is the answer.
            return runner.run(command).trimmedOutput();
        } catch (CommandException ex) {
            return "";
        }
    }
}
