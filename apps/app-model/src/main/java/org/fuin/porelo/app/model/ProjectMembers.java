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
import org.fuin.porelo.app.account.OrganizationProjects;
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
     * A project of the organization that no host on this machine places: it has no conversation.
     * Its tasks start, and their agents cannot talk to each other; empty settings would start the
     * account's own conversation instead.
     */
    public static final class NoConversation extends Withheld {

        private static final long serialVersionUID = 1L;

        NoConversation(final String message) {
            super(message);
        }
    }

    private ProjectMembers() {}

    /**
     * Returns what a project says to one transport: nothing, for a project of this machine alone
     * and for one a host on this machine places alike. The transport keeps the conversation on this
     * machine's own homeserver, where its own setup makes the room.
     *
     * @param context The machine.
     * @param project The project.
     * @param scheme The transport.
     * @return The settings, empty.
     * @throws NoConversation For a project of the organization that no host on this machine places:
     *     it has no conversation.
     * @throws Withheld When the project's file still declares settings for the transport, or what
     *     is placed of the project does not read.
     */
    public static Map<String, Object> settings(
            final PoreloContext context, final Project project, final String scheme)
            throws Withheld {
        refuseDeclared(project, scheme);
        return leaving(context, project, scheme);
    }

    /**
     * Returns what a project says to one transport to take down what an older start made of its
     * conversation: as {@link #settings}, without refusing a project whose file still declares
     * settings for it, which only a start or a setting refuses.
     *
     * @param context The machine.
     * @param project The project.
     * @param scheme The transport.
     * @return The settings, empty.
     * @throws NoConversation For a project of the organization that no host on this machine places.
     * @throws Withheld When what is placed of the project does not read.
     */
    public static Map<String, Object> leaving(
            final PoreloContext context, final Project project, final String scheme)
            throws Withheld {
        final OrganizationProjects projects = OrganizationProjects.of(context);
        final boolean kept;
        try {
            kept = projects.find(project.name()) == null || projects.host(project.name()) != null;
        } catch (final IOException ex) {
            throw new Withheld(
                    "what is placed of " + project.name() + " does not read: " + ex.getMessage());
        }
        if (!kept) {
            throw new NoConversation(
                    project.name()
                            + " has no conversation on the transport '"
                            + scheme
                            + "': no host on this machine places it");
        }
        return new LinkedHashMap<>();
    }

    /**
     * Refuses a project whose file still declares settings for a transport: a conversation is kept
     * only on this machine's own homeserver, which the host names, never one a project file names.
     */
    private static void refuseDeclared(final Project project, final String scheme) throws Withheld {
        final String declared = declared(project, scheme);
        if (declared != null) {
            throw new Withheld(declared);
        }
    }

    /**
     * Says why a project's file is refused for the settings it declares for a transport.
     *
     * @param project The project.
     * @param scheme The transport.
     * @return The sentence, or {@code null} when the file declares none for it.
     */
    public static @org.jspecify.annotations.Nullable String declared(
            final Project project, final String scheme) {
        if (project.mail().transports().get(scheme) instanceof Map<?, ?> declared
                && !declared.isEmpty()) {
            return project.name()
                    + "'s project file declares settings under 'mail.transports."
                    + scheme
                    + "', which Porelo no longer reads: a conversation is kept on this"
                    + " machine's own homeserver alone; leave 'mail.transports."
                    + scheme
                    + "' empty";
        }
        return null;
    }

    /**
     * Returns the logins a host admits to a project it places on this machine, for a transport that
     * offers no members verb.
     *
     * <p>There a person's own account is made only through the host's gate, by that login alone, so
     * the account a transport names is the person's host login. Elsewhere anybody holding the
     * transport's registration token could make one by that name.
     *
     * <p>The holders of a current key there are admitted on every transport of this machine that
     * keeps no member list of its own, whichever it is: transports are installed by the machine's
     * administrator, so one there is trusted as the host is.
     *
     * <p>The logins come from the host's file alone. This account's own record of the last start is
     * not asked: the account may write it, and it keeps the keys of a person the host has since
     * locked out.
     *
     * @param projects The organization's projects on this machine.
     * @param project The project.
     * @param scheme The transport.
     * @return The logins with a current key in the host's file; none where no host places the
     *     project, or the host's file does not read for this person.
     * @throws Withheld When the project's file still declares settings for the transport, or the
     *     host's file is there and does not read.
     */
    public static Set<String> admittedOnTheHost(
            final OrganizationProjects projects, final Project project, final String scheme)
            throws Withheld {
        refuseDeclared(project, scheme);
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
        if (host == null) {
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

    /**
     * Tells whether it was seen that no organization placed a project here. A project without a
     * certifier may still be an organization's: its listing may name nobody, or not read.
     *
     * @param context The machine.
     * @param project The project's name.
     * @return {@code false} too when what is placed of it does not read or cannot be looked up.
     */
    public static boolean placedByNone(final PoreloContext context, final String project) {
        final OrganizationProjects projects = OrganizationProjects.of(context);
        try {
            return !projects.organizations(project)
                    && java.nio.file.Files.notExists(
                            projects.recordOf(project), java.nio.file.LinkOption.NOFOLLOW_LINKS);
        } catch (final IOException ex) {
            return false;
        }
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
