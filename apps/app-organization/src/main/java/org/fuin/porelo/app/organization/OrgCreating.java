package org.fuin.porelo.app.organization;

import java.io.IOException;
import java.util.Optional;
import java.util.UUID;
import org.fuin.porelo.app.account.AccountContext;
import org.fuin.porelo.app.account.GivenToken;
import org.fuin.porelo.app.account.OrganizationAccess;
import org.fuin.porelo.app.account.OrganizationForge;
import org.fuin.porelo.organization.OrganizationQuestions.Refused;
import org.fuin.porelo.organization.OrganizationUnreachable;
import org.fuin.porelo.organization.OrganizationWrites;
import org.jspecify.annotations.Nullable;

/**
 * Founds an organization from this machine: refuses to put one in the place of another unasked,
 * fills the empty repository, and settles the address in this machine's settings. It knows nothing
 * of a command line or of how the answer is shown.
 */
final class OrgCreating {

    /** The changes opened at an address, as far as founding needs them. */
    interface Opened {

        /**
         * Says who acts.
         *
         * @return The acting person.
         */
        OrganizationWrites.Acting acting();

        /**
         * Fills the empty repository.
         *
         * @param change The change.
         * @param card The founder's card.
         * @return What was written.
         * @throws IOException When the store cannot be written.
         */
        OrganizationWrites.Written create(OrganizationWrites.Change change, String card)
                throws IOException;
    }

    /** What the service needs of the machine, replaced by a test. */
    interface Parts {

        /**
         * Says which organization this machine has.
         *
         * @return What the settings state, or empty when it has none.
         * @throws IOException When the settings cannot be read.
         */
        Optional<OrganizationForge> held() throws IOException;

        /**
         * Settles the adapter of the forge at an address.
         *
         * @param address The organization's address.
         * @param named The adapter a person names, or {@code null}.
         * @param held What the settings state, or {@code null}.
         * @return The address with its adapter.
         * @throws Refused When several adapters fit and none is named.
         */
        OrganizationForge chosen(
                String address, @Nullable String named, @Nullable OrganizationForge held);

        /**
         * Reads this machine's own card.
         *
         * @return The card's text.
         * @throws IOException When it cannot be read.
         */
        String card() throws IOException;

        /**
         * Opens the changes at an address.
         *
         * @param organization The organization's address and its forge's adapter.
         * @return The opened changes.
         * @throws IOException When they cannot be opened.
         */
        Opened open(OrganizationForge organization) throws IOException;

        /**
         * Writes the address and its forge's adapter into this machine's settings.
         *
         * @param organization Both.
         * @throws IOException When they cannot be written.
         */
        void settle(OrganizationForge organization) throws IOException;

        /**
         * Says whether a token for the forge is declared on this machine.
         *
         * @param organization The organization at the forge.
         * @return Whether one is.
         */
        boolean hasToken(OrganizationForge organization);

        /**
         * Says whether this machine has a vault, which holds the token {@link #hasToken} looks for.
         *
         * @return Whether it has.
         */
        boolean hasVault();

        /**
         * Names the command that stores the token {@link #hasToken} looks for.
         *
         * @param organization The organization at the forge.
         * @return The step, the token given on standard input where it is a command.
         */
        OrganizationAccess.TokenStep tokenStep(OrganizationForge organization);
    }

    /**
     * What is asked of founding.
     *
     * @param address The organization's empty repository, settable.
     * @param id Names the change, or {@code null} for a fresh one.
     * @param replace Whether it may take the place of the organization this machine has.
     * @param forgeAdapter The adapter of the forge a person names, or {@code null}.
     */
    record Request(
            String address, @Nullable String id, boolean replace, @Nullable String forgeAdapter) {}

    private final Parts parts;

    OrgCreating(final Parts parts) {
        this.parts = parts;
    }

