package org.fuin.porelo.core.process;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import org.jspecify.annotations.Nullable;

/**
 * Starts what a task leaves running in a systemd scope of its own, so that the task's lifetime is
 * not its starter's.
 *
 * <p><strong>Why.</strong> Everything a process starts stays in that process's control group. The
 * daemon's unit sets no {@code KillMode}, so stopping it stops every process in its group - and a
 * task started through the daemon had its container's monitor, network, resolver and helpers there.
 * Measured: {@code systemctl --user stop porelod} left the task {@code Exited (143)}, although
 * podman had put the container itself in a scope of its own, because its monitor ({@code conmon})
 * was the daemon's. The same task started inside a transient scope kept running with the daemon
 * stopped.
 *
 * <p><strong>How.</strong> {@code systemd-run --user --scope} starts the command under a transient
 * scope, preserving its standard streams and environment, and its arguments byte for byte. The
 * command keeps the launcher's PID, since systemd-run registers itself in the scope and then
 * executes the command in place. A kernel-limit probe still reads the limits of the command itself
 * and of what it starts, never the scope's configuration, which says only what was asked for.
 * Everything the command starts stays in that scope, which ends once nothing in it runs. The CLI
 * goes through here as well: how a task was started must not decide how long it lives.
 *
 * <p>Without a user manager to ask - a container, a machine without systemd - the command runs as
 * it is, which is what it did before any of this.
 */
public final class Scope {

    /**
     * Where every task's scopes are, so a person can find them: {@code systemctl --user status
     * porelo.slice}.
     */
    public static final String SLICE = "porelo.slice";

    private static final String SYSTEMD_RUN = "systemd-run";

    /**
     * Hands the command's arguments on as they are. Since systemd 254, systemd-run expands {@code
     * $VAR}, {@code ${VAR}} and {@code $$} in them without it; a systemd-run that does not know the
     * option refuses to start, so the command never runs with changed arguments.
     */
    static final String VERBATIM = "--expand-environment=no";

    /** The one launcher a required scope uses, never one found through {@code PATH}. */
    static final String REQUIRED_SYSTEMD_RUN = "/usr/bin/systemd-run";

    /**
     * Set to {@value #OFF}, what a task starts runs as it is. The unit tests set it, so that what
     * they assert does not depend on whether the machine running them has a user manager.
     */
    public static final String SWITCH = "PORELO_TASK_SCOPES";

    /** The value of {@link #SWITCH} that turns scopes off. */
    public static final String OFF = "off";

    private Scope() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Wraps a command that leaves processes running, when this machine can give them a scope.
     *
     * @param description What the scope holds, as {@code systemctl} shows it.
     * @param command The command.
     * @return The command, prefixed to run in a scope of its own, or unchanged.
     */
    public static List<String> around(String description, List<String> command) {
        return around(
                description,
                command,
                List.of(),
                System::getenv,
                Files::exists,
                Files::isExecutable);
    }

    /** Starts a command in a session of its own, keeping its PID. */
    static final String SETSID = "/usr/bin/setsid";

    /**
     * Wraps a task's helper, which outlives both its starter's control group and its terminal: in a
     * scope of its own as {@link #around(String, List)} gives it, and in a session of its own,
     * since a scope leaves it in the terminal's foreground group, which the kernel hangs up when
     * the terminal closes. Ctrl+C does not reach it either, so whoever starts it ends it when the
     * start is interrupted.
     *
     * @param description What the scope holds, as {@code systemctl} shows it.
     * @param command The helper's command.
     * @return The command, prefixed to run in a session of its own, and in a scope where there is
     *     one.
     */
    public static List<String> helper(String description, List<String> command) {
        return helper(description, command, List.of());
    }

    /**
     * Wraps a task's helper as {@link #helper(String, List)} does, in a scope with limits.
     *
     * @param description What the scope holds, as {@code systemctl} shows it.
     * @param command The helper's command.
     * @param limits Unit properties, each {@code Name=value}.
     * @return The command, prefixed to run in a session of its own, and in a scope where there is
     *     one.
     */
    public static List<String> helper(
            String description, List<String> command, List<String> limits) {
        return helper(around(description, command, limits), OomScore::putBack);
    }

