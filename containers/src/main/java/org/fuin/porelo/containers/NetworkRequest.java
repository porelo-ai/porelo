package org.fuin.porelo.containers;

import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * What a build asks of a new network, read by an allowlist as a {@link CreateRequest} is.
 *
 * @param name The name it wants.
 * @param labels The build's own labels, which podman never gets.
 */
record NetworkRequest(String name, Map<String, String> labels) {

    /** What Docker calls its own networks, which a build's network is never called. */
    private static final Set<String> TAKEN =
            Set.of("default", "bridge", "host", "none", "container");

    private static final Pattern NAME = Pattern.compile("[a-zA-Z0-9][a-zA-Z0-9_.-]{0,62}");

    private static final Pattern ID = Pattern.compile("[0-9a-f]{64}");

    private static final String FIXED = "Porelo alone chooses a network's addresses and options";

    private static final Map<String, String> WHY =
            Map.of(
                    "Options",
                    FIXED,
                    "EnableIPv6",
                    FIXED,
                    "Attachable",
                    "a network is joined by this task's containers alone",
                    "Ingress",
                    "a network leads to no other machine",
                    "ConfigOnly",
                    FIXED,
                    "ConfigFrom",
                    FIXED);

    /** Constructor that keeps its own copy. */
    NetworkRequest {
        labels = Map.copyOf(labels);
    }

    static NetworkRequest read(final StrictObject body) {
        final String name = body.required("Name");
        if (!named(name)) {
            throw new Refused(
                    400,
                    "a network's name has at most 63 letters, digits, _, . and -, and is none of"
                            + " Docker's own");
        }
        final String driver = body.text("Driver");
        if (driver != null && !"bridge".equals(driver)) {
            throw new Refused(403, "Driver is refused: a task's networks are bridges");
        }
        // A network is internal whatever is asked, and the answer to an inspect says so.
        body.flag("Internal");
        // A name is given once in any case.
        body.flag("CheckDuplicate");
        final StrictObject addresses = body.object("IPAM");
        if (!"default".equals(addresses.text("Driver")) && addresses.given("Driver")) {
            throw new Refused(403, "IPAM.Driver is refused: " + FIXED);
        }
        addresses.end(Map.of("Config", FIXED, "Options", FIXED));
        final NetworkRequest read = new NetworkRequest(name, body.textMap("Labels"));
        body.end(WHY);
        return read;
    }

    /** Whether a text can be the name of a build's network. */
    static boolean named(final String name) {
        return alias(name) && !TAKEN.contains(name);
    }

    /** Whether a text can mean a build's network: its name, or its id, which is longer. */
    static boolean meant(final String asked) {
        return named(asked) || ID.matcher(asked).matches();
    }

    /** Whether a text can be a name a container is reached by in its network. */
    static boolean alias(final String name) {
        return NAME.matcher(name).matches();
    }
}
