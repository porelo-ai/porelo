package org.fuin.porelo.app.model;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.build.api.ForgeContracts;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialException;
import org.fuin.porelo.ecosystem.api.NotOffered;
import org.fuin.porelo.ecosystem.api.Offer;
import org.jspecify.annotations.Nullable;

/**
 * The credentials a build tool's own settings offer for a repository or a mirror, as proposals a
 * person stores with one confirmation each: a record at the offered address and path for the
 * built-in adapter {@code packages}, its secret written to the vault at once and never shown,
 * logged or put on a command line.
 */
public final class OfferedCredentials {

    /** The longest credential id. */
    private static final int ID_LENGTH = 63;

    /** Why an offer at an address only the checkout names is left out. */
    public static final String CHECKOUT_ONLY = "only the checkout names this address";

    private OfferedCredentials() {}

    /**
     * One offer, as the person is asked about it.
     *
     * @param adapter The ecosystem adapter that offered it.
     * @param offer What it offered.
     * @param id The credential id Porelo suggests, made from the offer's id.
     * @param record The record that would be stored; it holds no secret.
     */
    public record Proposed(String adapter, Offer offer, String id, Credential record) {

        /**
         * Returns it as the draft's answer carries it, with no secret.
         *
         * @return Its fields.
         */
        public Map<String, Object> asMap() {
            final Map<String, Object> map = new LinkedHashMap<>();
            map.put("id", id);
            map.put("offer", offer.id());
            map.put("adapter", adapter);
            map.put("instance", record.instance().asMap());
            map.put("kind", offer.kind().wire());
            map.put("login", offer.login());
            map.put("header", offer.header());
            map.put("where", where(offer.file(), offer.line(), offer.origin()));
            map.put("typed", offer.typed());
            return map;
        }

        /**
         * Returns the record under another id, which the person chose.
         *
         * @param other The id.
         * @return The record; it holds no secret.
         * @throws org.fuin.porelo.core.credential.CredentialRefusal When it is no credential id.
         */
        public Credential recordAs(final String other) {
            return new Credential(
                    other,
                    record.instance(),
                    record.exception(),
                    record.holder(),
                    record.account(),
                    record.kind(),
                    record.parameters(),
                    record.carried(),
                    record.source(),
                    record.location(),
                    record.expires(),
                    record.confirmed());
        }

        /**
         * Says what is stored, in words, for the question that asks the person.
         *
         * @return The words; no secret.
         */
        public String words() {
            return "your credential '"
                    + id
                    + "' for "
                    + record.prefix()
                    + " ("
                    + (offer.kind() == Offer.Kind.BASIC
                            ? "a login, " + shown(offer.login())
                            : "the header " + shown(offer.header()))
                    + ") held in "
                    + where(offer.file(), offer.line(), offer.origin());
        }
    }

    /**
     * A credential an adapter's settings hold and it could not offer, as the draft says it.
     *
     * @param adapter The ecosystem adapter that left it out.
     * @param left What it said.
     */
    public record Left(String adapter, NotOffered left) {

        /**
         * Returns it as the draft's answer carries it; the adapter's words are made fit for a line.
         *
         * @return Its fields; no secret.
         */
        public Map<String, Object> asMap() {
            final Map<String, Object> map = new LinkedHashMap<>();
            map.put("id", shown(left.id()));
            map.put("adapter", adapter);
            map.put("reason", shown(left.reason()));
            map.put("where", where(left.file(), left.line(), left.origin()));
            return map;
        }

        /**
         * Says it in a line, as the draft's reader sees it.
         *
         * @return The words; no secret.
         */
        public String words() {
            return "not offered: "
                    + shown(left.id())
                    + " from the settings of "
                    + adapter
                    + ", held in "
                    + where(left.file(), left.line(), left.origin())
                    + ": "
                    + shown(left.reason());
        }
    }

