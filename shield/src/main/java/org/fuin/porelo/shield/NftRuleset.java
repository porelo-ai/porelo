package org.fuin.porelo.shield;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.wire.EgressInterfaces;

/**
 * Generates the nftables ruleset loaded into a task container's network namespace.
 *
 * <p>The ruleset is generated on the host and written to a file before the container exists. The
 * nft hook only fills in the names of the container's interfaces, which exist no earlier, and pipes
 * it into {@code nft} inside the container's namespace, so the hook needs no knowledge of policy
 * and the policy can be inspected by an operator before anything runs.
 *
 * <p><strong>It stands on the task's network interfaces, not in its network stack.</strong> A
 * runtime that brings a network stack of its own hands its packets straight to the interface, past
 * every rule of the namespace's own output; at the interface each frame is seen, whoever made it.
 * What goes over the loopback leaves no interface here and is not judged. There is no state of
 * connections: each frame is judged by where it goes.
 *
 * <p><strong>The chain drops by default.</strong> Everything else in this class widens that, never
 * narrows it, so a bug that loses a rule fails towards no connectivity rather than towards an open
 * container.
 *
 * <p><strong>An address in the allow set opens web ports, not the host.</strong> Only {@link
 * NftEgressEnforcement} adds one, when a person approves a bare address, and what they approve is a
 * <em>host</em> and never a port. Accepting every port there would grant far more than they meant -
 * notably git over ssh, which would let an agent push straight past the gate. The ports are
 * therefore matched explicitly, as the rules for this host's endpoints do. A name never leads here:
 * what a task reaches by name goes through its proxy.
 */
public class NftRuleset {

    /** NFLOG group the reader listens on. */
    public static final int NFLOG_GROUP = 1;

    /** Log prefix on every dropped packet, used to recognize Porelo's own events. */
    public static final String DROP_PREFIX = "porelo-drop";

    /** The only port a declared host service opens, also stated in {@code doc/reach.md}. */
    public static final int HOST_SERVICE_PORT = 443;

    private final SecurityClass securityClass;

    private final Set<String> allowedV4 = new LinkedHashSet<>();

    private final Set<String> allowedV6 = new LinkedHashSet<>();

    private final Set<HostEndpoint> hostEndpoints = new LinkedHashSet<>();

    private final Set<String> hostServices = new LinkedHashSet<>();

    /**
     * The ports a declared host is opened on, unless the project names others. Stated to the
     * operator in {@code doc/reach.md}, and a test holds the two together.
     */
    public static final List<Integer> DEFAULT_PORTS = List.of(80, 443);

    /** The set that counts the refused queries over UDP to the resolvers a probe asked. */
    static final String ASKED_UDP = "asked_udp";

    /** The set that counts those over TCP. */
    static final String ASKED_TCP = "asked_tcp";

    private final Set<Integer> ports = new LinkedHashSet<>(DEFAULT_PORTS);

    /**
     * Constructor with the project's security class.
     *
     * @param securityClass Decides whether any egress is possible at all.
     */
    public NftRuleset(SecurityClass securityClass) {
        this.securityClass = securityClass;
    }

    /**
     * Allows egress to an IPv4 address or network, on the allowed ports only.
     *
     * @param cidr Address or CIDR block.
     * @return This instance.
     */
    public NftRuleset allowV4(String cidr) {
        allowedV4.add(cidr);
        return this;
    }

    /**
     * Allows egress to an IPv6 address or network, on the allowed ports only.
     *
     * @param cidr Address or CIDR block.
     * @return This instance.
     */
    public NftRuleset allowV6(String cidr) {
        allowedV6.add(cidr);
        return this;
    }

    /**
     * Adds a port to the ones reachable at an allowed address.
     *
     * <p>The default is 80 and 443, which is what a package registry, a provider API and an https
     * clone need. Anything beyond that is a deliberate widening and belongs in the project's own
     * declaration rather than here.
     *
     * @param port TCP port.
     * @return This instance.
     */
    public NftRuleset port(int port) {
        ports.add(port);
        return this;
    }

    /**
     * Allows the container to reach one endpoint of this host.
     *
     * <p>Separate from {@link #allowV4(String)} so it survives the security class: an offline
     * project still pushes to the gate, because the gate is on this machine and is the *reason* the
     * project can be offline. Blocking it would mean an offline agent could not commit at all.
     *
     * @param endpoint The endpoint, with its own port and protocol.
     * @return This instance.
     */
    public NftRuleset hostEndpoint(HostEndpoint endpoint) {
        hostEndpoints.add(endpoint);
        return this;
    }

    /**
     * Opens TCP 443 on the host for a declared service, in every security class.
     *
     * @param address The address the task reaches this host at, one IPv4 or IPv6 literal.
     * @return This instance.
     * @throws IllegalArgumentException If it is none.
     */
    public NftRuleset hostService(String address) {
        hostServices.add(HostEndpoint.literal(address));
        return this;
    }

