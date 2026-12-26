package org.fuin.porelo.app.identity;

import java.io.IOException;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.fuin.porelo.app.account.AccountContext;
import org.fuin.porelo.app.account.ForgeServices;
import org.fuin.porelo.app.account.OrganizationAccess;
import org.fuin.porelo.app.account.OrganizationForge;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.organization.ForgeAddress;
import org.fuin.porelo.organization.IdentitySource;
import org.fuin.porelo.organization.OrganizationException;
import org.fuin.porelo.organization.OrganizationQuestions;
import org.fuin.porelo.organization.OrganizationUnreachable;
import org.fuin.porelo.organization.OrganizationWrites;
import org.fuin.porelo.organization.access.CommitSigning;
import org.fuin.porelo.organization.access.FetchAccess;
import org.fuin.porelo.organization.access.KeptStore;
import org.fuin.porelo.organization.access.OrganizationKeeping;
import org.jspecify.annotations.Nullable;

/** How the identity verbs reach the organization this machine's settings name. */
public final class IdentityOrganization {

    private static final Map<String, Integer> EXITS =
            Map.ofEntries(
                    Map.entry(OrganizationQuestions.Refused.USAGE, 64),
                    Map.entry(OrganizationQuestions.Refused.NOT_ALLOWED, 65),
                    Map.entry(OrganizationQuestions.Refused.MOVED_ON, 65),
                    Map.entry(OrganizationQuestions.Refused.LOCKED, 65),
                    Map.entry(OrganizationQuestions.Refused.EXISTS, 65),
                    Map.entry(OrganizationQuestions.Refused.LAST_OF_ITS_KIND, 65),
                    Map.entry(OrganizationQuestions.Refused.NO_CARD, 65),
                    Map.entry(OrganizationQuestions.Refused.REFUSED_STATE, 65),
                    Map.entry(OrganizationQuestions.Refused.NOT_FOUND, 66),
                    Map.entry(OrganizationQuestions.Refused.CANNOT_SAY, 69),
                    Map.entry(OrganizationQuestions.Refused.NO_KEY, 69),
                    Map.entry(OrganizationQuestions.Refused.NO_ORGANIZATION, 78));

    /** A reason nobody expects: the change may have been made. */
    private static final int FAILED = 70;

    /** How the adapter says its fetch failed, before anything could be pushed. */
    private static final String UNFETCHED = "cannot read the organization's repository";

    private IdentityOrganization() {
        throw new UnsupportedOperationException("Utility class");
    }

    /** The organization's writes, signing as they are told. */
    @FunctionalInterface
    public interface Writes {

        /**
         * Returns the writes.
         *
         * @param signing How the acting person signs.
         * @return The writes.
         */
        OrganizationWrites signingWith(CommitSigning signing);
    }

    /**
     * A store opened, and who it asks.
     *
     * @param store The store.
     * @param identities Who says whose keys are whose.
     * @param forge The forge a person's keys are listed on, or {@code null} when none is known.
     * @param writes Its writes.
     */
    public record Opened(
            KeptStore store, IdentitySource identities, @Nullable URI forge, Writes writes) {}

    /** Opens the store of an address; replaced by a test, which has no forge to ask. */
    @FunctionalInterface
    public interface Opener {
        Opened open(AccountContext context, OrganizationForge organization);
    }

    /**
     * What a read answered.
     *
     * @param address The organization's address, with no user part.
     * @param answers The answers.
     * @param opened The store it came from.
     * @param stale Whether this is the last trusted state, the store out of reach.
     */
    public record Reading(
            String address, OrganizationQuestions answers, Opened opened, boolean stale) {

        /** The revision the answers rest on, or {@code null} when nothing was accepted yet. */
        @Nullable String revision() {
            return answers.revision();
        }
    }

    /** A filing, which may throw what the adapter says. */
    @FunctionalInterface
    interface Filing {
        OrganizationWrites.Written file() throws IOException;
    }

