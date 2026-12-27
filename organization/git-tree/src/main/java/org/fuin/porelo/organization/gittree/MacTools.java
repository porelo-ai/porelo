package org.fuin.porelo.organization.gittree;

import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandRunner;

/** Apple's command line tools, which bring the git of macOS. */
final class MacTools {

    private MacTools() {}

    /**
     * Tells whether the tools are not installed. Asked of xcode-select, which opens no window where
     * git itself would.
     *
     * @param runner Runs it.
     * @return Whether they are missing, or cannot be asked for.
     */
    static boolean missing(final CommandRunner runner) {
        try {
            return !runner.run(Command.of("/usr/bin/xcode-select", "-p")).successful();
        } catch (final CommandException ex) {
            return true;
        }
    }
}
