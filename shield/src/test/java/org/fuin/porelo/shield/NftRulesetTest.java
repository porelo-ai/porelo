package org.fuin.porelo.shield;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.fuin.porelo.core.project.SecurityClass;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Tests for {@link NftRuleset}.
 *
 * <p>The two fixtures load with nftables 1.1.6 into a network namespace of their own once their
 * interfaces are filled in. Comparing byte for byte here is what keeps that true: a ruleset that
 * still parses but no longer blocks is the failure this guards against.
 *
 * <p>The port match was measured the same way, on nftables 1.1.6, against a veth pair with an sshd
 * on the far side and the address in {@code allowed_v4}: with {@code ip daddr @allowed_v4 accept}
 * both 443 and 22 connected, and with the port match 443 connected while 22 timed out. Dropped
 * rather than refused, which is what the chain policy and the NFLOG rule intend.
 */
class NftRulesetTest {

    private static HostEndpoint gate(final String address) {
        return new HostEndpoint("gate", address, 9418, Destination.Protocol.TCP);
    }

    @Test
    void refusesAHostServiceAtAnythingButOneAddress() {
        // Written into the rules as it stands: a blank or a line end would begin another rule.
        for (final String address :
                java.util.List.of("localhost", "192.0.2.0/24", "192.0.2.5 accept\naccept")) {
            org.assertj.core.api.Assertions.assertThatThrownBy(
                            () -> new NftRuleset(SecurityClass.OFFLINE).hostService(address))
                    .as("a declared service at '%s'", address)
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void opensAHostServiceOn443AndNoOtherPortOfTheHost() {
        for (final SecurityClass securityClass : SecurityClass.values()) {
            for (final String address : java.util.List.of("169.254.1.2", "192.0.2.5")) {
                final String rendered =
                        new NftRuleset(securityClass)
                                .hostEndpoint(gate(address))
                                .hostService(address)
                                .render();
                assertThat(
                                rendered.lines()
                                        .map(String::strip)
                                        .filter(
                                                line ->
                                                        line.contains(address)
                                                                && line.endsWith(" accept")))
                        .as("only the gate and TCP 443 accept the host in %s", securityClass)
                        .containsExactly(
                                "ip daddr " + address + " tcp dport 9418 accept",
                                "ip daddr " + address + " tcp dport 443 accept");
                assertThat(rendered)
                        .as("all other traffic still reaches the logged default drop")
                        .contains("policy drop;", "log prefix \"porelo-drop \" group 1")
                        .doesNotContain("elements = { " + address + " }");
            }
        }
    }

    @Test
    void aTaskReachesTheHostsLoopbackOnlyOnTheGatesAndTheHostServicesPorts() {
        // pasta carries 169.254.1.2 to the host's own loopback, where 'porelo task port' listens:
        // a forwarded port is one way, into the task, only while nothing else of the host's
        // loopback is accepted. Built as a task's start builds it, for every security class.
        for (final SecurityClass securityClass : SecurityClass.values()) {
            final NftRuleset ruleset =
                    new NftRuleset(securityClass)
                            .hostEndpoint(gate("169.254.1.2"))
                            .hostService("169.254.1.2");
            final java.util.List<String> accepting =
                    ruleset.render()
                            .lines()
                            .map(String::strip)
                            .filter(line -> line.endsWith(" accept"))
                            .toList();

            assertThat(accepting.stream().filter(line -> line.contains("169.254.")))
                    .as("the host's loopback in %s: the gate and TCP 443 alone", securityClass)
                    .containsExactly(
                            "ip daddr 169.254.1.2 tcp dport 9418 accept",
                            "ip daddr 169.254.1.2 tcp dport 443 accept");
            assertThat(accepting)
                    .as("no rule in %s takes every address or a forwarded port", securityClass)
                    .noneMatch(line -> line.contains("0.0.0.0/0"))
                    .noneMatch(line -> line.contains("::/0"))
                    .noneMatch(line -> line.contains("18080"));
        }
    }

    @Test
    void aProjectWithoutHostServicesGetsOnlyTheGateRule() {
        assertThat(
                        new NftRuleset(SecurityClass.GUARDED)
                                .hostEndpoint(gate("169.254.1.2"))
                                .render()
                                .lines()
                                .map(String::strip)
                                .filter(
                                        line ->
                                                line.contains("169.254.1.2")
                                                        && line.endsWith(" accept")))
                .as("a gate alone grants no host service")
                .containsExactly("ip daddr 169.254.1.2 tcp dport 9418 accept");
    }

    @Test
    void rendersTheGuardedRuleset() throws IOException {

        final String rendered =
                new NftRuleset(SecurityClass.GUARDED)
                        .allowV4("140.82.112.0/20")
                        .allowV6("2606:50c0::/32")
                        .render();

        assertThat(rendered).isEqualTo(golden("ruleset-guarded.nft"));
    }

    @Test
    void rendersTheOfflineRuleset() throws IOException {

        assertThat(new NftRuleset(SecurityClass.OFFLINE).render())
                .isEqualTo(golden("ruleset-offline.nft"));
    }

    @ParameterizedTest
    @EnumSource(SecurityClass.class)
    void countsARefusedQueryToAnAskedResolverByItsProtocolBeforeItIsLogged(
            final SecurityClass securityClass) {
        final String rules =
                new NftRuleset(securityClass)
                        .hostEndpoint(
                                new HostEndpoint(
                                        "gate", "169.254.1.2", 3000, Destination.Protocol.TCP))
                        .hostService("169.254.1.2")
                        .render();

        assertThat(rules)
                .contains("    set asked_udp {\n        type ipv4_addr\n        counter\n    }\n")
                .contains("    set asked_tcp {\n        type ipv4_addr\n        counter\n    }\n");
        final java.util.List<String> chain =
                rules.substring(rules.indexOf("chain egress"))
                        .lines()
                        .map(String::strip)
                        .filter(line -> !line.isEmpty() && !line.startsWith("#"))
                        .toList();
        // With the address first, the kernel counts a refused packet of the other protocol too.
        final int udp = chain.indexOf("udp dport 53 ip daddr @asked_udp continue");
        assertThat(udp).as("%s", chain).isPositive();
        assertThat(chain.get(udp + 1)).isEqualTo("tcp dport 53 ip daddr @asked_tcp continue");
        assertThat(chain.get(udp + 2)).startsWith("log prefix");
        assertThat(chain.subList(udp, chain.size()))
                .as("nothing is let through once it was counted as refused")
                .noneMatch(line -> line.endsWith("accept"));
    }

    @Test
    void alwaysDropsByDefault() {

        for (final SecurityClass securityClass : SecurityClass.values()) {
            assertThat(new NftRuleset(securityClass).render())
                    .as("security class %s", securityClass)
                    .contains("policy drop;");
        }
    }

    @Test
    void offlineConsultsNoAllowSetAtAll() {

        // Adding an address to an offline project must not open anything: the class decides, not
        // the set contents.
        final String rendered =
                new NftRuleset(SecurityClass.OFFLINE).allowV4("140.82.112.0/20").render();

        assertThat(rendered).doesNotContain("daddr @allowed_v4");
    }

    @Test
    void logsEveryDropSoTheClearancePromptHasSomethingToShow() {

        assertThat(new NftRuleset(SecurityClass.GUARDED).render())
                .contains("log prefix \"porelo-drop \" group 1");
    }

    @Test
    void allowsBothAddressFamiliesWhenNotOffline() {

        final String rendered =
                new NftRuleset(SecurityClass.ONLINE)
                        .allowV4("1.2.3.0/24")
                        .allowV6("2001:db8::/32")
                        .render();

        assertThat(rendered)
                .contains("elements = { 1.2.3.0/24 }")
                .contains("elements = { 2001:db8::/32 }")
                .contains("ip daddr @allowed_v4 tcp dport @allowed_ports accept")
                .contains("ip6 daddr @allowed_v6 tcp dport @allowed_ports accept");
    }

    @Test
    void reachesAnAllowedHostOnWebPortsOnly() {

        // The narrowing this exists for: an address enters the allow set from a clearance
        // approval, which names no port. Accepting every port to it
        // would hand an agent git-over-ssh, which is a push that never passes the gate.
        final String rendered =
                new NftRuleset(SecurityClass.GUARDED).allowV4("1.2.3.0/24").render();

        assertThat(rendered)
                .contains("elements = { 80, 443 }")
                .doesNotContain("ip daddr @allowed_v4 accept")
                .doesNotContain("ip6 daddr @allowed_v6 accept")
                .doesNotContain("udp dport @allowed_ports");
    }

    @Test
    void widensOnlyWhenAskedTo() {

        assertThat(new NftRuleset(SecurityClass.GUARDED).port(8443).render())
                .contains("elements = { 80, 443, 8443 }");
    }

    @Test
    void nothingButArpAndTheTwoInternetProtocolsIsEverAccepted() {
        // The chain sees every frame, so what no rule names - a frame of another kind, or one
        // behind a VLAN tag - has to be left to the policy.
        for (final SecurityClass securityClass : SecurityClass.values()) {
            final String rendered =
                    new NftRuleset(securityClass)
                            .hostEndpoint(gate("169.254.1.2"))
                            .hostEndpoint(gate("fd00::2"))
                            .hostService("169.254.1.2")
                            .allowV4("1.2.3.0/24")
                            .render();

            assertThat(rendered.lines().map(String::strip))
                    .as("the policy of %s", securityClass)
                    .contains(
                            "type filter hook egress devices = { @INTERFACES@ } priority filter;"
                                    + " policy drop;");
            assertThat(
                            rendered.lines()
                                    .map(String::strip)
                                    .filter(line -> !line.startsWith("#"))
                                    .filter(line -> line.contains("accept")))
                    .as("each accepting rule of %s names what it accepts", securityClass)
                    .isNotEmpty()
                    .allMatch(
                            line ->
                                    line.equals("ether type arp accept")
                                            || line.equals(
                                                    "icmpv6 type { nd-neighbor-solicit,"
                                                            + " nd-neighbor-advert } accept")
                                            || line.matches(
                                                    "ip6? daddr \\S+ (tcp|udp) dport \\S+ accept"));
        }
    }

    @Test
    void whatTheKernelSendsByItselfIsDroppedBeforeTheRecord() {
        assertThat(
                        new NftRuleset(SecurityClass.GUARDED)
                                .render()
                                .lines()
                                .map(String::strip)
                                .filter(line -> line.startsWith("log ") || line.endsWith(" drop")))
                .as("a task that does nothing leaves no line")
                .containsExactly(
                        "icmpv6 type { mld-listener-report, mld-listener-done, nd-router-solicit,"
                                + " mld2-listener-report } drop",
                        "log prefix \"porelo-drop \" group 1 queue-threshold 1");
    }

    @Test
    void offlineOpensNoPortEitherWay() {

        assertThat(new NftRuleset(SecurityClass.OFFLINE).allowV4("1.2.3.0/24").render())
                .doesNotContain("dport @allowed_ports");
    }

    @Test
    void keepsEntriesInTheOrderTheyWereAdded() {

        // A set whose order depends on hashing makes the golden files unstable and every diff
        // unreadable.
        final String rendered =
                new NftRuleset(SecurityClass.ONLINE)
                        .allowV4("10.0.0.0/8")
                        .allowV4("192.168.0.0/16")
                        .allowV4("172.16.0.0/12")
                        .render();

        assertThat(rendered).contains("elements = { 10.0.0.0/8, 192.168.0.0/16, 172.16.0.0/12 }");
    }

    private String golden(String name) throws IOException {
        try (InputStream in = getClass().getResourceAsStream("/golden/" + name)) {
            assertThat(in).as("fixture /golden/" + name).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