    /**
     * Reads the organization for an answer: its last trusted state when the store cannot be
     * reached.
     *
     * @param context The machine.
     * @param opener How the store is opened.
     * @return What it answered, or {@code null} when this machine has no organization.
     * @throws IdentityChange.Refused By the contract's reasons, {@code cannot-say} with no state.
     * @throws IOException When something unexpected happened.
     */
    public static @Nullable Reading read(final AccountContext context, final Opener opener)
            throws IdentityChange.Refused, IOException {
        final Optional<OrganizationForge> organization = organization(context);
        if (organization.isEmpty()) {
            return null;
        }
        final String repository = organization.get().repository();
        final Opened opened = opened(context, opener, organization.get());
        try {
            return fetched(repository, opened);
        } catch (OrganizationUnreachable ex) {
            final Optional<OrganizationQuestions> last = opened.store().last();
            if (last.isEmpty()) {
                throw cannotSay(ex);
            }
            return new Reading(address(repository), last.get(), opened, true);
        }
    }

    /**
     * Reads the organization for a change, which rests on nothing stale.
     *
     * @param context The machine.
     * @param opener How the store is opened.
     * @return What it answered.
     * @throws IdentityChange.Refused 78 {@code no-organization} when this machine has none, 69
     *     {@code cannot-say} when the store cannot be reached.
     * @throws IOException When something unexpected happened.
     */
    public static Reading required(final AccountContext context, final Opener opener)
            throws IdentityChange.Refused, IOException {
        final Optional<OrganizationForge> organization = organization(context);
        if (organization.isEmpty()) {
            throw refused(
                    new OrganizationQuestions.Refused(
                            OrganizationQuestions.Refused.NO_ORGANIZATION,
                            "this machine has no organization: run porelo setup first",
                            null));
        }
        final String repository = organization.get().repository();
        final Opened opened = opened(context, opener, organization.get());
        try {
            return fetched(repository, opened);
        } catch (OrganizationUnreachable ex) {
            throw cannotSay(ex);
        }
    }

    /**
     * Reads the organization for a change when this machine has one.
     *
     * @param context The machine.
     * @param opener How the store is opened.
     * @return What it answered, or {@code null} when this machine has none.
     * @throws IdentityChange.Refused 69 {@code cannot-say} when the store cannot be reached.
     * @throws IOException When something unexpected happened.
     */
    public static @Nullable Reading requiredIfAny(final AccountContext context, final Opener opener)
            throws IdentityChange.Refused, IOException {
        return repository(context).isEmpty() ? null : required(context, opener);
    }

    /**
     * Reads the organization for a first card, which needs no state: a repository holding nothing
     * yet answers as a machine with none does.
     *
     * @param context The machine.
     * @param opener How the store is opened.
     * @return What it answered, or {@code null} when there is nothing to file in.
     * @throws IdentityChange.Refused 69 {@code cannot-say} when the store cannot be reached, or
     *     holds nothing although this machine read a state of it.
     * @throws IOException When something unexpected happened.
     */
    public static @Nullable Reading requiredUnlessEmpty(
            final AccountContext context, final Opener opener)
            throws IdentityChange.Refused, IOException {
        final Optional<OrganizationForge> organization = organization(context);
        if (organization.isEmpty()) {
            return null;
        }
        final String repository = organization.get().repository();
        final Opened opened = opened(context, opener, organization.get());
        try {
            return fetched(repository, opened);
        } catch (OrganizationUnreachable.Empty ex) {
            if (opened.store().last().isPresent()) {
                throw cannotSay(ex);
            }
            return null;
        } catch (OrganizationUnreachable ex) {
            throw cannotSay(ex);
        }
    }

    /** Opens the store, a refusal of the forge's adapter answered as the verbs answer theirs. */
    private static Opened opened(
            final AccountContext context, final Opener opener, final OrganizationForge organization)
            throws IdentityChange.Refused {
        try {
            return opener.open(context, organization);
        } catch (OrganizationQuestions.Refused ex) {
            throw refused(ex);
        }
    }

