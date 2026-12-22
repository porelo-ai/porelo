package org.fuin.porelo.shield;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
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
 *
 * <p>Used by {@link TaskEntry} alone, which asks whether the run goes on before it hands the
 * process id here. {@code nsenter} resolves {@code --target} when it starts; where util-linux opens
 * it through a pidfd, that closes no window before {@code nsenter} starts, which is why what
 * entered is confirmed again after the entry.
 */
final class NamespaceRunner {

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
    static List<String> inNamespace(final long containerPid, final List<String> command) {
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
        all.addAll(command);
        return List.copyOf(all);
    }
}
