package org.fuin.porelo.app.kernel;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.fuin.porelo.app.account.GitCredentialNames;
import org.fuin.porelo.core.project.AddressForm;
import org.jspecify.annotations.Nullable;

/**
 * The instance a transport is lent a credential at, for a server. One rule, for the lending and for
 * whoever must say the instance beforehand: read one way here and another by the client that
 * connects, it would hand one server's token to the other, so only a plain https address and a
 * plain http address on this machine's loopback lend anything. A host's gate - a Unix socket or a
 * name under {@code .localhost} - lends nothing: the transport registers there without a token and
 * drops one it is lent.
 */
public final class LentEntry {

    /** An octet of an IPv4 address in decimal, spelled the one way: no leading zero. */
    private static final String OCTET = "(?:25[0-5]|2[0-4][0-9]|1[0-9][0-9]|[1-9]?[0-9])";

    /**
     * Plain http to this machine's loopback: {@code 127.0.0.0/8} in dotted decimal, {@code
     * localhost} or {@code [::1]}, an optional port, and a path with no query, fragment, blank or
     * control character. No user part, and no other spelling of a loopback address, so no client
     * reads it as another host.
     */
    private static final Pattern LOOPBACK_HTTP =
            Pattern.compile(
                    "(?i:http)://(127\\."
                            + OCTET
                            + "\\."
                            + OCTET
                            + "\\."
                            + OCTET
                            + "|(?i:localhost)|\\[::1\\])"
                            + "(?::([0-9]{0,5}))?"
                            + "(?:/[^?#\\s\\p{Z}\\p{C}]*)?");

    /** What a host's gate is named under, as the transport tells it apart. */
    private static final String GATE_SUFFIX = ".localhost";

    /** The port plain http goes to when the address names none. */
    private static final int HTTP_PORT = 80;

    private LentEntry() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Returns the server an address lends for.
     *
     * @param address What the settings name, of whatever type.
     * @return The host, in lower case; for loopback http {@code http:<host>:<port>}, the host in
     *     lower case and the port always given, which no https host can be read as, since a host
     *     holds no colon outside brackets; or {@code null} when it lends nothing there, a host's
     *     gate among them.
     */
    static @Nullable String server(final @Nullable Object address) {
        if (!(address instanceof String named)) {
            return null;
        }
        final Matcher loopback = LOOPBACK_HTTP.matcher(named);
        if (loopback.matches()) {
            return loopbackServer(loopback.group(1), loopback.group(2));
        }
        if (!AddressForm.isHttps(named)) {
            return null;
        }
        final String host = GitCredentialNames.hostOf(named);
        if (host == null) {
            return null;
        }
        final String server = host.toLowerCase(Locale.ROOT);
        // A name ending in a dot is the same name to the resolver, so it is the gate too.
        return server.endsWith(GATE_SUFFIX) || server.endsWith(GATE_SUFFIX + ".") ? null : server;
    }

    /**
     * Returns the server a loopback http address lends for: another port is another listener.
     *
     * @param host The loopback host as written.
     * @param port The port as written, empty or {@code null} for http's own.
     * @return {@code http:<host>:<port>}, or {@code null} for a port no listener can have.
     */
    private static @Nullable String loopbackServer(final String host, final @Nullable String port) {
        final int number = port == null || port.isEmpty() ? HTTP_PORT : Integer.parseInt(port);
        if (number < 1 || number > 65_535) {
            return null;
        }
        return "http:" + host.toLowerCase(Locale.ROOT) + ":" + number;
    }

    /**
     * Returns the address of the instance a transport's credential is looked for at.
     *
     * @param address What the settings name, of whatever type.
     * @return The instance's address as a credential record names it: {@code https://<host>/}, or
     *     for loopback {@code http://<host>:<port>/}; or {@code null} when it lends nothing there.
     */
    public static @Nullable String instance(final @Nullable Object address) {
        final String server = server(address);
        if (server == null) {
            return null;
        }
        return server.startsWith("http:")
                ? "http://" + server.substring("http:".length()) + "/"
                : "https://" + server + "/";
    }

    /**
     * Returns the instance an invitation's token is held at: the transport's instance as {@link
     * #instance}, and for a host's gate that has a name - a name under {@code .localhost} - that
     * name, since the token is the person's own and the gate is where it is used.
     *
     * @param address What the settings name, of whatever type.
     * @return {@code https://<name>/} or as {@link #instance}; {@code null} for a Unix socket or an
     *     address no credential can name.
     */
    public static @Nullable String invitationInstance(final @Nullable Object address) {
        final String plain = instance(address);
        if (plain != null || !(address instanceof String named) || !AddressForm.isHttps(named)) {
            return plain;
        }
        final String host = GitCredentialNames.hostOf(named);
        if (host == null) {
            return null;
        }
        final String lower = host.toLowerCase(Locale.ROOT);
        return lower.endsWith(GATE_SUFFIX) || lower.endsWith(GATE_SUFFIX + ".")
                ? "https://" + lower + "/"
                : null;
    }
}