    /** As {@link #helper(String, List, List)}, with what puts the memory score back given. */
    static List<String> helper(
            final List<String> around, final UnaryOperator<List<String>> putBack) {
        final List<String> wrapped = new ArrayList<>();
        // A process that leads no group, as one Java starts does not, is replaced in place.
        wrapped.add(SETSID);
        // porelod's low score is its own: a helper that took it would outlive porelod.
        wrapped.addAll(putBack.apply(around));
        return List.copyOf(wrapped);
    }

    /**
     * Names the {@code systemd-run} that {@link #around(String, List)} would start a scope with:
     * the first executable one on this process's {@code PATH}. Asking it for its version asks the
     * program a scope really uses.
     *
     * @return Its path, or the bare program name when none is found, which no scope is made for.
     */
    public static String launcher() {
        final String found = systemdRun(System::getenv, Files::isExecutable);
        return found == null ? SYSTEMD_RUN : found;
    }

    /**
     * Wraps a command in a scope with limits of its own, such as {@code MemoryMax=1G}: what it
     * starts in turn is held by the same limits, since it stays in the scope.
     *
     * @param description What the scope holds, as {@code systemctl} shows it.
     * @param command The command.
     * @param limits Unit properties, each {@code Name=value}.
     * @return The command, prefixed to run in a scope of its own, or unchanged.
     */
    public static List<String> around(
            String description, List<String> command, List<String> limits) {
        return around(
                description, command, limits, System::getenv, Files::exists, Files::isExecutable);
    }

    /**
     * Wraps a helper whose limits are mandatory. Unavailable or disabled scopes are a failure.
     *
     * @param description What the scope holds.
     * @param command The helper's argument vector.
     * @param limits Required unit properties.
     * @return The wrapped command.
     */
    public static List<String> required(
            String description, List<String> command, List<String> limits) {
        return required(
                description, command, limits, System::getenv, Files::exists, Files::isExecutable);
    }

    /**
     * Wraps a command in a scope of its own, as {@link #required(String, List, List)} does, read
     * from the environment given rather than the process's own.
     *
     * @param description What the scope is named for.
     * @param command The command.
     * @param limits The scope's properties.
     * @param environment Where the switch, the runtime directory and the bus are read from.
     * @return The wrapped command.
     * @throws IllegalStateException When no scope can be made here.
     */
    public static List<String> required(
            String description,
            List<String> command,
            List<String> limits,
            Function<String, @Nullable String> environment) {
        return required(
                description, command, limits, environment, Files::exists, Files::isExecutable);
    }

    /**
     * Wraps a command as {@link #required(String, String, List, List, Function)} does, in a slice
     * of the caller's own below {@link #SLICE}.
     *
     * @param description What the scope is for.
     * @param unit The scope's unit name.
     * @param slice The slice's unit name.
     * @param command Program and arguments.
     * @param limits The scope's properties, at least one.
     * @param environment Looks up a variable.
     * @return The command in its scope.
     * @throws IllegalStateException If there is no user manager to hold the limits.
     */
    public static List<String> required(
            String description,
            String unit,
            String slice,
            List<String> command,
            List<String> limits,
            Function<String, @Nullable String> environment) {
        if (!slice.matches("porelo-[A-Za-z0-9_]{1,200}\\.slice")) {
            throw new IllegalArgumentException("no slice of Porelo's");
        }
        final List<String> wrapped =
                new ArrayList<>(required(description, unit, command, limits, environment));
        final int at = wrapped.indexOf("--slice=" + SLICE);
        wrapped.set(at, "--slice=" + slice);
        return List.copyOf(wrapped);
    }

    /**
     * Wraps a command in a scope of its own under the unit name given, as {@link #required(String,
     * List, List, Function)} does, so its caller can stop that scope by name once the command
     * ended: a command killed before systemd moved it into its new scope leaves the scope empty and
     * active.
     *
     * @param description What the scope is named for.
     * @param unit The scope's unit name, ending in {@code .scope}.
     * @param command The command.
     * @param limits The scope's properties.
     * @param environment Where the switch, the runtime directory and the bus are read from.
     * @return The wrapped command.
     * @throws IllegalStateException When no scope can be made here.
     * @throws IllegalArgumentException For a unit name that is no scope's.
     */
    public static List<String> required(
            String description,
            String unit,
            List<String> command,
            List<String> limits,
            Function<String, @Nullable String> environment) {
        if (!unit.matches("[A-Za-z0-9_-]{1,200}\\.scope")) {
            throw new IllegalArgumentException("no scope's unit name");
        }
        final List<String> wrapped =
                new ArrayList<>(
                        required(
                                description,
                                command,
                                limits,
                                environment,
                                Files::exists,
                                Files::isExecutable));
        wrapped.add(1, "--unit=" + unit);
        return List.copyOf(wrapped);
    }

