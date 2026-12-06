package org.fuin.porelo.app.vault;

import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.wire.SystemProgram;

/** Asks the host's fixed root service to follow, for the parts that are not a command. */
public final class HostFollow {

    private HostFollow() {}

    /**
     * Asks the host to follow now and waits for its pass, saying nothing: for a start that must
     * work on central's newest main.
     *
     * @param context The machine.
     * @return The host program's exit code, 69 when it could not be asked.
     */
    public static int now(final PoreloContext context) {
        return now(context, SystemProgram::at, SystemProgram::find);
    }

    /**
     * Asks as {@link #now(PoreloContext)} does, with the checks of the programs it names given.
     *
     * @param context The machine.
     * @param taken Checks the host program at its one path.
     * @param found Finds a distribution program by name.
     * @return The host program's exit code, 69 when it could not be asked.
     */
    static int now(
            final PoreloContext context,
            final UnaryOperator<Path> taken,
            final Function<String, Path> found) {
        try {
            final Path host = taken.apply(Path.of("/usr/sbin/porelo-host"));
            final Path sudo = found.apply("sudo");
            return HostGatherRunner.system(
                            context,
                            Command.of(sudo.toString(), "-n", host.toString(), "org", "follow-now")
                                    .in(Path.of("/"))
                                    .withChosenEnvironment(
                                            Map.of("PATH", "/usr/sbin:/usr/bin", "LC_ALL", "C")),
                            Duration.ofMinutes(12))
                    .exitCode();
        } catch (UncheckedIOException | CommandException | HostGatherRefusal ex) {
            return 69;
        }
    }
}
