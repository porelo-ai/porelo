package org.fuin.porelo.host;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Binds a program that carries a forge's token to this process's life: a porelo-host that is killed
 * runs no cleanup of its own, so the kernel ends the program and every helper it started.
 *
 * <p>The program runs in a process namespace of its own, which ends with its first process. That
 * one gets the kernel's signal when the process that made the namespace dies, and that one when
 * this process does. Each sets its signal only after the last program change that could clear it,
 * as one into a security profile of {@code unshare} does, and then looks whether its parent is
 * still the one it was started by, which closes the time before the signal was set.
 *
 * <p>The kernel sends the signal when the thread that started the child ends, so the program is
 * started by the thread that waits for it, as {@link HostPrograms} does, and never by a virtual
 * one.
 *
 * @param namespace What {@code unshare} makes the process namespace with.
 * @param programs Finds a checked program by its name.
 */
record CallerBound(List<String> namespace, Function<String, Path> programs) {

    /** For porelo-host as root, who needs no further right for a process namespace. */
    static final CallerBound ROOT = new CallerBound(List.of("--pid"), HostPrograms::program);

    /** Its first child is the namespace's first process, so it starts nothing before. */
    private static final String OUTER =
            "[ \"$PPID\" = \"$1\" ] || exit 125; setpriv=$2; sh=$3; inner=$4; shift 4;"
                    + " \"$setpriv\" --pdeathsig KILL -- \"$sh\" -c \"$inner\" porelo-host \"$$\" \"$@\";"
                    + " exit $?";

    /**
     * Inside the namespace a parent outside has no number, but {@code /proc} is still the host's.
     * The program is not the first process itself, which the kernel spares the signals it does not
     * handle.
     */
    private static final String INNER =
            "read -r pid name state parent rest </proc/self/stat && [ \"$parent\" = \"$1\" ] ||"
                    + " exit 125; shift; \"$@\"; exit $?";

    /**
     * Returns the command that runs a program, bound to this process when it carries a token.
     *
     * @param argv The program and its arguments.
     * @param environment The environment it gets, the only place its token is in.
     * @return The command to run with the same environment: the program's own when it has no token.
     * @throws IOException When a program it needs is missing or not root's alone.
     */
    List<String> command(List<String> argv, Map<String, String> environment) throws IOException {
        if (!ProjectForgePort.carriesToken(environment)) {
            return argv;
        }
        final List<String> command = new ArrayList<>();
        try {
            final String setpriv = programs.apply("setpriv").toString();
            final String sh = programs.apply("sh").toString();
            command.add(programs.apply("unshare").toString());
            command.addAll(namespace);
            command.addAll(List.of("--", setpriv, "--pdeathsig", "KILL", "--", sh, "-c", OUTER));
            command.addAll(List.of("porelo-host", Long.toString(ProcessHandle.current().pid())));
            command.addAll(List.of(setpriv, sh, INNER));
            command.add(programs.apply(argv.getFirst()).toString());
        } catch (UncheckedIOException ex) {
            throw ex.getCause();
        }
        command.addAll(argv.subList(1, argv.size()));
        return command;
    }
}
