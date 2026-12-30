package org.fuin.porelo.app.task;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.account.IdentityStore;
import org.fuin.porelo.app.account.OrganizationProjects;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.identity.IdentityChange;
import org.fuin.porelo.app.identity.IdentityFacts;
import org.fuin.porelo.app.identity.IdentityOrganization;
import org.fuin.porelo.app.messaging.HostPerson;
import org.fuin.porelo.app.model.ProjectMembers;
import org.fuin.porelo.vault.CardException;
import org.fuin.porelo.vault.PersonCard;
import org.jspecify.annotations.Nullable;

/**
 * Says whose keys certify a project's tasks: the organization's for a project of one, the person's
 * own for a project of no organization on their own machine.
 *
 * <p>The person's own key is answered only once it was seen that no organization has the project.
 * An organization out of reach, one whose listing does not read and one that names no key all leave
 * the project without a certifier, never with the person's key.
 */
public final class ProjectCertifiers {

    /** Whose keys certify a project's tasks. */
    public sealed interface Answer {

        /**
         * Returns the keys.
         *
         * @return Them, empty when nobody may certify.
         */
        List<String> keys();

        /**
         * The project is an organization's, or {@code default}, which names no certifier.
         *
         * @param keys Its keys that hold today, which may be none.
         */
        record Listed(List<String> keys) implements Answer {}

        /**
         * The project is of no organization, and this machine is its person's own.
         *
         * @param key The key of the person's card.
         */
        record Own(String key) implements Answer {

            @Override
            public List<String> keys() {
                return List.of(key);
            }
        }

        /**
         * Nobody may certify.
         *
         * @param unsaid Whether it could not be said whose the project is.
         * @param why Why, in words for a person.
         */
        record Nobody(boolean unsaid, String why) implements Answer {

            @Override
            public List<String> keys() {
                return List.of();
            }
        }
    }

    private final PoreloContext context;

    private final IdentityOrganization.Opener opener;

    private final BooleanSupplier host;

    /** Public for the tests that use it, which live in another package. */
    public ProjectCertifiers(
            final PoreloContext context,
            final IdentityOrganization.Opener opener,
            final BooleanSupplier host) {
        this.context = context;
        this.opener = opener;
        this.host = host;
    }

    /**
     * Returns them for this machine.
     *
     * @param context The machine.
     * @return Them.
     */
    public static ProjectCertifiers of(final PoreloContext context) {
        return new ProjectCertifiers(
                context, IdentityOrganization::real, () -> new HostPerson(context).present());
    }

    /**
     * Says whose keys certify a project's tasks now.
     *
     * @param project The project's name.
     * @return The answer.
     */
    public Answer certifying(final String project) {
        if (DefaultProject.is(project)) {
            return new Answer.Listed(List.of());
        }
        final OrganizationProjects projects = OrganizationProjects.of(context);
        final IdentityOrganization.@Nullable Reading organization;
        try {
            if (placed(projects, project)) {
                return new Answer.Listed(ProjectMembers.certifiers(context, project));
            }
            if (host.getAsBoolean()) {
                return new Answer.Nobody(
                        false, "this host has no organization that lists " + project);
            }
            try {
                organization = IdentityOrganization.read(context, opener);
            } catch (final IdentityChange.Refused ex) {
                return new Answer.Nobody(
                        true,
                        "your organization cannot say whether it has "
                                + project
                                + ": "
                                + ex.getMessage());
            }
            final String unsaid = organizationsWord(organization, project);
            if (unsaid != null) {
                return new Answer.Nobody(true, unsaid);
            }
            final Answer own = own(project, organization);
            // Asked last, after everything that takes time: a start may have placed it meanwhile.
            return placed(projects, project)
                    ? new Answer.Listed(ProjectMembers.certifiers(context, project))
                    : own;
        } catch (final IOException | HostPerson.Refused ex) {
            return new Answer.Nobody(
                    true,
                    "whether an organization has "
                            + project
                            + " cannot be said: "
                            + ex.getMessage());
        }
    }

    /** Whether an organization placed the project here; its absence has to be seen. */
    private boolean placed(final OrganizationProjects projects, final String project)
            throws IOException {
        if (projects.organizations(project)) {
            return true;
        }
        if (!Files.notExists(
                context.paths().projects().organizationProjects().resolve(project + ".json"),
                LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("its listing cannot be looked up");
        }
        return false;
    }

    /** Why this account's organization leaves it open whose the project is, or {@code null}. */
    private static @Nullable String organizationsWord(
            final IdentityOrganization.@Nullable Reading reading, final String project) {
        if (reading == null) {
            return null;
        }
        if (reading.stale() || !reading.answers().whole()) {
            return "your organization is out of reach, so it cannot be said whether it has "
                    + project;
        }
        return reading.answers().getProjects().stream()
                        .anyMatch(each -> each.project().equals(project))
                ? project + " is your organization's, and no start has taken it here yet"
                : null;
    }

    private Answer own(
            final String project, final IdentityOrganization.@Nullable Reading organization) {
        final Optional<PersonCard> card;
        try {
            card = new IdentityStore(context).card();
        } catch (final IOException | CardException ex) {
            return new Answer.Nobody(
                    false, "your identity card does not read: " + ex.getMessage() + anew());
        }
        if (card.isEmpty()) {
            return new Answer.Nobody(
                    false,
                    project
                            + " is in no organization, so your own key certifies its tasks, and you"
                            + " have no identity card here that names it: run 'porelo identity"
                            + " create'");
        }
        if (!card.get().signedAsItMustBe()) {
            return new Answer.Nobody(
                    false, "your identity card is not signed as it must be" + anew());
        }
        if (!LocalDate.now(ZoneOffset.UTC).isBefore(card.get().expires())) {
            return new Answer.Nobody(
                    false,
                    "your identity card ended on "
                            + card.get().expires()
                            + ": run 'porelo identity renew'");
        }
        try {
            if (IdentityFacts.revoked(context, organization, card.get().key())) {
                return new Answer.Nobody(
                        false, "the key of your identity card is revoked" + anew());
            }
        } catch (final IOException ex) {
            return new Answer.Nobody(
                    false,
                    "whether the key of your identity card is revoked cannot be said: "
                            + ex.getMessage());
        }
        return new Answer.Own(card.get().key());
    }

    /** The way to a card that counts where one is kept that does not: create replaces none. */
    private String anew() {
        return ": move "
                + new IdentityStore(context).cardFile()
                + " away and run 'porelo identity create'";
    }
}
