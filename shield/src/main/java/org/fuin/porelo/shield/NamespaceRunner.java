package org.fuin.porelo.shield;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.fuin.porelo.wire.NoNewPrivileges;
import org.fuin.porelo.wire.SystemProgram;

/**
 * Builds the command that runs a program inside a running container's network namespace, for
 * everything that runs there: the firewall's changes, the task's resolver, a credential's proxy, a
 * forwarded port and the watcher's reader.
 *
 * <p>{@code podman unshare} first, because a rootless container's namespaces belong to the
 * operator's user namespace and {@code nsenter} cannot join them from outside it. {@code setns} is
 * per-thread and the JVM gives no control over which thread runs what, so a child process is the
 * only reliable way in either case.
 */
public final class NamespaceRunner {

    private NamespaceRunner() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Returns the command that runs the given program inside the container's network namespace.
     *
     * @param containerPid Host process id of the container's init process.
     * @param command Program and arguments to run inside the namespace.
     * @return Full argument list.
     */
    public static List<String> inNamespace(final long containerPid, final List<String> command) {
        return inNamespace(containerPid, command, SystemProgram::find);
    }

    static List<String> inNamespace(
            final long containerPid,
            final List<String> command,
            final Function<String, Path> programs) {
        final List<String> all =
                new ArrayList<>(
                        List.of(
                                "podman",
                                "unshare",
                                programs.apply("nsenter").toString(),
                                "--target",
                                String.valueOf(containerPid),
                                "--net"));
        all.addAll(NoNewPrivileges.around(command));
        return List.copyOf(all);
    }

    /**
     * Hardens a helper, including a recorded namespace command from an earlier start. Podman and
     * nsenter establish the namespace first; the payload alone loses the ability to gain
     * privileges. An unrecognized Podman command is refused rather than run with different
     * privilege rules.
     *
     * @param command A helper's direct or recorded namespace command.
     * @return The protected command.
     */
    public static List<String> harden(final List<String> command) {
        if (command.isEmpty()
                || !"podman".equals(Path.of(command.getFirst()).getFileName().toString())) {
            return NoNewPrivileges.around(command);
        }
        if (command.size() < 7
                || !"podman".equals(command.getFirst())
                || !"unshare".equals(command.get(1))
                || !SystemProgram.find("nsenter").toString().equals(command.get(2))
                || !"--target".equals(command.get(3))
                || !command.get(4).matches("[1-9][0-9]*")
                || !"--net".equals(command.get(5))) {
            throw new IllegalArgumentException("unrecognized helper namespace command");
        }
        final List<String> all = new ArrayList<>(command.subList(0, 6));
        all.addAll(NoNewPrivileges.around(command.subList(6, command.size())));
        return List.copyOf(all);
    }
}
