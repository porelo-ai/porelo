package org.fuin.porelo.containers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

class NetworkRuleTest {

    static final String BRIDGE = "por1281cccccccc";

    private static final Engine.Network NETWORK = network("10.89.0.1");

    private static Engine.Network network(final String... gateways) {
        return new Engine.Network(
                "99cd".repeat(16),
                "beside-0123456789ab-0123456789abcdef",
                BRIDGE,
                List.of(gateways));
    }

    /** What nft 1.1.6 lists of the rule. */
    static final String LISTED =
            """
            {"nftables": [{"metainfo": {"version": "1.1.6", "release_name": "Commodore Bullmoose #7", "json_schema_version": 1}},
            {"table": {"family": "inet", "name": "por1281cccccccc", "handle": 19}},
            {"chain": {"family": "inet", "table": "por1281cccccccc", "name": "arriving", "handle": 1, "type": "filter", "hook": "input", "prio": -10, "policy": "accept"}},
            {"chain": {"family": "inet", "table": "por1281cccccccc", "name": "passing", "handle": 2, "type": "filter", "hook": "forward", "prio": -10, "policy": "accept"}},
            {"rule": {"family": "inet", "table": "por1281cccccccc", "chain": "arriving", "handle": 3, "expr": [{"match": {"op": "==", "left": {"meta": {"key": "iifname"}}, "right": "por1281cccccccc"}}, {"match": {"op": "==", "left": {"payload": {"protocol": "ip", "field": "daddr"}}, "right": "10.89.0.1"}}, {"match": {"op": "==", "left": {"payload": {"protocol": "tcp", "field": "dport"}}, "right": 53}}, {"accept": null}]}},
            {"rule": {"family": "inet", "table": "por1281cccccccc", "chain": "arriving", "handle": 4, "expr": [{"match": {"op": "==", "left": {"meta": {"key": "iifname"}}, "right": "por1281cccccccc"}}, {"match": {"op": "==", "left": {"payload": {"protocol": "ip", "field": "daddr"}}, "right": "10.89.0.1"}}, {"match": {"op": "==", "left": {"payload": {"protocol": "udp", "field": "dport"}}, "right": 53}}, {"accept": null}]}},
            {"rule": {"family": "inet", "table": "por1281cccccccc", "chain": "arriving", "handle": 5, "expr": [{"match": {"op": "==", "left": {"meta": {"key": "iifname"}}, "right": "por1281cccccccc"}}, {"drop": null}]}},
            {"rule": {"family": "inet", "table": "por1281cccccccc", "chain": "passing", "handle": 6, "expr": [{"match": {"op": "==", "left": {"meta": {"key": "iifname"}}, "right": "por1281cccccccc"}}, {"match": {"op": "!=", "left": {"meta": {"key": "oifname"}}, "right": "por1281cccccccc"}}, {"drop": null}]}},
            {"rule": {"family": "inet", "table": "por1281cccccccc", "chain": "passing", "handle": 7, "expr": [{"match": {"op": "==", "left": {"meta": {"key": "oifname"}}, "right": "por1281cccccccc"}}, {"match": {"op": "!=", "left": {"meta": {"key": "iifname"}}, "right": "por1281cccccccc"}}, {"drop": null}]}}]}
            """;

    @Test
    void theRuleAsNftListsItStands() {
        assertThat(NetworkRule.stands(NETWORK, LISTED)).isTrue();
    }

    // Harm: containers start behind a rule that lets them reach this host.
    @Test
    void anyDifferenceIsNoRule() {
        final List<String> lines = LISTED.lines().toList();
        for (int i = 1; i < lines.size(); i++) {
            final String without = LISTED.replace(lines.get(i), i == 8 ? "null]}" : "");
            assertThat(NetworkRule.stands(NETWORK, without.replace("\n\n", "\n")))
                    .as("without line " + i)
                    .isFalse();
        }
        final String last = lines.get(6);
        for (final String other :
                List.of(
                        "",
                        "[]",
                        "{}",
                        "{\"nftables\":[]}",
                        LISTED.replace("\"right\": 53", "\"right\": 54"),
                        LISTED.replace("10.89.0.1", "10.89.1.1"),
                        LISTED.replace("\"prio\": -10", "\"prio\": 10"),
                        LISTED.replace("\"hook\": \"input\"", "\"hook\": \"output\""),
                        LISTED.replace("\"drop\"", "\"accept\""),
                        LISTED.replace(BRIDGE, "por1281dddddddd"),
                        LISTED.replace(last, last + last),
                        LISTED.replace(lines.get(4), "")
                                .replace(last, last + "\n" + lines.get(4)))) {
            assertThat(NetworkRule.stands(NETWORK, other)).as(other).isFalse();
        }
    }

    // Harm: a rule that is there passes for gone, and its network goes from under it.
    @Test
    void itIsGoneOnlyWhereNftListsTheOthersWithoutIt() {
        final String version = "{\"metainfo\":{\"version\":\"1.1.6\"}}";
        final String other = "{\"table\":{\"family\":\"inet\",\"name\":\"porother\"}}";

        for (final String without :
                List.of(
                        "{\"nftables\":[" + version + "]}",
                        "{\"nftables\":[" + version + "," + other + "]}")) {
            assertThat(NetworkRule.gone(BRIDGE, without)).as(without).isTrue();
        }
        for (final String no :
                List.of(
                        LISTED,
                        "",
                        "{}",
                        "[]",
                        "{\"nftables\":[]}",
                        "{\"nftables\":[" + version,
                        "{\"nftables\":[" + other + "]}")) {
            assertThat(NetworkRule.gone(BRIDGE, no)).as(no).isFalse();
        }
    }

    @Test
    void itReplacesAnEarlierOneInOneStepAndNamesNoOtherTable() {
        assertThat(NetworkRule.put(NETWORK))
                .startsWith(NetworkRule.taken(BRIDGE))
                .contains("delete table inet " + BRIDGE)
                .doesNotContain("flush", "%");
        assertThat(NetworkRule.put(NETWORK).lines().filter(each -> each.contains("table ")))
                .allMatch(each -> each.contains("table inet " + BRIDGE));
    }

    // Harm: a name server of another network, which asks outside, answers a build's container.
    @Test
    void onlyTheNetworksOwnGatewaysAreLetThroughOnThePortOfNames() {
        assertThat(
                        NetworkRule.put(network("10.89.0.1", "fd00:1281::1"))
                                .lines()
                                .filter(each -> each.endsWith("accept"))
                                .map(String::strip))
                .containsExactly(
                        "iifname \"por1281cccccccc\" ip daddr 10.89.0.1 tcp dport 53 accept",
                        "iifname \"por1281cccccccc\" ip daddr 10.89.0.1 udp dport 53 accept",
                        "iifname \"por1281cccccccc\" ip6 daddr fd00:1281::1 tcp dport 53 accept",
                        "iifname \"por1281cccccccc\" ip6 daddr fd00:1281::1 udp dport 53 accept");
        assertThatThrownBy(() -> NetworkRule.put(network())).isInstanceOf(EngineException.class);
    }

    // Harm: what podman says of a gateway writes a rule of its own.
    @Test
    void aGatewayIsAnAddressWrittenOut() {
        for (final String other : List.of("", "example.com", "10.89.0.1 accept", "fe80::1%lo")) {
            assertThatThrownBy(() -> network(other))
                    .as(other)
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }
}