    private static Reading fetched(final String repository, final Opened opened)
            throws IdentityChange.Refused, IOException {
        try {
            return new Reading(
                    address(repository), opened.store().read(opened.identities()), opened, false);
        } catch (OrganizationQuestions.Refused ex) {
            throw refused(ex);
        } catch (OrganizationException | CommandException ex) {
            throw refused(
                    new OrganizationQuestions.Refused(
                            OrganizationQuestions.Refused.REFUSED_STATE,
                            String.valueOf(ex.getMessage()),
                            null));
        }
    }

    private static String address(final String repository) {
        return org.fuin.porelo.organization.ForgeAddress.withoutUserinfoIn(repository);
    }

    private static IdentityChange.Refused cannotSay(final IOException ex) {
        return new IdentityChange.Refused(
                69,
                OrganizationQuestions.Refused.CANNOT_SAY,
                "the organization cannot be reached, so nothing can be said of it: "
                        + ex.getMessage());
    }

    /**
     * Files a change, each way it can end named as the contract names it.
     *
     * @param filing The change.
     * @return What it made.
     * @throws IdentityChange.Refused With the contract's code and reason.
     */
    static OrganizationWrites.Written filed(final Filing filing) throws IdentityChange.Refused {
        return filed(filing, null);
    }

    /** Keeps a first card as the person's own, once the repository has refused its push. */
    @FunctionalInterface
    interface Keeping {
        /**
         * Keeps the card.
         *
         * @throws IOException If it cannot be kept.
         */
        void keep() throws IOException;
    }

    /**
     * Files a change as {@link #filed(Filing)} does. A first card the repository refuses to take is
     * kept then, and only then, so the person can propose it with {@code porelo org join}.
     *
     * @param filing The change.
     * @param keeping Keeps a first card, or {@code null} for any other change.
     * @return What it made.
     * @throws IdentityChange.Refused With the contract's code and reason.
     */
    static OrganizationWrites.Written filed(final Filing filing, final @Nullable Keeping keeping)
            throws IdentityChange.Refused {
        try {
            return filing.file();
        } catch (OrganizationQuestions.Refused ex) {
            // The adapter refuses before it pushes: what is left after a push is only a failure.
            throw refused(
                            OrganizationQuestions.Refused.NO_KEY.equals(ex.reason())
                                    ? new OrganizationQuestions.Refused(
                                            ex.reason(),
                                            ex.getMessage()
                                                    + ": serve it, then ask again with the same id,"
                                                    + " or begin again with a new id and another"
                                                    + " key",
                                            ex.revision())
                                    : ex)
                    .beforeAnyPush();
        } catch (OrganizationUnreachable ex) {
            final IdentityChange.Refused lost =
                    new IdentityChange.Refused(
                            69,
                            OrganizationQuestions.Refused.CANNOT_SAY,
                            ex instanceof OrganizationUnreachable.NotTaken
                                    ? ex.getMessage()
                                            + (keptForJoin(keeping)
                                                    ? "; your card is kept: run porelo org join to"
                                                            + " propose it, or ask again with the same id"
                                                    : ", so ask again with the same id")
                                    : "the organization cannot be reached; the change may have been"
                                            + " made, so ask again with the same id");
            throw String.valueOf(ex.getMessage()).startsWith(UNFETCHED)
                    ? lost.beforeAnyPush()
                    : lost;
        } catch (OrganizationException | CommandException ex) {
            throw new IdentityChange.Refused(
                    65,
                    OrganizationQuestions.Refused.REFUSED_STATE,
                    String.valueOf(ex.getMessage()));
        } catch (IOException ex) {
            throw new IdentityChange.Refused(ex);
        }
    }

    private static boolean keptForJoin(final @Nullable Keeping keeping) {
        if (keeping == null) return false;
        try {
            keeping.keep();
            return true;
        } catch (IOException ex) {
            // Unkept, the card cannot be proposed; the same id asked again still files it.
            return false;
        }
    }

