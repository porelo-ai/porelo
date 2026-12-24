package org.fuin.porelo.shield;

import java.util.List;
import java.util.Objects;
import org.fuin.porelo.core.project.SecurityClass;
import org.jspecify.annotations.Nullable;

/**
 * What a task may reach, as its start decided it from the project file's egress and the egress
 * sets: kept in memory from then on, so that what was loaded can be compared with it and never with
 * a file anyone could have changed since.
 *
 * <p>Refusal comes before allowance in the resolver's reading, though the order does not decide it:
 * dnsmasq takes the longest match, so a refused name wins over any allowance of it or of its
 * parent.
 *
 * @param securityClass Decides whether any egress is possible at all.
 * @param hostEndpoints Every address and port of this host the task may reach, opened in every
 *     security class, offline included, and fixed for the task's life.
 * @param hostAddress Where the task reaches this host's declared services, one IPv4 or IPv6
 *     literal, or {@code null} when it reaches none.
 * @param hostServices Names of this host's services the task may reach at that address, on {@link
 *     NftRuleset#HOST_SERVICE_PORT} alone.
 * @param upstreams The upstream resolvers the task's resolver forwards allowed names to.
 * @param allowed Names the task may resolve and reach.
 * @param refused Names the task's resolver refuses, whatever allows them.
 */
public record EgressRules(
        SecurityClass securityClass,
        List<HostEndpoint> hostEndpoints,
        @Nullable String hostAddress,
        List<String> hostServices,
        List<String> upstreams,
        List<String> allowed,
        List<String> refused) {

    /**
     * Copies the lists, and refuses host services without an address to reach them at.
     *
     * @throws NullPointerException If host services are declared without this host's address.
     * @throws IllegalArgumentException If this host's address is no IPv4 or IPv6 literal.
     */
    public EgressRules {
        Objects.requireNonNull(securityClass, "securityClass");
        hostEndpoints = List.copyOf(hostEndpoints);
        hostServices = List.copyOf(hostServices);
        upstreams = List.copyOf(upstreams);
        allowed = List.copyOf(allowed);
        refused = List.copyOf(refused);
        if (hostAddress != null) {
            HostEndpoint.literal(hostAddress);
        }
        if (!hostServices.isEmpty()) {
            Objects.requireNonNull(
                    hostAddress, "declared host services require this host's address");
        }
    }

    /**
     * Returns the firewall's rules for the task's namespace.
     *
     * <p>No class opens a port to the upstream for the agent: an online task's remote is its gate,
     * like a guarded one's, and only the task's own resolver reaches the upstream.
     *
     * @return The ruleset, as the hook loads it.
     */
    public String ruleset() {
        final NftRuleset ruleset = new NftRuleset(securityClass);
        // Before the security-class check on purpose: they are on this machine, and an offline
        // project still has to be able to commit.
        hostEndpoints.forEach(ruleset::hostEndpoint);
        if (hostAddress != null && !hostServices.isEmpty()) {
            ruleset.hostService(hostAddress);
        }
        if (securityClass != SecurityClass.OFFLINE) {
            ruleset.localV4("127.0.0.0/8");
            // The resolver runs INSIDE this namespace, so its own upstream queries are subject to
            // this ruleset. Without these rules dnsmasq answers every query with REFUSED and the
            // container looks like it has no network at all.
            upstreams.forEach(ruleset::resolver);
        }
        return ruleset.render();
    }

    /**
     * Returns the task's resolver's policy.
     *
     * @return The policy.
     */
    public DnsPolicy dns() {
        final DnsPolicy policy = new DnsPolicy(securityClass);
        refused.forEach(policy::refuse);
        // Every allowed domain, not just the upstream. Resolving a name and being allowed to reach
        // it are the same decision: a domain that resolves but is then dropped produces a clearance
        // prompt for a host the definition already declared, which is a prompt about nothing.
        allowed.forEach(policy::autoAllow);
        // Anything the policy does not allow is NXDOMAIN before it ever reaches them.
        upstreams.forEach(policy::upstream);
        for (final String name : hostServices) {
            policy.hostService(name, Objects.requireNonNull(hostAddress, "hostAddress"));
        }
        return policy;
    }
}
