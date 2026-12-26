package org.fuin.porelo.runtime;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.MemoryGroup;
import org.fuin.porelo.core.process.Scope;
import org.fuin.porelo.core.project.TaskRuntime;
import org.jspecify.annotations.Nullable;

/**
 * A task's container under gVisor: the options podman makes and starts it with, and the bounds that
 * stand around it.
 *
 * <p>Rootless, gVisor may make no control groups and is told to leave them alone, so podman's own
 * limits bound nothing. They are recorded with the container all the same, and each start reads
 * them there: the processor limit goes on the scope of the start, the memory limit on a slice of
 * the container's own, which outlives the scope and still tells whose limit was passed once the
 * container has ended.
 */
final class GvisorContainer {

    /**
     * The label that says which runtime a container was made for, for a list of many. Every
     * container is made with it, since podman takes over a label of the image that no option sets.
     */
    static final String LABEL = "org.fuin.porelo.runtime";

    /**
     * The program podman runs, through the link that names the release in use. podman records this
     * path with the container and starts it by nothing else, so a release raised later starts it
     * too.
     */
    static final String PROGRAM = "/usr/lib/porelo-gvisor/current/runsc";

    /**
     * Without the second, every file the task wrote outside a mounted folder is lost at its stop.
     */
    static final List<String> OPTIONS =
            List.of(
                    "--runtime",
                    PROGRAM,
                    "--runtime-flag",
                    "ignore-cgroups",
                    "--runtime-flag",
                    "overlay2=none");

    /** Host tasks for each program of the task, above the 2.1 measured at its highest count. */
    private static final long TASKS_EACH = 3;

    /** Host tasks beside them: gVisor's own, the container's monitor and its network. */
    private static final long TASKS_BESIDE = 200;

    private static final String SYSTEMCTL = "/usr/bin/systemctl";

    /** The fields of one inspect, each on a line of its own. */
    private static final String FORMAT =
            "{{.OCIRuntime}}\n{{.Id}}\n{{.HostConfig.Memory}}\n{{.HostConfig.NanoCpus}}\n"
                    + "{{.HostConfig.PidsLimit}}\n{{.State.Running}}\n"
                    + "{{.HostConfig.CgroupParent}}";

    private GvisorContainer() {}

    /**
     * What podman recorded when it made a container for gVisor.
     *
     * @param id The container's id.
     * @param memory The memory limit in bytes, 0 for none.
     * @param nanoCpus The processor limit in billionths of a processor, 0 for none.
     * @param pids The most programs.
     * @param running Whether it runs now.
     */
    record Recorded(String id, long memory, long nanoCpus, long pids, boolean running) {

        /** Checks what the names and the bounds are made of. */
        Recorded {
            if (!id.matches("[0-9a-f]{64}")) {
                throw new ContainerException("podman names no id for a gVisor container");
            }
            if (memory < 0 || nanoCpus < 0 || pids <= 0) {
                throw new ContainerException(
                        "podman recorded no usable limits for the gVisor container " + id);
            }
        }

        /** The slice that bounds its memory. */
        String slice() {
            return MemoryGroup.sliceOf(id);
        }

        /** The bound of processes, of its scope and of its slice. */
        String tasks() {
            return "TasksMax=" + (TASKS_EACH * pids + TASKS_BESIDE);
        }

        /** The bounds of the scope it starts in. */
        List<String> limits() {
            final List<String> limits = new ArrayList<>();
            limits.add(tasks());
            if (nanoCpus > 0) {
                limits.add("CPUQuota=" + SharedSlice.quota(nanoCpus));
            }
            return List.copyOf(limits);
        }
    }

    /**
     * Asks podman whether a container was made for gVisor, and with which limits.
     *
     * @param settings The runtime's settings.
     * @param target The container's id or name.
     *     <p>Told by the program podman itself records and starts the container with, never by a
     *     label, which the image may carry.
     * @return What was recorded, or empty for a standard container.
     * @throws ContainerException When its limits cannot be read.
     */
    static Optional<Recorded> recorded(final PodmanSettings settings, final String target) {
        final Seen seen = seen(settings, target);
        return seen.gvisor() ? Optional.of(seen.recorded()) : Optional.empty();
    }

    /**
     * What podman says of a container, its limits read only where they are asked for.
     *
     * @param target The container's id or name.
     * @param lines The answer's lines.
     */
    record Seen(String target, List<String> lines) {

        /** Whether it was made for gVisor. */
        boolean gvisor() {
            return !lines.isEmpty() && lines.getFirst().equals(PROGRAM);
        }

        /** The slice it was made in, or an empty text for podman's own choice. */
        String parent() {
            return lines.size() < 7 ? "" : lines.get(6);
        }

        /** Its limits. */
        Recorded recorded() {
            if (lines.size() < 6) {
                throw new ContainerException(
                        "the limits recorded for the container " + target + " cannot be read");
            }
            try {
                return new Recorded(
                        lines.get(1),
                        Long.parseLong(lines.get(2)),
                        Long.parseLong(lines.get(3)),
                        Long.parseLong(lines.get(4)),
                        lines.get(5).equals("true"));
            } catch (final NumberFormatException ex) {
                throw new ContainerException(
                        "the limits recorded for the container " + target + " cannot be read", ex);
            }
        }
    }

