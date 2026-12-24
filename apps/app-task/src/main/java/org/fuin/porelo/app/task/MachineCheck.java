package org.fuin.porelo.app.task;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.fuin.porelo.app.base.PastaFloor;
import org.fuin.porelo.runtime.HookInstaller;
import org.fuin.porelo.runtime.container.Guarantee;
import org.jspecify.annotations.Nullable;

/**
 * Refuses a machine whose container runtime does not keep every {@link Guarantee} for a task, one
 * below podman's, OpenSSH's or pasta's floor, one where a task could not reach this host, or one
 * with unset commit hooks.
 *
 * <p>A start that finds the hooks missing or out of date registers them with podman before it goes
 * on, and says so; that write is not undone when a later step refuses.
 */
final class MachineCheck implements LaunchStep<Requested, MachineAccepted> {

    /** What the step asks of the machine. */
    interface Ports {

        /**
         * Returns the promises the machine's container runtime keeps for every task.
         *
         * @return The guarantees.
         */
        Set<Guarantee> guarantees();

        /**
         * Says why podman's version is below what Porelo works with.
         *
         * @return The refusal, or empty when it is new enough.
         */
        Optional<String> unsupportedPodman();

        /**
         * Asks the machine's OpenSSH for its version.
         *
         * @return What it answered.
         */
        OpenSshFloor.Found openSsh();

        /**
         * Asks the machine's pasta for the host loopback mapping option.
         *
         * @return What it answered.
         */
        PastaFloor.Found pasta();

        /**
         * Says why a task could not reach what serves it on this host.
         *
         * @return The refusal, or empty when it could, or when the runtime has no host here.
         */
        Optional<String> hostNetwork();

        /**
         * Returns the installer of podman's commit hooks.
         *
         * @return The installer.
         */
        HookInstaller hooks();
    }

    private final Ports ports;

    /**
     * Creates the step.
     *
     * @param ports What it asks of the machine.
     */
    MachineCheck(final Ports ports) {
        this.ports = ports;
    }

    /** {@inheritDoc} */
    @Override
    public StepOutcome<MachineAccepted> run(final Requested input, final StartNotices notices) {
        // First, before the hooks are written into the operator's configuration: a task starts
        // only where every protection Porelo counts on is kept, its work over a stop among them.
        final Optional<String> missing = RuntimeGuarantees.missing(ports.guarantees());
        if (missing.isPresent()) {
            return refused(missing.get());
        }
        final Optional<String> tooOld = ports.unsupportedPodman();
        if (tooOld.isPresent()) {
            // Refused rather than run with less than the guarantees Porelo describes. podman 4 has
            // no pasta, so a task could not reach a git gate on this host's loopback.
            // Ubuntu 24.04 LTS ships 4.9.3 and never will ship anything
            // newer - podman is in universe, and a stable release does not change major versions -
            // so this is a real refusal, and the way out is a newer distribution.
            return refused(tooOld.get());
        }
        // Beside podman's floor, before anything is made: otherwise this machine learns it from
        // whichever 'ssh-keygen -Y' fails first. One that cannot be read refuses nothing, and
        // doctor says so.
        if (ports.openSsh() instanceof OpenSshFloor.TooOld old) {
            return refused(old.refusal());
        }
        if (ports.pasta() instanceof PastaFloor.TooOld old) {
            return refused(old.refusal());
        }
        final Optional<String> unreached = ports.hostNetwork();
        if (unreached.isPresent()) {
            return refused(unreached.get());
        }
        if (!hooksReady(notices)) {
            return new StepOutcome.Refused<>(
                    new StartResult.Refused(StartRefusal.MACHINE_UNSUPPORTED, List.of(), false));
        }
        return new StepOutcome.GoOn<>(new MachineAccepted());
    }

    private static StepOutcome<MachineAccepted> refused(final String line) {
        return new StepOutcome.Refused<>(
                new StartResult.Refused(StartRefusal.MACHINE_UNSUPPORTED, List.of(line), false));
    }

