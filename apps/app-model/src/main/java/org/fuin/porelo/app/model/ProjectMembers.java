package org.fuin.porelo.app.model;

import java.io.IOException;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.core.project.Project;

/**
 * Who a project of the organization has, and what it says to a transport.
 *
 * <p>The people are the project's signing keys, as the last start placed them or as a host says
 * them now. A locked member and a person with no accepted card have no row there, so a current row
 * is what being admitted means. A project of this machine alone has nobody listed and no check.
 */
public final class ProjectMembers {

    /** Why a transport gets no settings, or a person is not let in. */
    public static class Withheld extends Exception {

        private static final long serialVersionUID = 1L;

        Withheld(final String message) {
            super(message);
        }
    }

    /**
     * A project of the organization whose transport gets no settings from the project or from any
     * host: it has no conversation. Its tasks start, and their agents cannot talk to each other;
     * empty settings would start the account's own conversation instead.
     */
    public static final class NoConversation extends Withheld {

        private static final long serialVersionUID = 1L;

        NoConversation(final String message) {
            super(message);
        }
    }

    private ProjectMembers() {}

    /**
     * Returns what a project says to one transport: its {@code project.yml}, and for a project of
     * the organization, what the host says to that transport, the project's own keys winning.
     *
     * @param context The machine.
     * @param project The project.
     * @param scheme The transport.
     * @return The settings.
     * @throws NoConversation For a project of the organization whose transport gets no settings
     *     from either place: it has no conversation.
     * @throws Withheld When what is placed of the project does not read.
     */
    public static Map<String, Object> settings(
            final PoreloContext context, final Project project, final String scheme)
            throws Withheld {
        final Map<String, Object> settings = new LinkedHashMap<>();
        if (project.mail().transports().get(scheme) instanceof Map<?, ?> declared) {
            declared.forEach((key, value) -> settings.put(String.valueOf(key), value));
        }
        final OrganizationProjects.Placed placed;
        try {
            placed = OrganizationProjects.of(context).find(project.name());
        } catch (final IOException ex) {
            throw new Withheld(
                    "what is placed of " + project.name() + " does not read: " + ex.getMessage());
        }
        if (placed == null) {
            return settings;
        }
        final OrganizationProjects.Transport host = placed.transport();
        if (host != null && host.adapter().equals(scheme)) {
            host.settings().forEach(settings::putIfAbsent);
        }
        if (settings.isEmpty()) {
            throw new NoConversation(
                    project.name()
                            + " gives no settings to the transport '"
                            + scheme
                            + "' under 'mail.transports', and this machine is no host running one");
        }
        return settings;
    }

    /**
     * Returns the logins a host admits to a project whose conversation the host runs itself, for a
     * transport that offers no members verb.
     *
     * <p>There a person's own account is made only through the host's gate, by that login alone, so
     * the account a transport names is the person's host login. Elsewhere anybody holding the
     * transport's registration token could make one by that name.
     *
     * <p>Both the transport and the logins come from the host's file alone. This account's own
     * record of the last start is not asked: the account may write it, and it keeps the transport
     * and the keys of a person the host has since locked out.
     *
     * @param projects The organization's projects on this machine.
     * @param project The project.
     * @param scheme The transport.
     * @return The logins with a current key in the host's file; none where the host runs no such
     *     transport for the project, or the host's file does not read for this person.
     * @throws Withheld When the host's file is there and does not read.
     */
    public static Set<String> admittedOnTheHost(
            final OrganizationProjects projects, final Project project, final String scheme)
            throws Withheld {
        if (project.mail().transports().get(scheme) instanceof Map<?, ?> declared
                && !declared.isEmpty()) {
            return Set.of();
        }
        final OrganizationProjects.Placed host;
        try {
            host = projects.host(project.name());
        } catch (final IOException ex) {
            throw new Withheld(
                    "what the host placed of "
                            + project.name()
                            + " does not read: "
                            + ex.getMessage());
        }
        if (host == null
                || host.transport() == null
                || !host.transport().adapter().equals(scheme)) {
            return Set.of();
        }
        final Set<String> admitted = new LinkedHashSet<>();
        for (final OrganizationProjects.Key key : host.holding(LocalDate.now(ZoneOffset.UTC))) {
            admitted.add(key.login());
        }
        return admitted;
    }

    /**
     * Returns the logins with a current key in a project.
     *
     * @param context The machine.
     * @param project The project's name.
     * @return Them; none for a project of this machine alone.
     * @throws Withheld When what is placed of it does not read.
     */
    public static Set<String> admitted(final PoreloContext context, final String project)
            throws Withheld {
        final Set<String> admitted = new LinkedHashSet<>();
        for (final OrganizationProjects.Key key : current(context, project)) {
            admitted.add(key.login());
        }
        return admitted;
    }

    /**
     * Tells whether a project is the organization's, as a start placed it here.
     *
     * @param context The machine.
     * @param project The project's name.
     * @return {@code true} when a start placed it.
     * @throws Withheld When what is placed of it does not read.
     */
    public static boolean listed(final PoreloContext context, final String project)
            throws Withheld {
        return placed(context, project) != null;
    }

    /**
     * Refuses a login before any account is made or reset unless the project has them.
     *
     * @param context The machine.
     * @param project The project's name.
     * @param login The person asking to join.
     * @throws Withheld When a project of the organization has no current key of theirs.
     */
    public static void requireAdmitted(
            final PoreloContext context, final String project, final String login) throws Withheld {
        if (listed(context, project) && !admitted(context, project).contains(login)) {
            throw new Withheld("'" + login + "' is not admitted to " + project);
        }
    }

    /**
     * Returns the keys allowed to certify a project's tasks.
     *
     * @param context The machine.
     * @param project The project's name.
     * @return Its current keys; none for a project of this machine alone, or one that does not
     *     read.
     */
    public static List<String> certifiers(final PoreloContext context, final String project) {
        final List<String> keys = new ArrayList<>();
        try {
            for (final OrganizationProjects.Key key : current(context, project)) {
                keys.add(key.key());
            }
        } catch (final Withheld ex) {
            return List.of();
        }
        return List.copyOf(keys);
    }

    private static List<OrganizationProjects.Key> current(
            final PoreloContext context, final String project) throws Withheld {
        final OrganizationProjects.Placed placed = placed(context, project);
        return placed == null ? List.of() : placed.holding(LocalDate.now(ZoneOffset.UTC));
    }

    private static OrganizationProjects.@org.jspecify.annotations.Nullable Placed placed(
            final PoreloContext context, final String project) throws Withheld {
        try {
            return OrganizationProjects.of(context).find(project);
        } catch (final IOException ex) {
            throw new Withheld(
                    "what is placed of " + project + " does not read: " + ex.getMessage());
        }
    }
}
