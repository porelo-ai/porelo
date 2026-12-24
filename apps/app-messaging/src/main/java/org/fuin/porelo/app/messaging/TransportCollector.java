package org.fuin.porelo.app.messaging;

import java.net.InetAddress;
import java.net.URI;
import java.util.List;
import java.util.Set;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.RunningTelemetry;
import org.fuin.porelo.wire.BoundedCommand;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;

/**
 * The one address and port a fenced verb may send its telemetry to: that of the collector porelod
 * itself uses, whose settings the verb is started with.
 *
 * @param address The address, resolved when the verb starts.
 * @param port The port, the only one of that address.
 */
record TransportCollector(InetAddress address, int port) {

    /** Looks up a collector's name in a time that holds up no verb. */
    @FunctionalInterface
    interface Names {

        /**
         * Returns the address of a name.
         *
         * @param host The name.
         * @return Its first address, or {@code null} when none is known in time.
         */
        @Nullable InetAddress address(String host);
    }

    /** The verbs that only answer about the transport itself, so they send no telemetry. */
    private static final Set<String> SILENT = Set.of("describe", "settings");

    /**
     * Returns the collector of a verb's run. What the telemetry library would not send to is not
     * opened either.
     *
     * @param verb The verb with the environment it runs with.
     * @param offline Whether its project is offline, for which no name is looked up.
     * @param names Looks up a name, {@code null} for one it does not know in time.
     * @return The collector, or {@code null} when the run sends nothing or the address is of no
     *     use. That never refuses the verb: telemetry is not what it is run for.
     */
    static @Nullable TransportCollector of(
            final Command verb, final boolean offline, final Names names) {
        final URI uri =
                SILENT.contains(name(verb.arguments()))
                        ? null
                        : RunningTelemetry.collector(verb.environment());
        if (uri == null) {
            return null;
        }
        final InetAddress address = address(uri.getHost(), offline, names);
        return address == null ? null : new TransportCollector(address, port(uri));
    }

    /** The verb's name: the first argument after the bound, the program and the limits. */
    private static String name(final List<String> all) {
        final List<String> arguments = all.subList(BoundedCommand.programIn(all), all.size());
        final int at = arguments.size() > 1 && LimitFactors.OPTION.equals(arguments.get(1)) ? 3 : 1;
        return at < arguments.size() ? arguments.get(at) : "";
    }

    private static int port(final URI uri) {
        if (uri.getPort() > 0) {
            return uri.getPort();
        }
        return "https".equals(uri.getScheme()) ? 443 : 80;
    }

    private static @Nullable InetAddress address(
            final String given, final boolean offline, final Names names) {
        final String host = given.replaceAll("^\\[|]$", "");
        final InetAddress address;
        if ("localhost".equals(host)) {
            address = InetAddress.ofLiteral("127.0.0.1");
        } else {
            final InetAddress literal = TransportFence.literal(host);
            address = literal != null || offline ? literal : named(host, names);
        }
        // nft takes no scope, and no such address is one collector's.
        return address == null
                        || address.getHostAddress().contains("%")
                        || TransportFence.unreachable(address)
                ? null
                : address;
    }

    /** As for a reach, a name's answer never maps a port of this machine. */
    private static @Nullable InetAddress named(final String host, final Names names) {
        final InetAddress found = names.address(host);
        return found == null || found.isLoopbackAddress() ? null : found;
    }
}