    /**
     * Makes sure podman will run Porelo's hooks, repairing what a command may repair.
     *
     * <p><strong>Two of the four states are just "write the files".</strong> A user who has never
     * run {@code porelo setup}, and one whose descriptors an upgrade left behind, were both told to
     * go and run a command - and being told to run a command is a thing people forget, which is how
     * a machine ends up with an installation nobody completed. Doing it here costs nothing and
     * removes the remembering.
     *
     * <p><strong>Why this is not the package's job.</strong> podman reads hook descriptors per
     * user, so an install script running as root does not know whose configuration to write, and
     * putting a {@code hooks_dir} in the system configuration would point every user's podman at
     * Porelo - which is the {@code SHADOWED} offence Porelo refuses to tolerate in other people's
     * drop-ins. Here it runs as the user, in their own configuration, because they asked for a
     * task.
     *
     * <p><strong>Why the other two still refuse.</strong> Missing binaries are a broken
     * installation and writing descriptors would not fix them; a drop-in of somebody else's that
     * sorts later is theirs, and Porelo does not get to delete or reorder it. And the repair is
     * verified rather than assumed: what podman will do is asked again afterwards, because
     * installing cannot rule either of those out.
     *
     * @param notices Where a repair and a refusal are said.
     * @return {@code true} if a task may start.
     */
    boolean hooksReady(final StartNotices notices) {
        return !TaskLaunch.printed(hooksRefusal(notices), notices);
    }

    /**
     * Makes sure podman will run Porelo's hooks, as {@link #hooksReady(StartNotices)} does, saying
     * a repair.
     *
     * @param notices Where a repair is said.
     * @return Why a task may not start, or {@code null} when it may.
     */
    StartResult.@Nullable Refused hooksRefusal(final StartNotices notices) {

        final HookInstaller installer = ports.hooks();
        HookInstaller.Registration hooks = installer.registration();

        if (hooks == HookInstaller.Registration.MISSING
                || hooks == HookInstaller.Registration.STALE) {
            final boolean first = hooks == HookInstaller.Registration.MISSING;
            try {
                // Said out loud rather than done quietly: this writes into the operator's own
                // podman configuration, and somebody who removed the hooks on purpose should see
                // them come back rather than discover it later.
                final List<Path> written = installer.install();
                notices.notice(
                        Notice.said(
                                "hooks     "
                                        + (first ? "registered with podman" : "brought up to date")
                                        + ", "
                                        + written.size()
                                        + " files"));
                notices.flush();
            } catch (IOException ex) {
                return new StartResult.Refused(
                        StartRefusal.MACHINE_UNSUPPORTED,
                        List.of(
                                "the hooks could not be registered with podman: "
                                        + ex.getMessage()
                                        + " - try 'porelo setup'"),
                        false);
            }
            hooks = installer.registration();
        }

        if (hooks == HookInstaller.Registration.ACTIVE) {
            return null;
        }

        // Without the hooks the container comes up with no firewall at all. Saying so is the only
        // safe outcome: starting it anyway is the failure Porelo exists to prevent. The binaries
        // being present is not enough - podman has to be told to run them, and a later drop-in can
        // point it somewhere else.
        return new StartResult.Refused(
                StartRefusal.MACHINE_UNSUPPORTED,
                List.of(
                        switch (hooks) {
                            case MISSING ->
                                    "the hooks are not registered with podman,"
                                            + " run 'porelo setup' first";
                            case DANGLING ->
                                    "the hook descriptors name binaries that are not"
                                            + " installed, run 'porelo setup' again";
                            case SHADOWED ->
                                    "another containers.conf.d drop-in points hooks_dir at "
                                            + installer.effectiveHooksDirectories()
                                            + ", so Porelo's hooks would not run";
                            // Names the files, because "run setup again" after an upgrade that
                            // changed nothing visible reads like superstition until you can see
                            // what differs.
                            case STALE ->
                                    "the installed hook files are from a different version of"
                                            + " Porelo, run 'porelo setup' again - "
                                            + installer.outdated();
                            case ACTIVE -> "";
                        }),
                false);
    }
}
