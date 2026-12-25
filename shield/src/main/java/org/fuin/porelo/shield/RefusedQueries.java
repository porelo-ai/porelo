package org.fuin.porelo.shield;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * How many queries to each asked resolver a task's firewall refused, by protocol, as {@code nft}
 * lists the two sets of {@link NftRuleset} that count them.
 *
 * <p>One refused packet shows a resolver closed for its protocol, whoever sent it: the rules tell
 * packets apart by address, protocol and port alone.
 */
final class RefusedQueries {

    private static final Pattern ADDRESS = Pattern.compile("\\d{1,3}(?:\\.\\d{1,3}){3}");

    /** One element: its address and the packets counted for it. */
    private static final Pattern ELEMENT =
            Pattern.compile("(" + ADDRESS + ") counter packets (\\d+) bytes \\d+");

    /** No counts, where no resolver is asked. */
    static final RefusedQueries NONE = new RefusedQueries(Map.of(), Map.of());

    private final Map<String, Long> udp;

    private final Map<String, Long> tcp;

    private RefusedQueries(final Map<String, Long> udp, final Map<String, Long> tcp) {
        this.udp = udp;
        this.tcp = tcp;
    }

    /**
     * Returns nft's arguments that have the queries to these resolvers counted.
     *
     * @param resolvers Their IPv4 addresses.
     * @return The arguments.
     * @throws EnforcementException If one is no IPv4 address.
     */
    static List<String> asking(final List<String> resolvers) {
        for (final String resolver : resolvers) {
            if (!ADDRESS.matcher(resolver).matches()) {
                throw new EnforcementException(
                        "this host names an upstream resolver by something that is no IPv4"
                                + " address");
            }
        }
        final String elements = "{ " + String.join(", ", resolvers) + " }";
        return List.of(
                "add element netdev porelo "
                        + NftRuleset.ASKED_UDP
                        + " "
                        + elements
                        + "; add element netdev porelo "
                        + NftRuleset.ASKED_TCP
                        + " "
                        + elements);
    }

    /**
     * Reads the counts out of a listing of Porelo's table.
     *
     * @param listing What {@code nft} printed.
     * @return The counts.
     * @throws EnforcementException If a set is missing, as in a task made before they were counted.
     */
    static RefusedQueries of(final String listing) {
        return new RefusedQueries(
                counts(listing, NftRuleset.ASKED_UDP), counts(listing, NftRuleset.ASKED_TCP));
    }

    private static Map<String, Long> counts(final String listing, final String set) {
        final List<String> inside =
                NftEgressEnforcement.block(
                        NftEgressEnforcement.lines(listing), "set " + set + " {");
        if (inside.isEmpty()) {
            throw new EnforcementException("its rules have no set " + set);
        }
        final Map<String, Long> counts = new HashMap<>();
        // Read as one text: how nft breaks the elements into lines differs between its releases.
        final Matcher element = ELEMENT.matcher(String.join(" ", inside).replaceAll("\\s+", " "));
        while (element.find()) {
            try {
                counts.put(element.group(1), Long.parseLong(element.group(2)));
            } catch (NumberFormatException ex) {
                throw new EnforcementException("its rules show a count that is none");
            }
        }
        return Map.copyOf(counts);
    }

    /**
     * Names the queries whose count did not rise.
     *
     * @param before The counts before they were sent.
     * @param resolvers The resolvers asked.
     * @return Each as {@code <address>:53 over <protocol>}; none when every one was refused.
     */
    List<String> notRisen(final RefusedQueries before, final List<String> resolvers) {
        final List<String> unshown = new ArrayList<>();
        for (final String resolver : resolvers) {
            if (!risen(before.udp, udp, resolver)) {
                unshown.add(resolver + ":53 over udp");
            }
            if (!risen(before.tcp, tcp, resolver)) {
                unshown.add(resolver + ":53 over tcp");
            }
        }
        return List.copyOf(unshown);
    }

    private static boolean risen(
            final Map<String, Long> before, final Map<String, Long> after, final String resolver) {
        final Long first = before.get(resolver);
        final Long last = after.get(resolver);
        // One the listing leaves out was not counted at all.
        return first != null && last != null && last > first;
    }
}
