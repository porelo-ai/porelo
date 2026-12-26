package org.fuin.porelo.containers;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.base.JsonException;

/**
 * What the containers of one network reach of this host: podman's name server at the network's own
 * gateway, and nothing else, neither by IPv4 nor by IPv6. The name server of another network is
 * nothing of theirs, since it may ask others outside. The rule stands at the network's bridge, in
 * the namespace podman shares among its containers. In a container it could not hold: under gVisor
 * the packets leave by a socket that no rule there sees.
 */
final class NetworkRule {

    private static final List<String> PROTOCOLS = List.of("tcp", "udp");

    private static final String TAKEN =
            """
            table inet %1$s {}
            delete table inet %1$s
            """;

    private static final String PUT =
            """
            table inet %1$s {
              chain arriving {
                type filter hook input priority -10; policy accept;
                %2$s
                iifname "%1$s" drop
              }
              chain passing {
                type filter hook forward priority -10; policy accept;
                iifname "%1$s" oifname != "%1$s" drop
                oifname "%1$s" iifname != "%1$s" drop
              }
            }
            """;

    private static final String FROM =
            "{\"match\":{\"op\":\"==\",\"left\":{\"meta\":{\"key\":\"iifname\"}},\"right\":\"%1$s\"}}";

    private static final String TO =
            "{\"match\":{\"op\":\"==\",\"left\":{\"meta\":{\"key\":\"oifname\"}},\"right\":\"%1$s\"}}";

    private static final String NOT_FROM = FROM.replace("==", "!=");

    private static final String NOT_TO = TO.replace("==", "!=");

    private static final String DROP = "{\"drop\":null}";

    private NetworkRule() {
        throw new UnsupportedOperationException("Utility class");
    }

    /** What nft reads to take the rule away, whether it is there or not. */
    static String taken(final String bridge) {
        return TAKEN.formatted(bridge);
    }

    /**
     * What nft reads to put the rule in place of an earlier one, in one step.
     *
     * @throws EngineException When the network has no gateway, whose name server is let through.
     */
    static String put(final Engine.Network network) {
        if (network.gateways().isEmpty()) {
            throw new EngineException("podman names no gateway of a network");
        }
        final String bridge = network.bridge();
        final StringBuilder named = new StringBuilder();
        for (final String gateway : network.gateways()) {
            for (final String protocol : PROTOCOLS) {
                named.append(named.isEmpty() ? "" : "\n    ")
                        .append("iifname \"%s\" ".formatted(bridge))
                        .append(family(gateway))
                        .append(" daddr ")
                        .append(gateway)
                        .append(' ')
                        .append(protocol)
                        .append(" dport 53 accept");
            }
        }
        return taken(bridge) + PUT.formatted(bridge, named);
    }

    private static String family(final String address) {
        return address.indexOf(':') < 0 ? "ip" : "ip6";
    }

    /**
     * Tells whether nft lists the rule as it was put, no more and no less.
     *
     * @param network The network.
     * @param listed What nft lists of the bridge's table, as JSON.
     * @return Whether it is the same.
     */
    static boolean stands(final Engine.Network network, final String listed) {
        try {
            return Listed.of(listed).equals(Listed.of(expected(network)));
        } catch (JsonException ex) {
            return false;
        }
    }

    /**
     * Tells whether nft lists every table and none of them is the rule's. A listing that ends early
     * or says nothing is no answer, so the rule counts as there.
     *
     * @param bridge The network's bridge.
     * @param listed What nft lists of all tables, as JSON.
     * @return Whether it is gone.
     */
    static boolean gone(final String bridge, final String listed) {
        try {
            if (!(Json.parse(listed) instanceof Map<?, ?> root
                    && root.get("nftables") instanceof List<?> all)) {
                return false;
            }
            boolean answered = false;
            for (final Object each : all) {
                if (!(each instanceof Map<?, ?> entry)) {
                    return false;
                }
                answered |= entry.containsKey("metainfo");
                if (entry.get("table") instanceof Map<?, ?> table
                        && bridge.equals(table.get("name"))) {
                    return false;
                }
            }
            return answered;
        } catch (JsonException ex) {
            return false;
        }
    }

    private static String expected(final Engine.Network network) {
        final StringBuilder named = new StringBuilder();
        for (final String gateway : network.gateways()) {
            for (final String protocol : PROTOCOLS) {
                named.append(
                                rule(
                                        "arriving",
                                        FROM,
                                        to(gateway),
                                        port(protocol),
                                        "{\"accept\":null}"))
                        .append(',');
            }
        }
        return ("{\"nftables\":["
                        + "{\"table\":{\"family\":\"inet\",\"name\":\"%1$s\"}},"
                        + chain("arriving", "input")
                        + chain("passing", "forward")
                        + named
                        + rule("arriving", FROM, DROP)
                        + ","
                        + rule("passing", FROM, NOT_TO, DROP)
                        + ","
                        + rule("passing", TO, NOT_FROM, DROP)
                        + "]}")
                .formatted(network.bridge());
    }

    private static String chain(final String name, final String hook) {
        return "{\"chain\":{\"family\":\"inet\",\"table\":\"%1$s\",\"name\":\""
                + name
                + "\",\"type\":\"filter\",\"hook\":\""
                + hook
                + "\",\"prio\":-10,\"policy\":\"accept\"}},";
    }

    private static String to(final String gateway) {
        return "{\"match\":{\"op\":\"==\",\"left\":{\"payload\":{\"protocol\":\""
                + family(gateway)
                + "\",\"field\":\"daddr\"}},\"right\":\""
                + gateway
                + "\"}}";
    }

    private static String port(final String protocol) {
        return "{\"match\":{\"op\":\"==\",\"left\":{\"payload\":{\"protocol\":\""
                + protocol
                + "\",\"field\":\"dport\"}},\"right\":53}}";
    }

    private static String rule(final String chain, final String... parts) {
        return "{\"rule\":{\"family\":\"inet\",\"table\":\"%1$s\",\"chain\":\""
                + chain
                + "\",\"expr\":["
                + String.join(",", parts)
                + "]}}";
    }

    /** A table as nft lists it: the rules in their order, and all else in any. */
    private record Listed(List<Object> rules, Set<Object> others, int count) {

        static Listed of(final String json) {
            final List<Object> rules = new ArrayList<>();
            final Set<Object> others = new HashSet<>();
            int count = 0;
            if (Json.parse(json) instanceof Map<?, ?> root
                    && root.get("nftables") instanceof List<?> all) {
                for (final Object each : all) {
                    if (each instanceof Map<?, ?> entry && entry.containsKey("metainfo")) {
                        continue;
                    }
                    count++;
                    if (each instanceof Map<?, ?> entry && entry.containsKey("rule")) {
                        rules.add(withoutHandle(entry));
                    } else {
                        others.add(each instanceof Map<?, ?> entry ? withoutHandle(entry) : each);
                    }
                }
            }
            return new Listed(rules, others, count);
        }

        /** The number nft gives each part differs from one load to the next. */
        private static Object withoutHandle(final Map<?, ?> entry) {
            final Map<Object, Object> plain = new LinkedHashMap<>();
            entry.forEach(
                    (kind, value) -> {
                        if (value instanceof Map<?, ?> members) {
                            final Map<Object, Object> kept = new LinkedHashMap<>(members);
                            kept.remove("handle");
                            plain.put(kind, kept);
                        } else {
                            plain.put(kind, value);
                        }
                    });
            return plain;
        }
    }
}
