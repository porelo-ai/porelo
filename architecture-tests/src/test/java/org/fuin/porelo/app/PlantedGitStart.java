package org.fuin.porelo.app;

import org.fuin.porelo.core.process.Command;

/**
 * A source file that starts {@code git}, as no file outside the designated ones may; the process
 * scan is shown to fail on it. It is never run.
 */
final class PlantedGitStart {

    private PlantedGitStart() {}

    static Command status() {
        return Command.of("git", "status");
    }
}
