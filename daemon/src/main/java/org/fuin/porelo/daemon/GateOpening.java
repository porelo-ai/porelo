package org.fuin.porelo.daemon;

import java.nio.file.Path;
import java.util.Set;
import org.fuin.porelo.app.account.ProjectSource;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.gate.GateNaming;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.contracts.daemon.common.Failed;
import org.fuin.porelo.contracts.daemon.common.ProjectRequired;
import org.fuin.porelo.contracts.http.InvalidParameter;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.gate.GitGate;
import org.jspecify.annotations.Nullable;

/**
 * Opens the gate a call names, in one order: the project it must name, then one this machine knows,
 * then an upstream git would not read as an option; each refusal is the contract's own error.
 */
final class GateOpening {

    private GateOpening() {}

    /**
     * Returns the project a call names, by its name and never by a path: a client cannot see this
     * machine's files, and the machine prefers the file it verified.
     *
     * @param name The project's name, "" when the call named none.
     * @param context The machine.
     * @return The project.
     * @throws ProjectRequired When the call names none.
     * @throws Failed When this machine knows no such project.
     */
    static Project project(final String name, final PoreloContext context) {
        if (name.isEmpty()) {
            throw new ProjectRequired();
        }
        final Path file;
        try {
            file = ProjectSource.require(context, name);
        } catch (final ProjectException ex) {
            throw new Failed(String.valueOf(ex.getMessage()));
        }
        return GateSupport.project(context.projectReader(), file);
    }

    /**
     * Returns the gate a call names, which must hold a mirror: only a task's start makes one, and a
     * call here reads or forwards.
     *
     * @param named The project, repository and upstream the call names.
     * @param context The machine.
     * @return The gate.
     */
    static GitGate gate(final GateNaming named, final PoreloContext context) {
        final GitGate gate = opened(named, context);
        GateSupport.held(gate);
        return gate;
    }

    /**
     * Builds the gate a call names, making nothing: its mirror may not be there.
     *
     * @param named The project, repository and upstream the call names.
     * @param context The machine.
     * @return The gate.
     * @throws InvalidParameter Naming {@code upstream} for one git would read as an option.
     */
    static GitGate opened(final GateNaming named, final PoreloContext context) {
        final Project project = project(named.project(), context);
        // Judged once the project is known: a call naming none is told that.
        final String upstream = upstream(named);
        return GateSupport.gate(
                context,
                project,
                GateSupport.repository(project, named.repositoryName()),
                upstream,
                null);
    }

    /**
     * Returns the gate a push waits at, forwarding where the push's start settled, unless the call
     * names an upstream.
     *
     * @param named The project, repository and upstream the call names.
     * @param push The push's name.
     * @param context The machine.
     * @return The gate.
     */
    static GitGate gateOf(final GateNaming named, final String push, final PoreloContext context) {
        final Project project = project(named.project(), context);
        final GitGate gate =
                GateSupport.gateOf(
                        context,
                        project,
                        GateSupport.repository(project, named.repositoryName()),
                        push,
                        upstream(named));
        GateSupport.held(gate);
        return gate;
    }

    private static @Nullable String upstream(final GateNaming named) {
        try {
            return named.upstreamAddress();
        } catch (final BadRequest ex) {
            throw new InvalidParameter(ex.field());
        }
    }

    /**
     * Returns the pushes waiting at the gate a call names that the upstream already has.
     *
     * @param named The project and repository the call names.
     * @param context The machine.
     * @return Their names.
     */
    static Set<String> alreadyUpstream(final GateNaming named, final PoreloContext context) {
        final Project project = project(named.project(), context);
        return GateSupport.alreadyUpstream(
                context, project, GateSupport.repository(project, named.repositoryName()));
    }
}
