package org.fuin.porelo.containers;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One network of a task, as Porelo keeps it: what makes it the task's own.
 *
 * @param network What podman has it as.
 * @param name The name the build knows it by.
 * @param labels The build's own labels, which are kept here alone.
 * @param created When it was made, in seconds since 1970.
 * @param removed Whether podman has it no more and its record goes next.
 */
record NetworkRecord(
        Engine.Network network,
        String name,
        Map<String, String> labels,
        long created,
        boolean removed) {

    /** Constructor that keeps its own copy. */
    NetworkRecord {
        labels = Map.copyOf(labels);
    }

    String id() {
        return network.id();
    }

    NetworkRecord gone() {
        return new NetworkRecord(network, name, labels, created, true);
    }

    Map<String, Object> written() {
        final Map<String, Object> written = new LinkedHashMap<>();
        written.put("id", network.id());
        written.put("own", network.name());
        written.put("bridge", network.bridge());
        written.put("gateways", network.gateways());
        written.put("name", name);
        written.put("labels", labels);
        written.put("created", created);
        written.put("removed", removed);
        return written;
    }

    /** Reads what {@link #written} gives, and refuses anything else. */
    static NetworkRecord read(final StrictObject from) {
        final List<String> gateways = from.texts("gateways");
        final NetworkRecord record =
                new NetworkRecord(
                        new Engine.Network(
                                from.required("id"),
                                from.required("own"),
                                from.required("bridge"),
                                gateways == null ? List.of() : gateways),
                        from.required("name"),
                        from.textMap("labels"),
                        from.number("created"),
                        from.flag("removed"));
        from.end(Map.of());
        return record;
    }

    /**
     * How a container is in a network.
     *
     * @param id The network's full id.
     * @param name The name the build knows the network by.
     * @param aliases The names the build gave the container there, beside its own.
     * @param address Its address there, empty while it does not run.
     */
    record Joined(String id, String name, List<String> aliases, String address) {

        /** Constructor that keeps its own copy. */
        Joined {
            aliases = List.copyOf(aliases);
        }

        Joined at(final String now) {
            return new Joined(id, name, aliases, now);
        }

        Map<String, Object> written() {
            final Map<String, Object> written = new LinkedHashMap<>();
            written.put("id", id);
            written.put("name", name);
            written.put("aliases", aliases);
            written.put("address", address);
            return written;
        }

        static Joined read(final StrictObject from) {
            final List<String> aliases = from.texts("aliases");
            final String address = from.text("address");
            final Joined joined =
                    new Joined(
                            from.required("id"),
                            from.required("name"),
                            aliases == null ? List.of() : aliases,
                            address == null ? "" : address);
            from.end(Map.of());
            return joined;
        }
    }
}
