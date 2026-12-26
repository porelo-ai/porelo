package org.fuin.porelo.app.vault;

import java.io.IOException;
import org.fuin.porelo.app.account.OrganizationProjects;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.identity.IdentityChange;
import org.fuin.porelo.app.identity.IdentityOrganization;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.gate.MergeRefused;
import org.fuin.porelo.organization.OrganizationQuestions;
import org.jspecify.annotations.Nullable;

/**
 * Asks the person's organization which repository is a project's, whether or not the project was
 * ever started here.
 *
 * <p>An organization that cannot be read now is not one that names none: it is refused, a state
 * read earlier too, since the repository may have changed after it.
 */
public final class OrganizationRepository {

    private final PoreloContext context;

    private final IdentityOrganization.Opener opener;

    private final OrganizationProjects projects;

    /**
     * Constructor.
     *
     * @param context The machine.
     * @param opener How the organization's store is opened.
     * @param projects What a host's files say of a project.
     */
    public OrganizationRepository(
            final PoreloContext context,
            final IdentityOrganization.Opener opener,
            final OrganizationProjects projects) {
        this.context = context;
        this.opener = opener;
        this.projects = projects;
    }

    /**
     * Returns the address the organization names for a project.
     *
     * @param project The project's name.
     * @return The address, or {@code null} when this machine has no organization, or it does not
     *     list the project or files no address for it.
     * @throws MergeRefused.Unreadable When the organization cannot be read whole.
     */
    public @Nullable String of(final String project) {
        final IdentityOrganization.Reading reading;
        try {
            final OrganizationProjects.Placed host = projects.host(project);
            if (host != null) {
                return host.address();
            }
            reading = IdentityOrganization.read(context, opener);
            if (reading == null) {
                return null;
            }
            final OrganizationQuestions answers = reading.answers();
            if (reading.stale() || !answers.whole()) {
                throw unreadable(project);
            }
            return answers.getProjects().stream().anyMatch(each -> each.project().equals(project))
                    ? answers.getProjectRepository(project).orElse(null)
                    : null;
        } catch (final IdentityChange.Refused
                | IOException
                | OrganizationQuestions.Refused
                | CommandException ex) {
            throw unreadable(project);
        }
    }

    private static MergeRefused.Unreadable unreadable(final String project) {
        return new MergeRefused.Unreadable(
                "UNREADABLE",
                "your organization cannot be read now, so nothing can say which repository is "
                        + project
                        + "'s: nothing is merged until it can",
                "");
    }
}
