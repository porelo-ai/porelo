package org.fuin.porelo.acceptance;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.fuin.porelo.contracts.base.Json;

/**
 * The functions a script asks the daemon with over HTTP on its socket: {@code ask_daemon} for a
 * shell and {@code daemon_python} for the Python a script writes.
 */
final class DaemonCalls {

    private static final String FUNCTIONS = resource("daemon-calls.sh");

    private DaemonCalls() {}

    /**
     * Puts the functions before a script that names one of them.
     *
     * @param script The script, for {@code bash}.
     * @return The script with the functions it calls, or as it was when it calls none.
     */
    static String with(String script) {
        return script.contains("ask_daemon") || script.contains("daemon_python")
                ? FUNCTIONS + script
                : script;
    }

    /**
     * Builds the command of one call.
     *
     * @param seconds How long to wait for the whole answer.
     * @param call The call, as {@code <Contract>/<Method>}.
     * @param request The request's members.
     * @return The command, one line. It prints the answer, or the error's document, on one line.
     */
    static String ask(int seconds, String call, Map<String, ?> request) {
        return "curl -sS --max-time "
                + seconds
                + " --unix-socket \"${XDG_RUNTIME_DIR:-/run/user/$(id -u)}/porelo/porelod.sock\""
                + " -H 'Content-Type: application/json' -w '\\n' --data-binary "
                + Shell.quote(Json.write(request))
                + " http://localhost/"
                + call;
    }

    private static String resource(String name) {
        try (InputStream in = DaemonCalls.class.getResourceAsStream(name)) {
            if (in == null) {
                throw new IllegalStateException("no " + name + " on the classpath");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalStateException(name + " could not be read", ex);
        }
    }
}