    static List<String> required(
            String description,
            List<String> command,
            List<String> limits,
            Function<String, @Nullable String> environment,
            Predicate<Path> present,
            Predicate<Path> executable) {
        if (command.isEmpty() || limits.isEmpty()) {
            throw new IllegalArgumentException("a bounded helper needs a command and limits");
        }
        if (!available(environment, present, executable)) {
            throw new IllegalStateException("required process scope is unavailable");
        }
        return scoped(REQUIRED_SYSTEMD_RUN, description, command, limits);
    }

    /**
     * Says whether {@link #required(String, List, List)} can bound a command here.
     *
     * @param environment Looks up a variable.
     * @return {@code true} when a user manager is there to hold the limits.
     */
    public static boolean available(final Function<String, @Nullable String> environment) {
        return available(environment, Files::exists, Files::isExecutable);
    }

    private static boolean available(
            final Function<String, @Nullable String> environment,
            final Predicate<Path> present,
            final Predicate<Path> executable) {
        // The fixed launcher alone: a systemd-run found through the caller's PATH could be any
        // program, and the limits are only as real as the launcher that sets them.
        return !OFF.equals(environment.apply(SWITCH))
                && executable.test(Path.of(REQUIRED_SYSTEMD_RUN))
                && manager(environment, present);
    }

    /**
     * Wraps a command, asking the given environment whether a user manager is there.
     *
     * @param description What the scope holds.
     * @param command The command.
     * @param limits Unit properties, each {@code Name=value}.
     * @param environment The environment to read {@code XDG_RUNTIME_DIR} and {@code PATH} from.
     * @param present Whether a path exists - asked of the user manager's socket.
     * @param executable Whether a path is an executable file - asked of {@code systemd-run}.
     * @return The command, prefixed or unchanged.
     */
    static List<String> around(
            String description,
            List<String> command,
            List<String> limits,
            Function<String, @Nullable String> environment,
            Predicate<Path> present,
            Predicate<Path> executable) {
        if (OFF.equals(environment.apply(SWITCH))) {
            return command;
        }
        final String systemdRun = systemdRun(environment, executable);
        if (systemdRun == null || !manager(environment, present)) {
            return command;
        }
        return scoped(systemdRun, description, command, limits);
    }

    private static List<String> scoped(
            String systemdRun, String description, List<String> command, List<String> limits) {
        final List<String> wrapped =
                new ArrayList<>(
                        List.of(
                                systemdRun,
                                "--user",
                                "--scope",
                                "--quiet",
                                "--collect",
                                "--slice=" + SLICE,
                                "--description=" + description));
        for (final String limit : limits) {
            wrapped.add("--property=" + limit);
        }
        wrapped.add(VERBATIM);
        wrapped.add("--");
        wrapped.addAll(command);
        return List.copyOf(wrapped);
    }

    private static boolean manager(
            Function<String, @Nullable String> environment, Predicate<Path> present) {
        final String runtime = environment.apply("XDG_RUNTIME_DIR");
        // The user manager's own socket: present exactly when there is a manager to register with.
        return runtime != null
                && !runtime.isBlank()
                && present.test(Path.of(runtime, "systemd", "private"));
    }

    private static @Nullable String systemdRun(
            Function<String, @Nullable String> environment, Predicate<Path> executable) {
        final String path = environment.apply("PATH");
        for (final String directory : (path == null ? "/usr/bin:/bin" : path).split(":")) {
            if (!directory.isBlank() && executable.test(Path.of(directory, SYSTEMD_RUN))) {
                return Path.of(directory, SYSTEMD_RUN).toString();
            }
        }
        return null;
    }
}
