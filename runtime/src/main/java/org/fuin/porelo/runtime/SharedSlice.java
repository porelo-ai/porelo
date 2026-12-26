package org.fuin.porelo.runtime;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.MemoryGroup;
import org.jspecify.annotations.Nullable;

/**
 * The slice a task's container of the machine's own runtime shares with the containers its builds
 * start, bounded as the task alone is: what a build starts takes its memory, processors and
 * programs from the task's, never beside them.
 *
 * @param name The slice's unit name.
 * @param memory The memory limit in bytes, 0 for none.
 * @param nanoCpus The processor limit in billionths of a processor, 0 for none.
 * @param pids The most programs.
 * @param running Whether the task's container runs now.
 */
record SharedSlice(String name, long memory, long nanoCpus, long pids, boolean running) {

    /** Host tasks beside the programs: the containers' monitors. */
    private static final long BESIDE = 200;

    private static final Pattern NAME = Pattern.compile("porelo-[0-9a-f]{64}\\.slice");

    private static final String SYSTEMCTL = "/usr/bin/systemctl";

    /**
     * Names a slice for a container that has no id yet.
     *
     * @return A name no other container has.
     */
    static String named() {
        final byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        return MemoryGroup.sliceOf(HexFormat.of().formatHex(random));
    }

    /**
     * Reads the slice a container was made in.
     *
     * @param seen What podman says of the container.
     * @return It, or empty for one without such a slice.
     * @throws ContainerException When the container's limits cannot be read.
     */
    static Optional<SharedSlice> of(final GvisorContainer.Seen seen) {
        if (seen.gvisor() || !NAME.matcher(seen.parent()).matches()) {
            return Optional.empty();
        }
        final GvisorContainer.Recorded limits = seen.recorded();
        return Optional.of(
                new SharedSlice(
                        seen.parent(),
                        limits.memory(),
                        limits.nanoCpus(),
                        limits.pids(),
                        limits.running()));
    }

    /**
     * Sets its bounds, before each start of the task's container: they do not outlive a reboot.
     *
     * @param settings The runtime's settings.
     * @throws ContainerException When they cannot be set: nothing is started without them.
     */
    void bound(final PodmanSettings settings) {
        if (!running) {
            // What an earlier run's builds left there would take from this one's bounds.
            final String left = ended(settings);
            if (left != null) {
                throw new ContainerException("the container was not started: " + left);
            }
        }
        final String most = memory == 0 ? "infinity" : String.valueOf(memory);
        final CommandResult set =
                settings.runner()
                        .run(
                                Command.of(
                                        List.of(
                                                SYSTEMCTL,
                                                "--user",
                                                "set-property",
                                                "--runtime",
                                                name,
                                                "MemoryMax=" + most,
                                                // As much as podman lets a container swap.
                                                "MemorySwapMax=" + most,
                                                "TasksMax=" + (pids + BESIDE),
                                                "CPUQuota=" + quota(nanoCpus))));
        if (!set.successful()) {
            throw new ContainerException(
                    "the limits a task shares with the containers of its builds could not be set,"
                            + " so it was not started: this account's systemd user manager refused"
                            + " them");
        }
    }

    /** A processor limit as a unit's setting; empty is none. */
    static String quota(final long nanoCpus) {
        return nanoCpus == 0
                ? ""
                : BigDecimal.valueOf(nanoCpus).movePointLeft(7).stripTrailingZeros().toPlainString()
                        + "%";
    }

    /**
     * Takes the slice of a removed container away, ending what is still in it.
     *
     * @param settings The runtime's settings.
     * @return What could not be ended, or {@code null} when nothing is left.
     */
    @Nullable String forget(final PodmanSettings settings) {
        final String left = ended(settings);
        if (left == null) {
            settings.runner().run(Command.of(List.of(SYSTEMCTL, "--user", "revert", name)));
        }
        return left;
    }

    private @Nullable String ended(final PodmanSettings settings) {
        return settings.runner()
                        .run(Command.of(List.of(SYSTEMCTL, "--user", "stop", name)))
                        .successful()
                ? null
                : "containers of an earlier run's builds may be left in "
                        + name
                        + ", which this account's systemd user manager could not stop";
    }
}
