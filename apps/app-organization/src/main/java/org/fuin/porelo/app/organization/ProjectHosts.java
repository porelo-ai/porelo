package org.fuin.porelo.app.organization;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.fuin.porelo.app.account.AccountContext;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.account.OrganizationForge;
import org.fuin.porelo.app.account.OrganizationProjects;
import org.fuin.porelo.organization.OrganizationQuestions;
import org.fuin.porelo.organization.access.KeptStore;
import org.jspecify.annotations.Nullable;

/**
 * The host each project is placed on, as {@code project list} answers it, read from what this
 * machine keeps alone: a listing never reaches the network.
 *
 * <p>Read once for a whole listing.
 */
public final class ProjectHosts {

    /** Every placement known; {@code ""} for a project placed on none. */
    private final Map<String, String> known;

    /** Projects whose own host file does not say which host that is. */
    private final Set<String> unreadable;

    /** Whether a project named nowhere is known to be placed on none. */
    private final boolean complete;

    private ProjectHosts(
            final Map<String, String> known, final Set<String> unreadable, final boolean complete) {
        this.known = known;
        this.unreadable = unreadable;
        this.complete = complete;
    }

    /**
     * Reads them for this machine.
     *
     * @param context The machine.
     * @return Them.
     */
    public static ProjectHosts read(final AccountContext context) {
        return read(context, OrgAccess::real, OrganizationProjects.HOST_FILES);
    }

    /**
     * Reads them with the places a test gives.
     *
     * @param context The machine.
     * @param opener How the organization's store is opened.
     * @param hostFiles Where a host's files are.
     * @return Them.
     */
    static ProjectHosts read(
            final AccountContext context, final OrgAccess.Opener opener, final Path hostFiles) {
        final Map<String, String> known = new HashMap<>();
        final Set<String> unreadable = new HashSet<>();
        boolean complete = true;
        try {
            final Optional<OrganizationForge> organization = OrganizationForge.stated(context);
            if (organization.isPresent()) {
                final Optional<KeptStore.Checked> last =
                        opener.open(context, organization.orElseThrow()).store().lastChecked();
                // A kept read that waits has not read what came after, a placement too.
                complete = last.isPresent() && last.orElseThrow().answers().waiting().isEmpty();
                if (last.isPresent()) {
                    for (final OrganizationQuestions.Project project :
                            last.orElseThrow().answers().getProjects()) {
                        known.put(project.project(), none(project.host()));
                    }
                }
            }
        } catch (final IOException | RuntimeException ex) {
            // An unreadable organization says nothing of any project: never "on none".
            complete = false;
        }
        try {
            for (final OrganizationProjects.HostRead hosted :
                    new OrganizationProjects(
                                    context.paths().projects().organizationProjects(), hostFiles)
                            .hostedRows(System.getProperty("user.name"))) {
                final OrganizationProjects.Placed placed = hosted.placed();
                final String host = placed == null ? null : placed.host();
                if (host != null) {
                    known.putIfAbsent(hosted.project(), host);
                } else {
                    // It does not read, or a host carries it and does not say its own name.
                    unreadable.add(hosted.project());
                }
            }
        } catch (final IOException | RuntimeException ex) {
            complete = false;
        }
        return new ProjectHosts(Map.copyOf(known), Set.copyOf(unreadable), complete);
    }

    /**
     * Returns the host of a project.
     *
     * @param project Its name.
     * @return The host's name, {@code ""} when it is placed on none, or {@code null} when this
     *     machine cannot say.
     */
    public @Nullable String of(final String project) {
        final String host = known.get(project);
        if (host != null) {
            return host;
        }
        if (DefaultProject.NAME.equals(project)) {
            return "";
        }
        return complete && !unreadable.contains(project) ? "" : null;
    }

    private static String none(final @Nullable String host) {
        return host == null ? "" : host;
    }
}
