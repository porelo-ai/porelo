package org.fuin.porelo.acceptance;

/** The functions the kit puts before a scenario's script that names them. */
final class ScriptFunctions {

    /**
     * Prints the line of a project block that asks for the run's runtime, or nothing where the run
     * asks for none: for a script that writes a project's file itself.
     */
    static final String PROJECT_RUNTIME = "project_runtime";

    /**
     * Prints the command line of each program in a container, read inside it: {@code podman top}
     * sees none of a container under gVisor.
     */
    static final String PROGRAMS_OF = "programs_of";

    /**
     * Says whether a container runs under the run's runtime: for a script that makes a task and
     * removes it again, which {@link TaskRuntime} therefore never sees.
     */
    static final String RUNTIME_HELD = "runtime_held";

    private static final String PROGRAMS =
            PROGRAMS_OF
                    + "() { podman exec --user root \"$1\" sh -c"
                    + " 'for p in /proc/[0-9]*; do tr \"\\0\" \" \" < \"$p/cmdline\"; echo; done'"
                    + " 2>/dev/null; }\n";

    private ScriptFunctions() {}

    /**
     * Puts the functions before a script that names one of them.
     *
     * @param script The script, for {@code bash}.
     * @return The script with the functions it calls, or as it was when it calls none.
     */
    static String with(String script) {
        final String asking =
                (script.contains(PROGRAMS_OF) ? PROGRAMS : "")
                        + (script.contains(RUNTIME_HELD) ? runtimeHeld() : "")
                        + DaemonCalls.with(script);
        if (!script.contains(PROJECT_RUNTIME)) {
            return asking;
        }
        return PROJECT_RUNTIME
                + "() { "
                + (TaskRuntime.gvisor()
                        ? "printf '%s\\n' '  runtime: " + TaskRuntime.GVISOR + "'"
                        : ":")
                + "; }\n"
                + asking;
    }

    private static String runtimeHeld() {
        final String runs = "echo \"runs under the run's runtime\"";
        final String other = "echo \"runs under another runtime: $held\"";
        return RUNTIME_HELD
                + "() { local held; held=$(podman container inspect --format '{{.OCIRuntime}}' \"$1\");"
                + " case \"$held\" in '') echo 'its runtime was not read' ;;"
                + " *runsc) "
                + (TaskRuntime.gvisor() ? runs : other)
                + " ;; *) "
                + (TaskRuntime.gvisor() ? other : runs)
                + " ;; esac; }\n";
    }
}