    /**
     * Renders the ruleset.
     *
     * @return File content, ending in a line separator.
     */
    public String render() {

        final List<String> lines = new ArrayList<>();

        lines.add(
                "# Generated by Porelo for security class '"
                        + securityClass.name().toLowerCase()
                        + "'. Do not edit.");
        lines.add("# Loaded inside the container's network namespace by the nft hook.");
        lines.add("");
        lines.add("table netdev porelo {");
        lines.add("");
        lines.add("    set allowed_v4 {");
        lines.add("        type ipv4_addr");
        lines.add("        flags interval");
        lines.add(elements(allowedV4));
        lines.add("    }");
        lines.add("");
        lines.add("    set allowed_v6 {");
        lines.add("        type ipv6_addr");
        lines.add("        flags interval");
        lines.add(elements(allowedV6));
        lines.add("    }");
        lines.add("");
        lines.add("    set allowed_ports {");
        lines.add("        type inet_service");
        lines.add("        elements = { " + join(ports) + " }");
        lines.add("    }");
        lines.add("");
        // Filled by the probe of a task's block, which reads their counts before and after it.
        for (final String asked : List.of(ASKED_UDP, ASKED_TCP)) {
            lines.add("    set " + asked + " {");
            lines.add("        type ipv4_addr");
            lines.add("        counter");
            lines.add("    }");
            lines.add("");
        }
        lines.add("    chain egress {");
        lines.add(
                "        # The nft hook names every network interface of the task here but its"
                        + " loopback.");
        lines.add(
                "        type filter hook egress devices = { "
                        + EgressInterfaces.PLACEHOLDER
                        + " } priority filter; policy drop;");
        lines.add("");
        lines.add(
                "        # How an address of the local network is found; it carries no data of the"
                        + " task's.");
        lines.add("        ether type arp accept");
        lines.add("        icmpv6 type { nd-neighbor-solicit, nd-neighbor-advert } accept");

        if (!hostEndpoints.isEmpty()) {
            lines.add("");
            lines.add(
                    "        # What serves this task on this machine, its git gate first. Allowed");
            lines.add("        # for every security class including offline: the gate is why an");
            lines.add(
                    "        # offline project can still commit, and nothing here leaves the host.");
            for (final HostEndpoint endpoint : hostEndpoints) {
                lines.add("        " + endpoint.rule());
            }
        }

        for (final String address : hostServices) {
            lines.add(
                    "        "
                            + HostEndpoint.family(address)
                            + " daddr "
                            + address
                            + " tcp dport "
                            + HOST_SERVICE_PORT
                            + " accept");
        }

        if (securityClass != SecurityClass.OFFLINE) {
            lines.add("");
            lines.add(
                    "        # Web ports only. A person allows an ADDRESS here and cannot name a");
            lines.add("        # port, so accepting every port would grant more than they meant -");
            lines.add("        # git over ssh above all, which pushes past the gate. No udp: a");
            lines.add("        # client that cannot reach HTTP/3 falls back to TCP.");
            lines.add("        ip daddr @allowed_v4 tcp dport @allowed_ports accept");
            lines.add("        ip6 daddr @allowed_v6 tcp dport @allowed_ports accept");
        } else {
            lines.add("");
            lines.add("        # Security class 'offline': no egress set is consulted at all.");
        }

        lines.add("");
        lines.add(
                "        # What the kernel sends by itself as an interface comes up: dropped without a"
                        + " line.");
        lines.add(
                "        icmpv6 type { mld-listener-report, mld-listener-done, nd-router-solicit,"
                        + " mld2-listener-report } drop");
        lines.add("");
        lines.add("        # Everything that reaches this point is dropped by the chain policy.");
        lines.add(
                "        # A query to an upstream resolver is counted first, for the probe of this");
        lines.add(
                "        # block. The protocol stands before the address: the kernel counts where");
        lines.add("        # the address matches, whatever the packet's protocol.");
        lines.add("        udp dport 53 ip daddr @" + ASKED_UDP + " continue");
        lines.add("        tcp dport 53 ip daddr @" + ASKED_TCP + " continue");
        lines.add("        # It is logged first, which is what the clearance prompt is built on.");
        // Sent at once, not held for a batch: the prompt sees a stopped connection when it happens.
        lines.add(
                "        log prefix \""
                        + DROP_PREFIX
                        + " \" group "
                        + NFLOG_GROUP
                        + " queue-threshold 1");
        lines.add("    }");
        lines.add("}");

        return String.join("\n", lines) + "\n";
    }

    private static String join(Set<Integer> values) {
        return values.stream()
                .map(String::valueOf)
                .collect(java.util.stream.Collectors.joining(", "));
    }

    private static String elements(Set<String> values) {
        if (values.isEmpty()) {
            return "        # (no entries)";
        }
        return "        elements = { " + String.join(", ", values) + " }";
    }
}
