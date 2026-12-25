package org.fuin.porelo.shield;

import java.util.List;
import java.util.Objects;
import org.fuin.porelo.core.project.SecurityClass;
import org.jspecify.annotations.Nullable;

/**
 * What a task's firewall opens, as its start decided it from the project file: kept in memory from
 * then on, so that what was loaded can be compared with it and never with a file anyone could have
 * changed since.
 *
 * <p>No name is in it: names are decided by the task's resolver and its proxy, which run on this
 * host and are two of the endpoints the rules open.
 *
 * @param securityClass Decides whether any egress is possible at all.
 * @param hostEndpoints Every address and port of this host the task may reach, opened in every
 *     security class, offline included, and fixed for the task's life.
 * @param hostAddress Where the task reaches this host's declared services, one IPv4 or IPv6
 *     literal, or {@code null} when it reaches none.
 * @param hostServices Names of this host's services the task may reach at that address, on {@link
 *     NftRuleset#HOST_SERVICE_PORT} alone.
 */
public record EgressRules(
        SecurityClass securityClass,
        List<HostEndpoint> hostEndpoints,
        @Nullable String hostAddress,
        List<String> hostServices) {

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
     * <p>No class opens a port 53 to an upstream resolver: the task's lookups go to its own
     * resolver on this host.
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
        }
        return ruleset.render();
    }
}
