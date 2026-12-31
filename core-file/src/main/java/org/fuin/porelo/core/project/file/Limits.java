package org.fuin.porelo.core.project.file;

import org.jspecify.annotations.Nullable;

/**
 * The {@code limits} section: what one task may consume. A key left out takes its default.
 *
 * @param memory As podman takes it, or {@code none} ({@code memory}).
 * @param pids The most processes ({@code pids}).
 * @param cpus As podman takes it, or {@code none} ({@code cpus}).
 * @param handIn The largest file handed to a running task, such as {@code 64m} ({@code hand_in}).
 * @param subagents The most subagents at the same time ({@code subagents}).
 * @param passOn How long the gate waits for the forge to take a push, such as {@code 2m} ({@code
 *     pass_on}).
 * @param reports The most reports one task may hand back ({@code reports}).
 * @param shown The most pictures kept of one task's showing ({@code shown}).
 * @param shownBytes The largest shown picture, such as {@code 8m} ({@code shown_bytes}).
 * @param takeOut The largest file taken out of a task, such as {@code 64m} ({@code take_out}).
 */
public record Limits(
        @Nullable String memory,
        @Nullable Integer pids,
        @Nullable String cpus,
        @Nullable String handIn,
        @Nullable Integer subagents,
        @Nullable String passOn,
        @Nullable Integer reports,
        @Nullable Integer shown,
        @Nullable String shownBytes,
        @Nullable String takeOut) {

    /**
     * Constructor for a section that leaves the pass-on, report, shown and take-out limits to their
     * defaults.
     *
     * @param memory As podman takes it, or {@code none}.
     * @param pids The most processes.
     * @param cpus As podman takes it, or {@code none}.
     * @param handIn The largest file handed to a running task.
     * @param subagents The most subagents at the same time.
     */
    public Limits(
            @Nullable String memory,
            @Nullable Integer pids,
            @Nullable String cpus,
            @Nullable String handIn,
            @Nullable Integer subagents) {
        this(memory, pids, cpus, handIn, subagents, null, null, null, null, null);
    }

    /**
     * Constructor for a section that leaves the shown and take-out limits to their defaults.
     *
     * @param memory As podman takes it, or {@code none}.
     * @param pids The most processes.
     * @param cpus As podman takes it, or {@code none}.
     * @param handIn The largest file handed to a running task.
     * @param subagents The most subagents at the same time.
     * @param passOn How long the gate waits for the forge to take a push.
     * @param reports The most reports one task may hand back.
     */
    public Limits(
            @Nullable String memory,
            @Nullable Integer pids,
            @Nullable String cpus,
            @Nullable String handIn,
            @Nullable Integer subagents,
            @Nullable String passOn,
            @Nullable Integer reports) {
        this(memory, pids, cpus, handIn, subagents, passOn, reports, null, null, null);
    }
}
