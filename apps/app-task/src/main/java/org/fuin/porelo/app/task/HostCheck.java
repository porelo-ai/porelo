package org.fuin.porelo.app.task;

import org.fuin.porelo.app.account.Offer;
import org.fuin.porelo.app.model.UpstreamProbe;
import org.fuin.porelo.core.project.Project;
import org.jspecify.annotations.Nullable;

/**
 * Refuses a repository at a host this machine never met, or an upstream it cannot read, before the
 * gate, the image or the container exist. What it records is only what a person said yes to, as a
 * host's key; it makes nothing of the task and adds no undo action.
 */
final class HostCheck implements LaunchStep<RepositorySettled, NotRefused> {

    /**
     * What came of asking a person about a host.
     *
     * @param known Whether the host is known now.
     * @param unread Why no key of the host was read, or {@code null} when one was or none was asked
     *     for.
     */
    record Trusted(boolean known, @Nullable String unread) {}

    /** What the step takes from the launch and from the machine. */
    interface Ports {

        /**
         * Says which host of the repository this machine never met.
         *
         * @param request The request.
         * @return The host, or {@code null} when it is known or none applies.
         */
        @Nullable String unknownHost(LaunchRequest request);

        /**
         * Shows what a host offers and records its key when a person says it is the one its owner
         * publishes.
         *
         * @param host The host.
         * @param notices Where what it offers and a refusal go.
         * @return Whether the host is known now, and why no key of it was read.
         */
        Trusted trustUnmet(String host, StartNotices notices);

        /**
         * Returns who is asked about a host.
         *
         * @return The offer.
         */
        Offer offer();

        /**
         * Says whether the task reads its repository through a gate.
         *
         * @return {@code true} when it does.
         */
        boolean gated();

        /**
         * Reads the upstream as the gate's clone will.
         *
         * @param project The project.
         * @return What the read found, or {@code null} for nothing to say.
         */
        UpstreamProbe.@Nullable Finding upstreamFinding(Project project);

        /**
         * Stores the key a refused read lacked, when a person says yes, and reads again.
         *
         * @param finding What the first read found.
         * @param project The project.
         * @return What the second read found, or the first finding when nothing was stored.
         */
        UpstreamProbe.@Nullable Finding storeRefusedKey(
                UpstreamProbe.Finding finding, Project project);

        /**
         * Keeps the answer of an upstream that cannot be read, for the daemon to give.
         *
         * @param answer The answer.
         */
        void unreadableUpstream(UpstreamProbe.Answer answer);
    }

    private final Ports ports;

    /**
     * Creates the step.
     *
     * @param ports What it takes from the launch and from the machine.
     */
    HostCheck(final Ports ports) {
        this.ports = ports;
    }

    /** {@inheritDoc} */
    @Override
    public StepOutcome<NotRefused> run(final RepositorySettled input, final StartNotices notices) {
        // A repository at a host this machine never met: refused here, as CanStart answers it.
        // It went ahead before, ssh refused the workspace's fetch, and the task ran without a
        // gate. The address the gate will use: '--upstream' when given, which the project file
        // does not name.
        // Not for a task that reads every repository: each is fetched by its own gate, which
        // names a host it has never met per repository and leaves only that one out.
        final LaunchRequest request = input.request();
        final String unmet = request.allRepositories() ? null : ports.unknownHost(request);
        final Trusted trusted = unmet == null ? null : ports.trustUnmet(unmet, notices);
        if (trusted != null && trusted.known()) {
            LaunchStep.say(notices, "trusted   " + unmet);
            notices.flush();
        } else if (unmet != null && ports.offer() != Offer.NOBODY) {
            return new StepOutcome.Refused<>(
                    new StartResult.Refused(
                            StartRefusal.HOST_NEVER_MET,
                            trusted == null || trusted.unread() == null
                                    ? java.util.List.of()
                                    : java.util.List.of(
                                            "this machine has never met "
                                                    + unmet
                                                    + ", where the repository is, and no key of"
                                                    + " it was read: "
                                                    + trusted.unread()),
                            true));
        } else if (unmet != null) {
            return new StepOutcome.Refused<>(
                    new StartResult.Refused(
                            StartRefusal.HOST_NEVER_MET,
                            java.util.List.of(
                                    "this machine has never met "
                                            + unmet
                                            + ", where the repository is, so it stops"
                                            + " rather than deciding for you. See what it offers with 'porelo credentials trust-host "
                                            + unmet
                                            + "', confirm one against what its owner publishes, and start again."),
                            true));
        }
        // The upstream read as the gate's clone will read it, before anything is made: a
        // refused key surfaced from the clone as "no git gate for this task", after the task
        // was half made.
        if (ports.gated()) {
            final Project project = input.project();
            UpstreamProbe.Finding finding = ports.upstreamFinding(project);
            if (finding != null && finding.refuses()) {
                finding = ports.storeRefusedKey(finding, project);
            }
            if (finding != null && finding.refuses()) {
                ports.unreadableUpstream(finding.answer());
                return new StepOutcome.Refused<>(
                        new StartResult.Refused(
                                StartRefusal.UPSTREAM_UNREADABLE,
                                java.util.List.of(StartCheck.said(finding.answer())),
                                true));
            }
            if (finding != null) {
                // A mirror is there, so the task starts from it, as a refresh that fails
                // already lets it.
                TaskLaunch.warn(
                        notices,
                        StartLines.PREFIX
                                + StartCheck.said(finding.answer())
                                + " This task starts from what the"
                                + " mirror holds, which may be behind, and approved work cannot go back until it is fixed.");
            }
        }
        return new StepOutcome.GoOn<>(new NotRefused());
    }
}
