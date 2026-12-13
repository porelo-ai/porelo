package org.fuin.porelo.acceptance;

/**
 * What the kit takes from the machine the moment a call to a task's own endpoint comes back without
 * an answer: the call passes the task's relay and gateway, porelo-mcp and porelod, and a hang that
 * is over by the time the scenario's logs are read names none of them.
 *
 * <p>porelod's image is built with thread dumps on {@code SIGQUIT}, which print its threads into
 * its journal and leave it running, so it is sent that signal. porelo-mcp's image is not, and there
 * {@code SIGQUIT} would end the process to be looked at: it is never signalled, only looked at from
 * outside (its threads with their state and kernel wait channel, its sockets). Each look is bounded
 * in time, so a machine that hangs too does not hold the failing scenario.
 */
final class EndpointHang {

    /** The HTTP status curl prints when no answer came. */
    static final String NO_ANSWER = "000";

    /** How many of porelod's journal lines follow its thread dump. */
    static final int JOURNAL_LINES = 400;

    private EndpointHang() {}

    /**
     * Whether a call printed no HTTP status of an answer: curl's {@code 000}, or nothing at all
     * when the call was ended from outside.
     *
     * @param said What the call printed, its HTTP status on the last line.
     * @return Whether no answer came.
     */
    static boolean unanswered(final String said) {
        final String trimmed = said.stripTrailing();
        final String status = trimmed.substring(trimmed.lastIndexOf('\n') + 1).strip();
        return status.isEmpty() || NO_ANSWER.equals(status);
    }

    /**
     * The command that takes the picture for one task: porelod's threads (by {@code SIGQUIT}, into
     * its journal, then that journal's newest lines), porelo-mcp's threads and process state, and
     * the sockets of the path from the task's gateway to porelo-mcp.
     *
     * @param container The calling task's container, a checked name.
     * @return The command.
     */
    static String command(final String container) {
        if (!ScenarioTasks.isName(container)) {
            throw new IllegalArgumentException("not a task's container: " + container);
        }
        return ("c=%s; run=\"${XDG_RUNTIME_DIR:-/run/user/$(id -u)}/porelo\"; dir=\"$run/$c\"; "
                        + "echo \"== an endpoint call of $c had no answer: the path as it stands ==\"; "
                        + "since=$(date +%%s); "
                        + "for unit in %s; do"
                        + " pid=$(timeout 10 systemctl --user show -p MainPID --value \"$unit\" 2>/dev/null);"
                        + " case \"$pid\" in ''|0) continue ;; esac;"
                        + " echo \"-- $unit, pid $pid\"; timeout 10 ps -o pid=,stat=,etime=,nlwp= -p \"$pid\";"
                        + " kill -QUIT \"$pid\" && echo \"thread dump asked\"; done; "
                        + "echo \"-- porelo-mcp of $c\"; "
                        + "if [ -f \"$dir/mcp.pid\" ]; then mcp=$(cut -d' ' -f1 \"$dir/mcp.pid\");"
                        + " if [ -n \"$mcp\" ] && kill -0 \"$mcp\" 2>/dev/null; then"
                        + " timeout 10 ps -L -o tid=,stat=,wchan:32=,comm= -p \"$mcp\";"
                        + " echo \"sockets open: $(ls -l /proc/$mcp/fd 2>/dev/null | grep -c socket:)\";"
                        + " else echo \"gone: $mcp\"; fi;"
                        + " else echo \"no pid file\"; fi; "
                        + "echo \"-- sockets on the path\"; "
                        + "if command -v ss >/dev/null 2>&1; then"
                        + " timeout 10 ss -xap 2>/dev/null | grep -F -e \"$c\" -e \"/mcp/\" | head -n 60;"
                        + " timeout 10 ss -tanp 2>/dev/null | grep -F -e porelo -e podman | head -n 60;"
                        + " else echo \"no ss on this machine\"; fi; "
                        + "sleep 2; "
                        + "if command -v journalctl >/dev/null 2>&1; then"
                        + " echo \"-- porelod's journal since the dump\";"
                        + " timeout 20 journalctl --user%s --since @$since -n %d --no-pager -o cat 2>&1;"
                        + " fi; "
                        + "echo \"== end of the path ==\"")
                .formatted(
                        container,
                        String.join(" ", FailedScenarioLogs.UNITS),
                        units(),
                        JOURNAL_LINES);
    }

    private static String units() {
        final StringBuilder units = new StringBuilder();
        for (final String unit : FailedScenarioLogs.UNITS) {
            units.append(" -u ").append(unit);
        }
        return units.toString();
    }
}
