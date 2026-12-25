package org.fuin.porelo.shield;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.fuin.porelo.core.project.SecurityClass;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests for {@link EgressRules}: what of this host a task's rules open, and nothing beside it.
 * Harm: a task that cannot reach what serves it, or one that reaches another port of this host.
 */
class EgressRulesTest {

    private static final String HOST = "169.254.1.2";

    private static HostEndpoint tcp(final String address, final int port) {
        return new HostEndpoint("gate", address, port, Destination.Protocol.TCP);
    }

    private static HostEndpoint udp(final String address, final int port) {
        return new HostEndpoint("resolver", address, port, Destination.Protocol.UDP);
    }

    private static EgressRules rules(
            final SecurityClass securityClass,
            final List<HostEndpoint> endpoints,
            final List<String> hostServices) {
        return new EgressRules(securityClass, endpoints, HOST, hostServices);
    }

    /** The rules that let something out to an address, as the hook loads them. */
    private static List<String> opened(final EgressRules rules) {
        return rules.ruleset()
                .lines()
                .map(String::strip)
                .filter(line -> line.startsWith("ip") && line.endsWith(" accept"))
                .filter(line -> !line.contains("@allowed") && !line.contains("127.0.0.0/8"))
                .toList();
    }

    @ParameterizedTest
    @EnumSource(SecurityClass.class)
    void opensEveryGivenEndpointAndEachDeclaredServiceInEveryClass(final SecurityClass each) {
        final EgressRules rules =
                rules(
                        each,
                        List.of(tcp(HOST, 9418), udp(HOST, 5301), tcp(HOST, 5301)),
                        List.of("forge.test"));

        assertThat(opened(rules))
                .as("what of this host class %s opens", each)
                .containsExactly(
                        "ip daddr 169.254.1.2 tcp dport 9418 accept",
                        "ip daddr 169.254.1.2 udp dport 5301 accept",
                        "ip daddr 169.254.1.2 tcp dport 5301 accept",
                        "ip daddr 169.254.1.2 tcp dport 443 accept");
    }

    @ParameterizedTest
    @EnumSource(SecurityClass.class)
    void opensNoPort53AndTellsNoUserApart(final SecurityClass each) {
        final String ruleset =
                new EgressRules(each, List.of(udp(HOST, 5301), tcp(HOST, 5301)), HOST, List.of())
                        .ruleset();

        assertThat(ruleset.lines().map(String::strip).filter(line -> !line.startsWith("#")))
                .as("the task's resolver is on this host, so no user in the task has another way")
                // What was asked elsewhere is counted on its way to the drop, never let through.
                .noneMatch(line -> line.contains("dport 53 ") && !line.endsWith(" continue"))
                .noneMatch(line -> line.contains("skuid"));
    }

    @Test
    void opensAnIpv6EndpointAsOne() {
        assertThat(opened(rules(SecurityClass.OFFLINE, List.of(udp("fd00::2", 53)), List.of())))
                .as("nft refuses an IPv6 address behind 'ip daddr', and with it the whole ruleset")
                .containsExactly("ip6 daddr fd00::2 udp dport 53 accept");
    }

    @Test
    void opensNothingOfThisHostWhereNothingIsGiven() {
        assertThat(opened(rules(SecurityClass.GUARDED, List.of(), List.of())))
                .as("this host's address alone opens nothing")
                .isEmpty();
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 0, 65_536})
    void refusesAPortOutsideTheRange(final int port) {
        assertThatThrownBy(() -> tcp(HOST, port))
                .as("port %s", port)
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(String.valueOf(port));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "localhost",
                "169.254.1.0/24",
                "169.254.1.2 accept; echo marker",
                "169.254.1.2\naccept",
                "169.254.1.256",
                "1",
                "fd00::2%1",
                "[fd00::2]",
                "fd00:::2",
                "::ffff:169.254.1.2",
                "::FFFF:a9fe:102"
            })
    void refusesAnAddressThatIsNoLiteral(final String address) {
        // Written into the rules as it stands: a blank or a semicolon would begin another rule.
        assertThatThrownBy(() -> tcp(address, 9418))
                .as("an endpoint at '%s'", address)
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(
                        () ->
                                new EgressRules(
                                        SecurityClass.OFFLINE,
                                        List.of(),
                                        address,
                                        List.of("forge.test")))
                .as("declared services at '%s'", address)
                .isInstanceOf(IllegalArgumentException.class);
    }
}
