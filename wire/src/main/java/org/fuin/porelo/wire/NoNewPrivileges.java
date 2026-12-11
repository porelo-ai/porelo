package org.fuin.porelo.wire;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/** Prevents a child and its descendants from gaining privileges when executing a program. */
public final class NoNewPrivileges {

    private NoNewPrivileges() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Wraps the payload before it executes any code. The checked distribution launcher refuses to
     * execute the payload if the kernel flag cannot be set; no unprotected fallback is possible.
     *
     * @param command The payload's argument vector, preserved verbatim.
     * @return The protected command.
     */
    public static List<String> around(final List<String> command) {
        if (command.isEmpty()) {
            throw new IllegalArgumentException("a protected process needs a command");
        }
        final List<String> prefix = prefix(SystemProgram::find);
        if (command.size() > 3
                && command.subList(0, 2).equals(prefix)
                && "--".equals(command.get(2))) {
            return List.copyOf(command);
        }
        final List<String> all = new ArrayList<>(prefix);
        all.add("--");
        all.addAll(command);
        return List.copyOf(all);
    }

    /**
     * Returns the same launcher and flag for callers that also drop capabilities with setpriv.
     *
     * @param programs Checked distribution-program resolution; tests may supply their own.
     * @return Launcher and flag, before further setpriv options and the command separator.
     */
    public static List<String> prefix(final Function<String, Path> programs) {
        return List.of(programs.apply("setpriv").toString(), "--no-new-privs");
    }
}
