package org.fuin.porelo.app.task;

import java.util.List;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.fuin.porelo.app.base.GvisorInstallation;
import org.fuin.porelo.core.feature.FeatureLocks;
import org.fuin.porelo.core.feature.Features;
import org.fuin.porelo.core.process.Scope;
import org.fuin.porelo.core.project.TaskRuntime;
import org.jspecify.annotations.Nullable;

/**
 * Says whether a runtime can carry a task on this machine, and if not, why and what helps. A first
 * start, one that brings a stopped task back, the check before a start and doctor all ask it here,
 * so none of them promises what another refuses. No answer names another runtime to take instead.
 */
public final class RuntimeCheck {

    /**
     * What it reads.
     *
     * @param gvisor How gVisor is installed.
     * @param features The machine's feature locks.
     * @param bounds Whether this account can hold a process within bounds of its own.
     */
    record Parts(
            Supplier<GvisorInstallation.Found> gvisor,
            FeatureLocks features,
            BooleanSupplier bounds) {

        /** What a command and the daemon read. */
        static Parts here(final FeatureLocks features) {
            return new Parts(
                    () -> GvisorInstallation.here().read(),
                    features,
                    () -> Scope.available(System::getenv));
        }
    }

    private final Parts parts;

    RuntimeCheck(final Parts parts) {
        this.parts = parts;
    }

    /**
     * Returns the check of this machine.
     *
     * @return The check.
     */
    public static RuntimeCheck here() {
        return here(FeatureLocks.system());
    }

    /** The check of this machine with the feature locks its caller asks. */
    static RuntimeCheck here(final FeatureLocks features) {
        return new RuntimeCheck(Parts.here(features));
    }

    /**
     * Says why a task cannot start on the runtime its container was made for.
     *
     * @param recorded The word recorded with the container, or {@code null} for none.
     * @return The refusal, or empty when it can.
     */
    Optional<StartResult.Refused> refusalOf(final @Nullable String recorded) {
        if (recorded == null) {
            return Optional.empty();
        }
        return TaskRuntime.of(recorded)
                .map(this::refusal)
                .orElseGet(
                        () ->
                                Optional.of(
                                        unsupported(
                                                "it was made for a runtime this Porelo does not"
                                                        + " know; update Porelo")));
    }

    /**
     * Says why a task cannot start on a runtime here. Nothing is made or changed by asking.
     *
     * @param runtime The runtime.
     * @return The refusal, or empty when it can.
     */
    Optional<StartResult.Refused> refusal(final TaskRuntime runtime) {
        if (runtime == TaskRuntime.STANDARD) {
            return Optional.empty();
        }
        final Optional<StartResult.Refused> takenOut =
                StartFeatures.check(
                        parts.features(),
                        Features.GVISOR,
                        StartRefusal.GVISOR_BEING_TAKEN_OUT,
                        "gVisor");
        if (takenOut.isPresent()) {
            return takenOut;
        }
        return fault().map(RuntimeCheck::unsupported);
    }

    /**
     * Says what keeps this machine from carrying a gVisor task, a removal under way left out.
     *
     * @return One line with what helps, or empty when nothing does.
     */
    public Optional<String> fault() {
        final GvisorInstallation.Found found = parts.gvisor().get();
        final Optional<String> installed =
                switch (found.state()) {
                    case ABSENT ->
                            Optional.of(
                                    "gVisor is not installed; an administrator installs "
                                            + GvisorInstallation.RELEASE
                                            + " with '"
                                            + GvisorInstallation.INSTALL
                                            + "'");
                    case PARTIAL ->
                            Optional.of(
                                    "gVisor "
                                            + (found.release() == null ? "" : found.release() + " ")
                                            + "is installed incompletely, missing "
                                            + String.join(", ", found.missing())
                                            + "; an administrator installs "
                                            + GvisorInstallation.RELEASE
                                            + " with '"
                                            + GvisorInstallation.INSTALL
                                            + "'");
                    case UNREAD ->
                            Optional.of(
                                    "gVisor's files cannot be trusted ("
                                            + found.reason()
                                            + "); an administrator puts that right, then"
                                            + " installs "
                                            + GvisorInstallation.RELEASE
                                            + " with '"
                                            + GvisorInstallation.INSTALL
                                            + "'");
                    case INSTALLED -> Optional.empty();
                };
        if (installed.isPresent() || parts.bounds().getAsBoolean()) {
            return installed;
        }
        return Optional.of(
                "a gVisor task runs only within its memory, processor and process limits, and this"
                        + " account has no systemd user manager to hold them; 'loginctl"
                        + " enable-linger' starts one");
    }

    private static StartResult.Refused unsupported(final String line) {
        return new StartResult.Refused(
                StartRefusal.MACHINE_UNSUPPORTED,
                List.of("this machine cannot run the task under its runtime: " + line),
                true);
    }
}
