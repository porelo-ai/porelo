package org.fuin.porelo.app.gate;

import org.fuin.porelo.gate.GitGate;
import org.jspecify.annotations.Nullable;

/**
 * What a served gate does with a push it passes on, apart from the HTTP it came by: the upstream
 * takes the commit and, for a push to a task's incoming ref, the place it landed is kept for the
 * task's reader.
 */
final class GatePassing {

    /** What the service needs of the gate, replaced by a test. */
    interface Parts {

        /**
         * Brings the mirror up to date with the upstream.
         *
         * @return What the gate says of a mirror left behind, empty when none.
         */
        String refresh();

        /**
         * Gives the upstream a task's work.
         *
         * @param task The task's name, or {@code null} when the push names none.
         * @param commit What it is to point at, on the branch the service passes pushes on as.
         * @return {@code null} when the upstream took it, else why not.
         */
        @Nullable String passOn(@Nullable String task, String commit);

        /**
         * Keeps where a task's work landed.
         *
         * @param task The task's name.
         * @param branch The branch it was forwarded to.
         * @param commit The commit forwarded.
         */
        void recordLanded(String task, String branch, String commit);
    }

    private final Parts parts;

    private final @Nullable String ref;

    private final String branch;

    GatePassing(final Parts parts, final @Nullable String ref, final String branch) {
        this.parts = parts;
        this.ref = ref;
        this.branch = branch;
    }

    /**
     * Wires the service to a gate.
     *
     * @param gate The gate of the project.
     * @param ref The ref the served gate takes pushes to, or {@code null}.
     * @param branch The branch at the upstream a push is passed on as.
     * @return The service.
     */
    static GatePassing of(final GitGate gate, final @Nullable String ref, final String branch) {
        return new GatePassing(
                new Parts() {
                    @Override
                    public String refresh() {
                        return gate.refresh();
                    }

                    @Override
                    public @Nullable String passOn(
                            final @Nullable String task, final String commit) {
                        return gate.passOn(task, branch, commit);
                    }

                    @Override
                    public void recordLanded(
                            final String task, final String branch, final String commit) {
                        gate.recordLanded(task, branch, commit);
                    }
                },
                ref,
                branch);
    }

    /**
     * Brings the mirror up to date.
     *
     * @return What the gate says of a mirror left behind, empty when none.
     */
    String refresh() {
        return parts.refresh();
    }

    /**
     * Passes a commit on to the upstream. Kept as an approval keeps it: the task's own pull request
     * from that branch is pinned to this head, and a reader of the task finds its work by where it
     * landed.
     *
     * @param commit What the branch is to point at.
     * @return {@code null} when the upstream took it, else why not.
     */
    @Nullable String passOn(final String commit) {
        final String task =
                ref != null && ref.startsWith(GitGate.INCOMING)
                        ? ref.substring(GitGate.INCOMING.length())
                        : null;
        final String refused = parts.passOn(task, commit);
        if (refused == null && task != null) {
            parts.recordLanded(task, branch, commit);
        }
        return refused;
    }
}
