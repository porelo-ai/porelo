package org.fuin.porelo.core.feature;

import java.util.List;
import java.util.regex.Pattern;

/** The features' names and where their files lie. */
public final class Features {

    /** The features' directory, the same on every machine. */
    public static final String DIRECTORY = "/run/porelo-features";

    /** A feature's name. */
    public static final Pattern NAME = Pattern.compile("[a-z][a-z0-9-]{0,31}");

    /** The message filter, which screens what a task is given and what it sends. */
    public static final String FILTER = "filter";

    /** The host's own forge, whose tokens a host makes for its tasks. */
    public static final String FORGE = "forge";

    /** gVisor, the runtime a project's tasks may run under instead of the machine's own. */
    public static final String GVISOR = "gvisor";

    /** The features the installation knows, in the order it installs them. */
    public static final List<String> KNOWN =
            List.of("matrix", FORGE, "kvm", "vm-pool", FILTER, GVISOR);

    /** The exit of a removal or a hold refused while the feature is held or being taken out. */
    public static final int HELD = 75;

    /** The exit when a feature's lock cannot be checked, or the feature is not installed. */
    public static final int CANNOT_CHECK = 69;

    private Features() {}

    /**
     * Checks a feature's name.
     *
     * @param name The name.
     * @return The name.
     * @throws IllegalArgumentException When it does not match {@link #NAME}.
     */
    public static String requireName(String name) {
        if (!NAME.matcher(name).matches())
            throw new IllegalArgumentException(
                    "A feature's name must match " + NAME.pattern() + ": " + name);
        return name;
    }
}