    /**
     * Says where a setting was read and whose it is: {@code "<file>:<line>"}, in the person's own
     * files or the machine's.
     *
     * @param file The file, "" for none.
     * @param line The line, 0 for none.
     * @param origin Whose.
     * @return The words.
     */
    static String where(final String file, final int line, final Offer.Origin origin) {
        final String owner =
                origin == Offer.Origin.YOURS ? "your settings" : "the machine's settings";
        if (file.isEmpty()) {
            return owner;
        }
        return plain(line > 0 ? file + ":" + line : file) + " in " + owner;
    }

    /**
     * Makes a credential id of a tool's own id: lower-cased, each character outside {@code
     * [a-z0-9-]} turned into {@code -}, cut to 63 characters, and numbered when it repeats one in
     * {@code taken}. An id that would not begin with a letter is begun with {@code id-}.
     *
     * @param offered The tool's id, such as a Maven server id.
     * @param taken The ids already in use.
     * @return The suggested id.
     */
    public static String idOf(final String offered, final Set<String> taken) {
        String base = offered.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9-]", "-");
        if (base.isEmpty() || !Character.isLowerCase(base.charAt(0))) {
            base = "id-" + base;
        }
        base = base.substring(0, Math.min(base.length(), ID_LENGTH));
        String chosen = base;
        for (int number = 2; taken.contains(chosen); number++) {
            final String suffix = "-" + number;
            chosen =
                    base.substring(0, Math.min(base.length(), ID_LENGTH - suffix.length()))
                            + suffix;
        }
        return chosen;
    }

    /**
     * Makes the proposal of one offer.
     *
     * @param adapter The ecosystem adapter that offered it.
     * @param offer What it offered.
     * @param taken The ids already in use.
     * @param repeated Whether an earlier offer of this adapter has the same id: the id is then made
     *     of it, the address's host and a number where that is taken too.
     * @return The proposal.
     * @throws CredentialException When the offer's address or holder cannot make a record.
     */
    public static Proposed propose(
            final String adapter,
            final Offer offer,
            final Set<String> taken,
            final boolean repeated) {
        final String id =
                idOf(repeated ? offer.id() + "-" + hostOf(offer.address()) : offer.id(), taken);
        final Credential.Instance instance = PackagesNeed.of(offer.address()).instance();
        final boolean basic = offer.kind() == Offer.Kind.BASIC;
        final Credential record =
                new Credential(
                        id,
                        instance,
                        null,
                        NeedCredentials.PERSON,
                        basic ? new Credential.Account(null, offer.login()) : null,
                        offer.kind().wire(),
                        basic ? Map.of() : Map.of("header", offer.header()),
                        Map.of(),
                        Credential.Source.VAULT,
                        null,
                        null,
                        false);
        if (!ForgeContracts.BUILT_IN_PACKAGES.equals(record.instance().adapter())) {
            throw new CredentialException("an offer is a package credential");
        }
        return new Proposed(adapter, offer, id, record);
    }

    private static String hostOf(final String address) {
        try {
            final String host = java.net.URI.create(address).getHost();
            return host == null ? "" : host;
        } catch (IllegalArgumentException ex) {
            return "";
        }
    }

    /**
     * Stores a proposal's record and its secret, as {@code porelo credentials declare} does, the
     * secret going to the vault at once.
     *
     * @param context The machine.
     * @param proposed What the person confirmed, with the id they chose.
     * @param secret The secret alone, or {@code null} for a record stored without one.
     * @return What was stored.
     * @throws IOException When the records or the vault cannot be written.
     * @throws org.fuin.porelo.core.credential.CredentialRefusal Naming why it is refused, such as a
     *     second credential for the same address and path.
     */
    public static CredentialDeclarations.Stored store(
            final PoreloContext context, final Credential proposed, final @Nullable String secret)
            throws IOException {
        return new CredentialDeclarations(context).store(proposed, secret, false);
    }

    /** Makes a tool's own text safe to put in a line: control characters become a space. */
    static String shown(final String text) {
        return "'" + plain(text) + "'";
    }

    private static String plain(final String text) {
        return text.replaceAll("[\\p{Cc}\\p{Cf}]", " ");
    }
}
