package org.fuin.porelo.app;

import java.util.List;
import java.util.Map;
import org.fuin.porelo.agent.api.AgentContracts;
import org.fuin.porelo.contracts.base.Json;

/** What a stand-in agent adapter says when asked to describe itself. */
final class AgentFixture {

    /**
     * The start of a shell script that describes an agent of this name, as the finder asks, and
     * goes on with whatever follows for any other call.
     *
     * @param name The agent's name, which is its directory's.
     * @return The script's first lines.
     */
    static String describing(final String name) {
        return "#!/bin/sh\nif [ \"$1\" = describe ]; then cat <<'EOF'\n"
                + Json.write(
                        Map.of(
                                "adapter",
                                name,
                                "services",
                                List.of(
                                        Map.of(
                                                "name",
                                                "agent",
                                                "contract",
                                                "Agent",
                                                "version",
                                                AgentContracts.AGENT.major()
                                                        + "."
                                                        + AgentContracts.AGENT.minor(),
                                                "functions",
                                                List.of("definition", "build-command"),
                                                "credentialKinds",
                                                List.of("api-key")))))
                + "\nEOF\nexit 0; fi\n";
    }

    private AgentFixture() {}
}
