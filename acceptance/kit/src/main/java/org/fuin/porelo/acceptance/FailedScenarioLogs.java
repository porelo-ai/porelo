package org.fuin.porelo.acceptance;

import io.cucumber.java.After;
import io.cucumber.java.Before;
import io.cucumber.java.Scenario;
import java.io.IOException;
import java.time.Instant;
import org.fuin.porelo.machines.Ssh;

/**
 * Prints the helper logs of the account's task run directories when a scenario failed, before the
 * tasks are removed: a start that fails names its gate's log by a path on the machine, which a
 * build's output does not otherwise carry, so the helper's own reason would be lost with the run.
 *
 * <p>Beside the logs, each task's porelo-mcp is shown as it stands (its ready line, its record and
 * whether the process its pid file names still runs), and porelod's journal since the scenario
 * began: a call to a task's own endpoint that hangs passes the task's gateway, porelo-mcp and the
 * daemon, and only the three together name the part where it stopped.
 */
public final class FailedScenarioLogs {

    /** Before every other hook, which runs at Cucumber's default order or lower. */
    static final int ORDER = 20000;

    /** How many of a log's last lines are printed. */
    static final int LINES = 80;

    /** A run directory counts when one of its logs changed within these minutes. */
    static final int MINUTES = 30;

    /** How many of the daemons' journal lines are printed. */
    static final int JOURNAL_LINES = 200;

    /** Taken off the scenario's start for the journal, for a machine whose clock runs behind. */
    static final int CLOCK_MARGIN_SECONDS = 120;

    /** The daemons whose journal is printed: the account's own, and a scenario's own. */
    static final java.util.List<String> UNITS =
            java.util.List.of("porelod.service", PoreloSteps.UNIT + ".service");

    private final World world;

    private Instant began = Instant.now();

    /**
     * Constructor.
     *
     * @param world The scenario's world.
     */
    public FailedScenarioLogs(final World world) {
        this.world = world;
    }

    /** Notes when the scenario began, which the journal is printed from. */
    @Before(order = 0)
    public void noteTheStart() {
        began = Instant.now();
    }

    /**
     * Prints, for a failed scenario, the last lines of each log in the account's run directories
     * that changed recently, each task's porelo-mcp as it stands, and the daemons' journal and the
     * steps Porelo's programs wrote since the scenario began. Best effort: a machine that cannot be
     * asked leaves the reason as it was.
     *
     * @param scenario The scenario that ended.
     */
    @After(order = ORDER)
    public void printTheRunLogsOfAFailedScenario(final Scenario scenario) {
        if (!scenario.isFailed()) {
            return;
        }
        try {
            final Ssh.Output logs =
                    world.machine()
                            .run(
                                    command()
                                            + "; "
                                            + journalCommand(
                                                    began.getEpochSecond() - CLOCK_MARGIN_SECONDS)
                                            + "; "
                                            + stepsCommand(
                                                    began.getEpochSecond() - CLOCK_MARGIN_SECONDS));
            System.out.println(shown(world, scenario.getName(), logs.all()));
        } catch (final IOException | RuntimeException ex) {
            System.out.println("the helper logs could not be read: " + ex.getMessage());
        }
    }

    /**
     * The block a failed scenario's output carries, with every secret the scenario knows replaced
     * by its name: a daemon's journal and porelo-mcp's record are free text.
     *
     * @param world The scenario's world, which knows its secrets.
     * @param scenario The scenario's name.
     * @param said What the machine printed.
     * @return The block.
     */
    static String shown(final World world, final String scenario, final String said) {
        return "== helper logs of the failed scenario '"
                + scenario
                + "' ==\n"
                + world.redact(said.strip())
                + "\n== end of the helper logs ==";
    }

    /**
     * The command that prints the logs: each run directory under the account's runtime directory,
     * and in it each log changed within {@link #MINUTES} minutes, its last {@link #LINES} lines;
     * then, for each run directory whose porelo-mcp left a trace, its ready line, its record and
     * whether the process its pid file names still runs.
     *
     * @return The command.
     */
    static String command() {
        return ("run=\"${XDG_RUNTIME_DIR:-/run/user/$(id -u)}/porelo\"; "
                        + "find \"$run\" -mindepth 2 -maxdepth 2 -type f -name '*.log' -mmin -%d"
                        + " 2>/dev/null | sort | while IFS= read -r log; do"
                        + " echo \"-- $log\"; tail -n %d -- \"$log\"; done; "
                        + "find \"$run\" -mindepth 2 -maxdepth 2 -type f"
                        + " \\( -name mcp.pid -o -name mcp.out -o -name mcp.json \\)"
                        + " -exec dirname {} \\; 2>/dev/null | sort -u | while IFS= read -r dir; do"
                        + " echo \"-- $dir porelo-mcp\";"
                        + " for f in mcp.out mcp.json; do [ -f \"$dir/$f\" ] && { echo \"$f:\";"
                        + " tail -n %d -- \"$dir/$f\"; }; done;"
                        + " if [ -f \"$dir/mcp.pid\" ]; then pid=$(cut -d' ' -f1 \"$dir/mcp.pid\");"
                        + " if [ -n \"$pid\" ] && kill -0 \"$pid\" 2>/dev/null; then"
                        + " echo \"running: $pid\"; ps -o stat=,etime=,args= -p \"$pid\" 2>/dev/null;"
                        + " else echo \"gone: $pid\"; fi;"
                        + " else echo \"no pid file\"; fi; done")
                .formatted(MINUTES, LINES, LINES);
    }

    /**
     * The command that prints the daemons' journal since a time: the account's porelod and a
     * scenario's own, their last {@link #JOURNAL_LINES} lines, or that the machine keeps none.
     *
     * @param since The first second, since the epoch.
     * @return The command.
     */
    static String journalCommand(final long since) {
        final StringBuilder units = new StringBuilder();
        for (final String unit : UNITS) {
            units.append(" -u ").append(unit);
        }
        return ("echo \"-- journal of%s since @%d\"; "
                        + "if command -v journalctl >/dev/null 2>&1; then"
                        + " journalctl --user%s --since @%d -n %d --no-pager -o short-iso-precise"
                        + " 2>&1; else echo \"no journalctl on this machine\"; fi")
                .formatted(
                        units.toString().replace(" -u ", " "), since, units, since, JOURNAL_LINES);
    }

    /**
     * The command that prints the steps every {@code porelo} and {@code porelod} of the account
     * wrote since a time. Asked for on its own: beside the units, the journal would show only what
     * is of both, and a command's lines are of no unit.
     *
     * @param since The first second, since the epoch.
     * @return The command.
     */
    static String stepsCommand(final long since) {
        return ("echo \"-- steps since @%d\"; "
                        + "if command -v journalctl >/dev/null 2>&1; then"
                        + " journalctl --user -t porelo-steps --since @%d -n %d --no-pager -o cat"
                        + " 2>&1; else echo \"no journalctl on this machine\"; fi")
                .formatted(since, since, JOURNAL_LINES);
    }
}
