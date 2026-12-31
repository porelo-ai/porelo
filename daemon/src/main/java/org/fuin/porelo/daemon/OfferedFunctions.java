package org.fuin.porelo.daemon;

import java.util.Collection;
import java.util.Set;
import java.util.TreeSet;

/**
 * The functions a daemon offers, by the names its contracts give them. The core is always among
 * them; Porelo's own daemon offers {@link #ALL}.
 *
 * @param offered Their names; the core need not be named.
 */
record OfferedFunctions(Set<String> offered) {

    /** The function every daemon offers. */
    static final String CORE = "TaskControl";

    /** The function without which a start has to say that it has no gate. */
    static final String GATE = "Gate";

    private static final Set<String> NAMES =
            Set.of(
                    CORE,
                    "Agents",
                    "Egress",
                    "Events",
                    GATE,
                    "HostDirectory",
                    "Machine",
                    "Messaging",
                    "Projects",
                    "TakeOut",
                    "TaskCare",
                    "TaskCertificates",
                    "TaskFiles",
                    "TaskHistory",
                    "TaskReports",
                    "Vault");

    /** Every function there is. */
    static final OfferedFunctions ALL = new OfferedFunctions(NAMES);

    /**
     * Adds the core to the functions named.
     *
     * @throws IllegalArgumentException When a name is no function's.
     */
    OfferedFunctions {
        requireKnown(offered);
        final Set<String> all = new TreeSet<>(offered);
        all.add(CORE);
        offered = Set.copyOf(all);
    }

    /**
     * Tells whether a function is offered.
     *
     * @param function Its name.
     * @return Whether it is.
     */
    boolean offers(final String function) {
        return offered.contains(function);
    }

    /**
     * Refuses names that are no function's.
     *
     * @param names The names.
     * @throws IllegalArgumentException When one is not.
     */
    static void requireKnown(final Collection<String> names) {
        for (final String name : names) {
            if (!NAMES.contains(name)) {
                throw new IllegalArgumentException("The daemon has no function " + name);
            }
        }
    }
}
