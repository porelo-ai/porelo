package org.fuin.porelo.app.model;

import java.io.IOException;
import java.nio.file.Path;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.messaging.HostKinds;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.gate.GitGate;

/** The gate of a machine laid out as a host by a test, its installation's record read as root's. */
public final class HostGates {

    private HostGates() {}

    /**
     * Builds the gate of one of a project's repositories on a host.
     *
     * @param context The machine.
     * @param project The project.
     * @param repository The repository's name.
     * @param forgeConf The host's forge file; the installation's record is written beside it.
     * @return The gate.
     * @throws IOException When the record cannot be written.
     */
    public static GitGate onHost(
            final PoreloContext context,
            final Project project,
            final String repository,
            final Path forgeConf)
            throws IOException {
        HostKinds.record(forgeConf.getParent(), "host");
        return GateSupport.gate(
                context,
                project,
                GateSupport.repository(project, repository),
                null,
                null,
                forgeConf,
                HostKinds.AS_ROOTS);
    }
}