    /**
     * Wires the service to a machine.
     *
     * @param machine The machine.
     * @param founder Opens the changes at an address.
     * @param given The token a person offered.
     * @return The service.
     */
    static OrgCreating of(
            final AccountContext machine,
            final OrgCreateCommand.Founder founder,
            final GivenToken given) {
        return new OrgCreating(
                new Parts() {
                    @Override
                    public Optional<OrganizationForge> held() throws IOException {
                        return OrganizationForge.stated(machine);
                    }

                    @Override
                    public OrganizationForge chosen(
                            final String address,
                            final @Nullable String named,
                            final @Nullable OrganizationForge held) {
                        return OrgAccess.chosen(machine, address, named, held);
                    }

                    @Override
                    public String card() throws IOException {
                        return OrgWriting.ownCardText(machine);
                    }

                    @Override
                    public Opened open(final OrganizationForge organization) throws IOException {
                        final OrgWriting.Session session = founder.open(machine, organization);
                        return new Opened() {
                            @Override
                            public OrganizationWrites.Acting acting() {
                                return session.acting();
                            }

                            @Override
                            public OrganizationWrites.Written create(
                                    final OrganizationWrites.Change change, final String card)
                                    throws IOException {
                                return session.writes().createOrganization(change, card);
                            }
                        };
                    }

                    @Override
                    public boolean hasVault() {
                        return machine.hasVault();
                    }

                    @Override
                    public void settle(final OrganizationForge organization) throws IOException {
                        OrgAccess.settle(machine, organization);
                    }

                    @Override
                    public boolean hasToken(final OrganizationForge organization) {
                        return given.taken(organization) != null
                                || OrganizationAccess.forgeToken(machine, organization) != null;
                    }

                    @Override
                    public OrganizationAccess.TokenStep tokenStep(
                            final OrganizationForge organization) {
                        return OrganizationAccess.forgeTokenStep(machine, organization);
                    }
                });
    }

    /**
     * Founds the organization.
     *
     * @param request What is asked.
     * @return What was written.
     * @throws Refused When this machine has another organization and {@code replace} is not given,
     *     when the id is no id, or when the forge refuses or cannot say.
     * @throws IOException When a card, the store or the settings cannot be read or written.
     */
    OrganizationWrites.Written create(final Request request) throws IOException {
        final String address = request.address();
        // The same address goes on: the store says whether this is the same change asked again.
        final OrganizationForge held = parts.held().orElse(null);
        if (held != null && !held.repository().equals(address) && !request.replace()) {
            throw new Refused(
                    Refused.EXISTS,
                    "this machine has an organization already: --replace puts this one in its"
                            + " place",
                    null);
        }
        final OrganizationForge organization = parts.chosen(address, request.forgeAdapter(), held);
        final String card = parts.card();
        final Opened opened = parts.open(organization);
        final String named = request.id() == null ? "org-" + UUID.randomUUID() : request.id();
        final OrganizationWrites.Change change;
        try {
            change = new OrganizationWrites.Change(opened.acting(), null, named);
        } catch (IllegalArgumentException ex) {
            throw new Refused(Refused.USAGE, String.valueOf(ex.getMessage()), null);
        }
        final OrganizationWrites.Written written;
        try {
            written = opened.create(change, card);
        } catch (Refused ex) {
            throw needingToken(organization, ex);
        } catch (OrganizationUnreachable ex) {
            throw OrgAccess.unreached(
                    ex,
                    "the organization cannot be reached, and it may have been filled: ask"
                            + " again with --id "
                            + named,
                    address);
        }
        parts.settle(organization);
        return written;
    }

    /** The founder's ownership is the forge's to say, and it says so only to a token. */
    private Refused needingToken(final OrganizationForge organization, final Refused refused) {
        final String revision = refused.revision();
        final String standing = revision == null || revision.isEmpty() ? null : revision;
        if (!Refused.CANNOT_SAY.equals(refused.reason()) || parts.hasToken(organization)) {
            return new Refused(refused.reason(), String.valueOf(refused.getMessage()), standing);
        }
        if (!parts.hasVault()) {
            return new Refused(Refused.FORGE_TOKEN_NEEDED, GivenToken.NEEDED, standing);
        }
        final OrganizationAccess.TokenStep step = parts.tokenStep(organization);
        return new Refused(
                Refused.CANNOT_SAY,
                "the forge must say that you own this organization, and that takes a token: "
                        + step.text()
                        + (step.command() ? ", the token on standard input, then ask again" : ""),
                standing);
    }
}
