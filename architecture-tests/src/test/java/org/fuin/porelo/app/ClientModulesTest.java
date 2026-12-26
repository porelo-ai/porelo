package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/**
 * Keeps {@code porelo-client} buildable for a machine without a container runtime: it reaches,
 * directly or through another module, only the modules named here. Harm guarded: a dependency that
 * brings the runtime, the shield, the gate, the supervisor, the daemon or the agents along.
 */
class ClientModulesTest {

    private static final String CLIENT = "porelo-client";

    /** Every module of this repository the client may reach. */
    private static final Set<String> ALLOWED =
            Set.of(
                    "porelo-core",
                    "porelo-core-file",
                    "porelo-core-process",
                    // Reads files that belong to root, and depends on wire alone, as
                    // ModuleRelationsTest holds.
                    "porelo-host-files",
                    "porelo-wire",
                    "porelo-wire-adapter",
                    "porelo-vault",
                    "porelo-organization-api",
                    "porelo-organization-access",
                    // Asks the installed forge adapters for a person's keys and roles, and depends
                    // on
                    // modules of this list alone.
                    "porelo-organization-forge",
                    "porelo-organization-git-tree",
                    "porelo-build-api",
                    "porelo-ecosystem-api",
                    "porelo-app-account",
                    // The error lines and the version, one shape for both programs.
                    "porelo-app-cli",
                    "porelo-app-identity",
                    "porelo-app-certify",
                    "porelo-app-organization");

    @Test
    void theClientReachesOnlyTheNamedModules() {
        assertThat(refused(ModuleRelationsTest.directDependencies()))
                .as("modules porelo-client reaches that ClientModulesTest does not name")
                .isEmpty();
    }

    @Test
    void aModuleReachedThroughAnotherOneIsFound() {
        final Map<String, Set<String>> planted =
                new HashMap<>(ModuleRelationsTest.directDependencies());
        planted.put("porelo-app-cli", Set.of("porelo-app-account", "porelo-gate"));

        assertThat(refused(planted)).contains("porelo-gate");
    }

    /**
     * Returns the modules the client reaches that are not allowed; other repositories' are left
     * out.
     */
    private static Set<String> refused(final Map<String, Set<String>> direct) {
        assertThat(direct).containsKey(CLIENT);
        final Set<String> reached = new TreeSet<>();
        final Deque<String> next = new ArrayDeque<>(List.of(CLIENT));
        while (!next.isEmpty()) {
            for (final String module : direct.getOrDefault(next.remove(), Set.of())) {
                if (direct.containsKey(module) && reached.add(module)) {
                    next.add(module);
                }
            }
        }
        reached.removeAll(ALLOWED);
        return reached;
    }
}
