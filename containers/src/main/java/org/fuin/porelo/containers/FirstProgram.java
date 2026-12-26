package org.fuin.porelo.containers;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * What a container runs first: a shell of the task's image that waits, so that files can be copied
 * in, and then becomes the container's own program. That program has the same number, user, working
 * folder and variables as without it.
 */
final class FirstProgram {

    /** Where the container has the folder that says when to go on. */
    static final String MOUNT = "/.porelo-go";

    /** The file that says it by being there. */
    static final String GO = "go";

    /** The code of {@link #check} for a program that is not there. */
    static final int MISSING = 127;

    /** The code of {@link #check} for one that cannot be run. */
    static final int NO_PROGRAM = 126;

    /** The code of {@link #check} for a script whose interpreter is not there. */
    private static final int NO_INTERPRETER = 44;

    /** The variables a shell sets for itself, whatever it was given. */
    private static final Set<String> ITS_OWN = Set.of("PWD", "OLDPWD", "SHLVL");

    private static final Pattern NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    /** What the shell set for itself is taken off before it goes on. */
    private static final String WAIT =
            "trap 'exit 143' TERM INT HUP QUIT; while [ ! -e "
                    + MOUNT
                    + "/"
                    + GO
                    + " ]; do %s || exit 1; done; trap - TERM INT HUP QUIT; "
                    + "unset PWD OLDPWD SHLVL; exec \"$@\"";

    /** Looks for the program where the system would, as the container's own user. */
    private static final String CHECK =
            // The interpreter is the first word after the two signs a script begins with.
            "found() { [ -r \"$1\" ] || exit 0; IFS= read -r line < \"$1\"; case $line in '#!'*)"
                    + " IFS=' \t'; set -f; set -- ${line#??}; [ -z \"$1\" ] || [ -x \"$1\" ] || exit"
                    + " 44;; esac; exit 0; }; case $1 in */*) [ -e \"$1\" ] || exit 127; [ -f \"$1\" ]"
                    + " && [ -x \"$1\" ] || exit 126; found \"$1\";; *) set -f; IFS=:; for each in"
                    + " $PATH; do [ -f \"${each:-.}/$1\" ] && [ -x \"${each:-.}/$1\" ] && found"
                    + " \"${each:-.}/$1\"; done; exit 127;; esac";

    private FirstProgram() {
        throw new UnsupportedOperationException("Utility class");
    }

    /** The entrypoint of a container that waits; its own program follows as the arguments. */
    static List<String> waiting(final CarriedTools tools) {
        return tools.shell(String.format(WAIT, String.join(" ", tools.sleep("0.1"))));
    }

    /** The command that says by its exit code whether the container has its program. */
    static List<String> check(final CarriedTools tools, final String program) {
        final List<String> command = new ArrayList<>(tools.shell(CHECK));
        command.add(program);
        return command;
    }

    /**
     * Refuses to go on with a program that is not there, in podman's own words for it.
     *
     * @param code What {@link #check} ended with.
     * @param program The program.
     */
    static void require(final int code, final String program) {
        final String name = StrictObject.shown(program);
        switch (code) {
            case 0 -> {
                return;
            }
            case MISSING ->
                    throw new EngineException(
                            "podman start failed: Error: executable file `"
                                    + name
                                    + "` not found"
                                    + (program.contains("/") ? "" : " in $PATH")
                                    + ": No such file or directory: OCI runtime attempted to"
                                    + " invoke a command that was not found");
            case NO_PROGRAM ->
                    throw new EngineException(
                            "podman start failed: Error: the path `"
                                    + name
                                    + "` exists but it is not executable: OCI permission denied");
            case NO_INTERPRETER ->
                    throw new EngineException(
                            "the container cannot start: the interpreter that the first line of '"
                                    + name
                                    + "' names is not in it");
            default ->
                    throw new EngineException(
                            "whether the container has its program could not be found out");
        }
    }

    /** Whether bash would hand a variable on that another shell drops. */
    static boolean kept(final String name) {
        return !ITS_OWN.contains(name);
    }

    /**
     * Finds the variables the waiting shell would not hand on as they are.
     *
     * @param tools The shell.
     * @param names The names of all the container's variables.
     * @return Those, in their order; empty when the container can wait.
     */
    static List<String> dropped(final CarriedTools tools, final Collection<String> names) {
        return names.stream()
                .filter(
                        each ->
                                ITS_OWN.contains(each)
                                        || !tools.keepsEveryVariable()
                                                && !NAME.matcher(each).matches())
                .sorted()
                .toList();
    }
}
