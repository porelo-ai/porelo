package org.fuin.porelo.agent.api;

import java.util.List;
import org.fuin.porelo.wire.adapter.ServiceContract;
import org.fuin.porelo.wire.adapter.ServiceContract.Function;

/** The agent service's functions and their methods, as data. */
public final class AgentContracts {

    /** The agent service, using the Agent contract at version 7. */
    public static final ServiceContract AGENT =
            new ServiceContract(
                    "agent",
                    "Agent",
                    7,
                    List.of(
                            Function.mandatory("definition", "Definition"),
                            Function.mandatory("build-command", "BuildCommand"),
                            Function.optional("extract-credential", "ExtractCredential"),
                            Function.optional("find", "Find"),
                            Function.optional("container-setup", "ContainerSetup"),
                            Function.optional("format-log", "Format", "FormatLog"),
                            Function.optional("ended", "Ended"),
                            Function.optional("tool-events", "ToolEvents"),
                            Function.optional("image-layer", "ImageLayer"),
                            Function.optional("headless", "Headless"),
                            Function.optional("read-usage", "ReadUsage")));

    /** The services an agent executable may describe. */
    public static final List<ServiceContract> KNOWN = List.of(AGENT);

    private AgentContracts() {
        throw new UnsupportedOperationException("Constants");
    }
}