    /**
     * Names a refusal of the adapter by the contract's exit code.
     *
     * @param refused The refusal.
     * @return It, as the verbs answer it.
     */
    static IdentityChange.Refused refused(final OrganizationQuestions.Refused refused) {
        final Map<String, @Nullable Object> more = new LinkedHashMap<>();
        more.put("revision", refused.revision());
        return new IdentityChange.Refused(
                EXITS.getOrDefault(refused.reason(), FAILED),
                refused.reason(),
                String.valueOf(refused.getMessage()),
                more);
    }

    /**
     * Opens the store as this machine does: the person's own credentials for the fetch and the
     * push, and the forge its address names for who holds which key.
     *
     * @param context The machine.
     * @param organization The address and the forge's adapter, which the token is found for and the
     *     directory opened with: the settings are not read again.
     * @return The store and who it asks.
     */
    public static Opened real(final AccountContext context, final OrganizationForge organization) {
        final String repository = organization.repository();
        final ForgeAddress origin;
        try {
            origin = ForgeAddress.of(repository);
        } catch (IllegalArgumentException ex) {
            throw new OrganizationQuestions.Refused(
                    OrganizationQuestions.Refused.USAGE,
                    "the organization's address in the settings is none",
                    null);
        }
        final FetchAccess access =
                OrganizationAccess.lent(
                        context,
                        context.environment().apply(OrganizationAccess.AGENT),
                        organization);
        final IdentitySource identities =
                ForgeServices.directory(
                        context,
                        organization,
                        origin,
                        OrganizationAccess.forgeToken(context, organization));
        return new Opened(
                OrganizationKeeping.found()
                        .open(
                                context.runner(),
                                repository,
                                access,
                                context.paths().xdg().state().resolve("organization")),
                identities,
                origin.forge(),
                signing ->
                        OrganizationKeeping.found()
                                .writes(
                                        context.runner(),
                                        repository,
                                        origin.organization(),
                                        access,
                                        identities,
                                        signing));
    }

    /**
     * Reads the organization this machine's settings name, with its forge's adapter: the one named,
     * or the one installed adapter that fits. It writes nothing.
     *
     * @param context The machine.
     * @return It, or empty when this machine has none.
     * @throws IdentityChange.Refused 64 as {@link #repository} does, 69 {@code cannot-say} when
     *     several adapters fit and the settings name none.
     * @throws IOException When the settings cannot be read.
     */
    static Optional<OrganizationForge> organization(final AccountContext context)
            throws IdentityChange.Refused, IOException {
        final Optional<OrganizationForge> stated = stated(context);
        return stated.isEmpty() ? stated : Optional.of(settled(context, stated.get()));
    }

    /** Returns an organization with its forge's adapter, as {@link #organization} does. */
    static OrganizationForge settled(final AccountContext context, final OrganizationForge stated)
            throws IdentityChange.Refused {
        try {
            return stated.settled(context);
        } catch (OrganizationQuestions.Refused ex) {
            throw new IdentityChange.Refused(
                    69, OrganizationQuestions.Refused.CANNOT_SAY, String.valueOf(ex.getMessage()));
        }
    }

    /** Reads what the settings state, their refusals answered as the verbs answer theirs. */
    static Optional<OrganizationForge> stated(final AccountContext context)
            throws IdentityChange.Refused, IOException {
        try {
            return OrganizationForge.stated(context);
        } catch (OrganizationQuestions.Refused ex) {
            throw new IdentityChange.Refused(64, ex.reason(), String.valueOf(ex.getMessage()));
        }
    }

    /**
     * Reads the address this machine's settings name.
     *
     * @param context The machine.
     * @return The address, or empty when this machine has no organization.
     * @throws IdentityChange.Refused 64 when the settings name another adapter, no forge repository
     *     address, or do not read.
     * @throws IOException When they cannot be read.
     */
    public static Optional<String> repository(final AccountContext context)
            throws IdentityChange.Refused, IOException {
        return stated(context).map(OrganizationForge::repository);
    }
}
