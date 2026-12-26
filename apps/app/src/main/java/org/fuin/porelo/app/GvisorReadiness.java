package org.fuin.porelo.app;

import java.nio.file.Files;
import java.util.List;
import java.util.Optional;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.account.ProjectSource;
import org.fuin.porelo.app.base.GvisorInstallation;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.identity.Probe;
import org.fuin.porelo.app.task.RuntimeCheck;
import org.fuin.porelo.app.taskstate.TaskLacks;
import org.fuin.porelo.core.project.TaskRuntime;

/**
 * Says whether this machine can run a gVisor task and what such a task lacks here. Only a project
 * of this account that asks for gVisor makes a machine that cannot a fault.
 *
 * @param found How gVisor is installed.
 * @param fault What keeps this machine from carrying a gVisor task, or empty.
 * @param asking The names of this account's projects that ask for it.
 */
record GvisorReadiness(
        GvisorInstallation.Found found, Optional<String> fault, List<String> asking) {

    /** The finding's name. */
    static final String NAME = "gvisor";

    /** Copies the names. */
    GvisorReadiness {
        asking = List.copyOf(asking);
    }

    /** Reads this machine and the account's project files. */
    static GvisorReadiness of(final PoreloContext context) {
        return new GvisorReadiness(
                GvisorInstallation.here().read(), RuntimeCheck.here().fault(), asking(context));
    }

    /** The projects of this account that ask for gVisor, wherever it has them from. */
    static List<String> asking(final PoreloContext context) {
        final ProjectSource.Parts source = ProjectSource.Parts.of(context);
        return ProjectSource.names(context).stream()
                // Porelo writes that one itself, and never for gVisor.
                .filter(name -> !DefaultProject.is(name))
                .filter(name -> asks(context, source, name))
                .sorted()
                .toList();
    }

    private static boolean asks(
            final PoreloContext context, final ProjectSource.Parts source, final String name) {
        try {
            final java.nio.file.Path file = ProjectSource.resolve(source, name).file();
            return file != null
                    && Files.isRegularFile(file)
                    && context.projectReader().read(file).runtime() == TaskRuntime.GVISOR;
        } catch (final RuntimeException ex) {
            // A file that does not read has its own line, and starts no task until it does.
            return false;
        }
    }

    /**
     * Returns doctor's line.
     *
     * @return Missing where a project asks for gVisor and this machine cannot run it, else ok.
     */
    Probe probe() {
        if (fault.isEmpty()) {
            return Probe.ok(
                    NAME,
                    found.release()
                            + (found.older()
                                    ? ", older than "
                                            + GvisorInstallation.RELEASE
                                            + ", which this Porelo names; '"
                                            + GvisorInstallation.INSTALL
                                            + "' raises it"
                                    : "")
                            + "; a gVisor task lacks "
                            + TaskLacks.SECURITY_LABEL);
        }
        if (asking.isEmpty()) {
            return Probe.ok(
                    NAME,
                    found.state() == GvisorInstallation.State.ABSENT
                            ? "not installed, and no project of this account asks for it"
                            : fault.get() + "; no project of this account asks for it");
        }
        return Probe.missing(
                NAME, fault.get() + "; asked for by " + String.join(", ", asking), action());
    }

    private String action() {
        return found.state() == GvisorInstallation.State.INSTALLED
                ? "loginctl enable-linger"
                : GvisorInstallation.INSTALL;
    }

    /**
     * Returns what an administrator runs before this account's gVisor projects can start a task.
     *
     * @return The command, or empty when none asks for it or it is installed.
     */
    Optional<String> rootCommand() {
        return asking.isEmpty() || found.state() == GvisorInstallation.State.INSTALLED
                ? Optional.empty()
                : Optional.of(GvisorInstallation.INSTALL);
    }
}
