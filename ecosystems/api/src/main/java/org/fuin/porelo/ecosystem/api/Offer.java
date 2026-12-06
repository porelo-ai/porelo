package org.fuin.porelo.ecosystem.api;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * A credential a build tool's own settings hold for a repository or a mirror, offered to Porelo to
 * store as a record at that address and path. Never the secret: a plain one is asked for by {@link
 * Ecosystem#offeredSecret} once the person confirmed the offer, and one the tool keeps encrypted
 * with a password only the person knows, or takes from the environment, is {@code typed}.
 *
 * <p>Several offers may share an id, at different addresses: a tool's one server then serves
 * several repositories with its one secret.
 *
 * @param id The tool's own name for the credential, such as a Maven server id; Porelo makes its own
 *     credential id from it.
 * @param address The repository's or the mirror's address with the path below its manager, as the
 *     settings name it; an https address, or http on this machine's loopback.
 * @param addressFrom Whose settings name the address itself: {@link Named#YOURS} the person's own,
 *     {@link Named#MACHINE} the machine's, or {@link Named#CHECKOUT} the checkout's, such as a pom
 *     repository whose id matches a server in the person's settings. A checkout may name any
 *     address, so Porelo never offers the person's secret for one it alone names.
 * @param kind {@link Kind#BASIC} or {@link Kind#HEADER}.
 * @param login The login of a basic credential, else "".
 * @param header The name of the header a header credential is sent in, else "".
 * @param file The settings file that holds it, never with {@code ..}: relative to the home for
 *     {@link Origin#YOURS}; for {@link Origin#MACHINE} an absolute path or one relative to the
 *     home, and "" (with line 0) only when it comes from no file.
 * @param line Its line in that file, 0 when the file has no line for it, and always 0 without one.
 * @param origin Whose settings: {@link Origin#YOURS} the person's own, or {@link Origin#MACHINE}
 *     the machine's, such as a file of the whole machine.
 * @param typed Whether the person types the secret: the tool keeps it encrypted with a password
 *     only the person knows, or takes it from the environment, so that no plain secret is there to
 *     ask for.
 */
public record Offer(
        String id,
        String address,
        Named addressFrom,
        Kind kind,
        String login,
        String header,
        String file,
        int line,
        Origin origin,
        boolean typed) {

    /** The kinds of credential a tool may offer. */
    public enum Kind {

        /** A login and a password. */
        BASIC,

        /** A value sent in a header of its own. */
        HEADER;

        /**
         * Returns the kind's name on the wire.
         *
         * @return {@code basic} or {@code header}.
         */
        public String wire() {
            return name().toLowerCase(Locale.ROOT);
        }

        static Kind of(final String wire) {
            for (final Kind each : values()) {
                if (each.wire().equals(wire)) {
                    return each;
                }
            }
            throw new IllegalArgumentException("no kind " + wire);
        }
    }

    /** Whose files name an address. */
    public enum Named {

        /** The person's own files. */
        YOURS,

        /** The machine's. */
        MACHINE,

        /** The checkout's. */
        CHECKOUT
    }

    /** Whose settings an offer or a left-out credential was read from. */
    public enum Origin {

        /** The person's own files, under the home. */
        YOURS,

        /** The machine's, such as a file of the whole machine. */
        MACHINE
    }

    private static final Pattern HEADER = Pattern.compile("[A-Za-z0-9-]{1,64}");

    /**
     * Constructor.
     *
     * @throws IllegalArgumentException Without an id or an address, a {@code basic} one without a
     *     login or with a header, a {@code header} one without a header name or with a login, or
     *     with a place that may not stand so.
     */
    public Offer {
        if (id.isBlank()) {
            throw new IllegalArgumentException("an offer needs an id");
        }
        if (address.isBlank()) {
            throw new IllegalArgumentException("offer '" + id + "' needs an address");
        }
        if (kind == Kind.BASIC && (login.isBlank() || !header.isEmpty())) {
            throw new IllegalArgumentException(
                    "offer '" + id + "' is basic: it names a login and no header");
        }
        if (kind == Kind.HEADER && (!HEADER.matcher(header).matches() || !login.isEmpty())) {
            throw new IllegalArgumentException(
                    "offer '" + id + "' is a header: it names a header and no login");
        }
        Wire.checkPlace("offer '" + id + "'", file, line, origin == Origin.MACHINE);
    }

    /**
     * Returns it as it goes on the wire.
     *
     * @return Its fields.
     */
    Map<String, Object> asMap() {
        final Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", id);
        map.put("address", address);
        map.put("addressFrom", addressFrom.name());
        map.put("kind", kind.wire());
        map.put("login", login);
        map.put("header", header);
        map.put("file", file);
        map.put("line", Integer.valueOf(line));
        map.put("origin", origin.name());
        map.put("typed", typed);
        return map;
    }

    /**
     * Reads one off the wire.
     *
     * @param map Its fields.
     * @return It.
     * @throws IllegalArgumentException When they do not make one.
     */
    static Offer of(final Map<?, ?> map) {
        return new Offer(
                Wire.required(map, "id"),
                Wire.required(map, "address"),
                Named.valueOf(Wire.required(map, "addressFrom")),
                Kind.of(Wire.required(map, "kind")),
                Wire.text(map, "login"),
                Wire.text(map, "header"),
                Wire.text(map, "file"),
                Wire.integer(map, "line"),
                Origin.valueOf(Wire.required(map, "origin")),
                Wire.bool(map, "typed"));
    }
}
