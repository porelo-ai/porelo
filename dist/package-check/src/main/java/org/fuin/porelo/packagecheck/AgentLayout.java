package org.fuin.porelo.packagecheck;

import java.util.List;

/**
 * Checks that an agent's package installs as an adapter: its program as the file {@code adapter} of
 * a directory of its own under {@code /usr/libexec/porelo/adapters}, and nothing in the per-kind
 * directories Porelo no longer looks in.
 *
 * <p>The stub is packaged that way so the install in a clean container proves the adapter is found
 * there. A package that still put its program into an old directory would not be found and prove
 * nothing.
 */
final class AgentLayout {

    /** Where a package puts the directory of its adapter. */
    static final String ADAPTERS = "/usr/libexec/porelo/adapters/";

    /** The directories adapters were found in before each had one of its own. */
    static final List<String> OLD =
            List.of(
                    "/usr/libexec/porelo/agents/",
                    "/usr/libexec/porelo/ecosystems/",
                    "/usr/libexec/porelo/transports/",
                    "/usr/libexec/porelo/builds/",
                    "/usr/share/porelo/agents.d/");

    private AgentLayout() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Checks what one agent package installs.
     *
     * @param label the package, for the report
     * @param files every file the package installs, by absolute path
     * @param report where the verdicts go
     */
    static void check(String label, List<String> files, Report report) {
        final List<String> adapters =
                files.stream()
                        .filter(file -> file.startsWith(ADAPTERS) && file.endsWith("/adapter"))
                        .toList();
        report.check(
                adapters.size() == 1,
                label + " installs its adapter as " + String.join(", ", adapters),
                label
                        + " installs "
                        + adapters.size()
                        + " adapters under "
                        + ADAPTERS
                        + ", not one");
        final List<String> named =
                files.stream().filter(file -> OLD.stream().anyMatch(file::startsWith)).toList();
        report.check(
                named.isEmpty(),
                label + " installs nothing in a directory adapters were found in before",
                label + " installs " + String.join(", ", named) + ", where no adapter is found");
    }
}
