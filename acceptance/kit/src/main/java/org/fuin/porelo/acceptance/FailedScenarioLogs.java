package org.fuin.porelo.acceptance;

import io.cucumber.java.After;
import io.cucumber.java.Scenario;
import java.io.IOException;
import org.fuin.porelo.machines.Ssh;

/**
 * Prints the helper logs of the account's task run directories when a scenario failed, before the
 * tasks are removed: a start that fails names its gate's log by a path on the machine, which a
 * build's output does not otherwise carry, so the helper's own reason would be lost with the run.
 */
public final class FailedScenarioLogs {

    /** Before every other hook, which runs at Cucumber's default order or lower. */
    static final int ORDER = 20000;

    /** How many of a log's last lines are printed. */
    static final int LINES = 80;

    /** A run directory counts when one of its logs changed within these minutes. */
    static final int MINUTES = 30;

    private final World world;

    /**
     * Constructor.
     *
     * @param world The scenario's world.
     */
    public FailedScenarioLogs(final World world) {
        this.world = world;
    }

    /**
     * Prints, for a failed scenario, the last lines of each log in the account's run directories
     * that changed recently. Best effort: a machine that cannot be asked leaves the reason as it
     * was.
     *
     * @param scenario The scenario that ended.
     */
    @After(order = ORDER)
    public void printTheRunLogsOfAFailedScenario(final Scenario scenario) {
        if (!scenario.isFailed()) {
            return;
        }
        try {
            final Ssh.Output logs = world.machine().run(command());
            System.out.println(
                    "== helper logs of the failed scenario '" + scenario.getName() + "' ==");
            System.out.println(logs.all().strip());
            System.out.println("== end of the helper logs ==");
        } catch (final IOException | RuntimeException ex) {
            System.out.println("the helper logs could not be read: " + ex.getMessage());
        }
    }

    /**
     * The command that prints the logs: each run directory under the account's runtime directory,
     * and in it each log changed within {@link #MINUTES} minutes, its last {@link #LINES} lines.
     *
     * @return The command.
     */
    static String command() {
        return ("run=\"${XDG_RUNTIME_DIR:-/run/user/$(id -u)}/porelo\"; "
                        + "find \"$run\" -mindepth 2 -maxdepth 2 -type f -name '*.log' -mmin -%d"
                        + " 2>/dev/null | sort | while IFS= read -r log; do"
                        + " echo \"-- $log\"; tail -n %d -- \"$log\"; done")
                .formatted(MINUTES, LINES);
    }
}