    /**
     * Asks podman what it recorded for a container.
     *
     * @param settings The runtime's settings.
     * @param target The container's id or name.
     * @return What it says.
     */
    static Seen seen(final PodmanSettings settings, final String target) {
        final CommandResult result =
                settings.runner()
                        .runOrFail(
                                settings.podman(
                                        "container", "inspect", "--format", FORMAT, target));
        return new Seen(target, result.standardOutput().lines().map(String::strip).toList());
    }

    /** Podman did not say which runtime a container was made for. */
    static final class Unnamed extends RuntimeException {

        private static final long serialVersionUID = 1L;

        Unnamed(final String message) {
            super(message);
        }
    }

    /**
     * Asks podman which runtime a container was made for.
     *
     * @param settings The runtime's settings.
     * @param target The container's id or name.
     * @return The runtime, told by the program podman recorded.
     * @throws Unnamed When podman refuses the question or names none, which is never taken for one
     *     of them.
     */
    static TaskRuntime madeFor(final PodmanSettings settings, final String target) {
        final CommandResult asked =
                settings.runner()
                        .run(
                                settings.podman(
                                        "container",
                                        "inspect",
                                        "--format",
                                        "{{.OCIRuntime}}",
                                        target));
        final String program = asked.successful() ? asked.trimmedOutput() : "";
        if (program.isEmpty()) {
            throw new Unnamed(
                    "podman names no runtime for the container "
                            + target
                            + ": "
                            + asked.standardError().strip());
        }
        return program.equals(PROGRAM) ? TaskRuntime.GVISOR : TaskRuntime.STANDARD;
    }

    /**
     * Sets the memory bound and returns the start inside the others.
     *
     * @param settings The runtime's settings.
     * @param container The container's name, for the scope's description.
     * @param recorded What podman recorded for it.
     * @param start The plain start, podman first.
     * @return The start in its scope.
     * @throws ContainerException When a bound cannot be set: nothing is started without it.
     */
    static Command bounded(
            final PodmanSettings settings,
            final String container,
            final Recorded recorded,
            final Command start) {
        final String slice = recorded.slice();
        if (!recorded.running()) {
            // What an earlier run left there would keep this one's scope from being made, and its
            // counts would be told of this one.
            final String left = ended(settings, recorded);
            if (left != null) {
                throw new ContainerException("the gVisor container was not started: " + left);
            }
        }
        final String most = recorded.memory() == 0 ? "infinity" : String.valueOf(recorded.memory());
        final CommandResult set =
                settings.runner()
                        .run(
                                Command.of(
                                        List.of(
                                                SYSTEMCTL,
                                                "--user",
                                                "set-property",
                                                "--runtime",
                                                slice,
                                                "MemoryMax=" + most,
                                                "MemorySwapMax=0",
                                                recorded.tasks(),
                                                // On the slice too, where the containers of its
                                                // builds run beside its scope.
                                                "CPUQuota="
                                                        + SharedSlice.quota(recorded.nanoCpus()))));
        if (!set.successful()) {
            throw new ContainerException(
                    "the memory limit of the gVisor container could not be set, so it was not"
                            + " started: this account's systemd user manager refused it");
        }
        final List<String> arguments = new ArrayList<>(start.arguments());
        arguments.addAll(1, OPTIONS);
        final List<String> wrapped;
        try {
            wrapped =
                    Scope.required(
                            "porelo " + container,
                            "porelo-" + recorded.id() + ".scope",
                            slice,
                            arguments,
                            recorded.limits(),
                            settings.environment()::apply);
        } catch (final IllegalStateException ex) {
            throw new ContainerException(
                    "a gVisor container is started only within its bounds, and this account has no"
                            + " systemd user manager to hold them",
                    ex);
        }
        return new Command(wrapped, start.workingDirectory(), start.environment(), start.input());
    }

    /**
     * Takes a removed container's slice away with its bound, ending every process still in it: the
     * sandbox, what serves its files and network, and its monitor.
     *
     * @param settings The runtime's settings.
     * @param recorded What podman recorded for the container.
     * @return What could not be ended, or {@code null} when nothing is left.
     */
    static @Nullable String forget(final PodmanSettings settings, final Recorded recorded) {
        final String left = ended(settings, recorded);
        if (left == null) {
            // Never while something may be left in it: the bound still holds that.
            settings.runner()
                    .run(Command.of(List.of(SYSTEMCTL, "--user", "revert", recorded.slice())));
        }
        return left;
    }

    /** Ends every process in a container's slice; says what is left when that cannot be done. */
    static @Nullable String ended(final PodmanSettings settings, final Recorded recorded) {
        final CommandResult stopped =
                settings.runner()
                        .run(Command.of(List.of(SYSTEMCTL, "--user", "stop", recorded.slice())));
        return stopped.successful()
                ? null
                : "processes of an earlier run may be left in "
                        + recorded.slice()
                        + ", which this account's systemd user manager could not stop";
    }

    /**
     * Returns the profile an agent's start enters: none in a gVisor container, whose kernel has no
     * AppArmor.
     *
     * @param settings The runtime's settings.
     * @param target The container's id or name.
     * @return The profile, or {@code null} for none.
     */
    static @Nullable String taskProfile(final PodmanSettings settings, final String target) {
        final String profile = settings.taskProfile();
        return profile == null || recorded(settings, target).isPresent() ? null : profile;
    }
}
