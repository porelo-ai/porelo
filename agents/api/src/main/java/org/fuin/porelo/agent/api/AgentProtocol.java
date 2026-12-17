package org.fuin.porelo.agent.api;

import org.fuin.porelo.wire.adapter.AdapterProtocol;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;

/**
 * The contract between Porelo and an agent binary.
 *
 * <p>Porelo and the agents are packaged, versioned and installed separately, so at some point an
 * operator will have a combination nobody tested. The version here is what makes that a clear
 * message instead of a strange failure: an agent states which protocol it speaks, and Porelo
 * refuses another major or a higher minor than its own, while accepting an agent of the same major
 * at a lower or equal minor. Optional behavior is named explicitly in the adapter's describe.
 */
public final class AgentProtocol {

    /** Varlink interface both sides implement. */
    public static final String INTERFACE = AgentContracts.AGENT.varlinkInterface();

    /** The exact Agent service contract version reported in the common describe. */
    public static final int VERSION = AgentContracts.AGENT.version();

    /** Returns the adapter's services and functions through the common describe interface. */
    public static final String DESCRIBE = AdapterProtocol.DESCRIBE;

    /** Returns the agent's definition. */
    public static final String DEFINITION = AgentContracts.AGENT.wireName("Definition");

    /** Returns the agent's image layer. */
    public static final String IMAGE_LAYER = AgentContracts.AGENT.wireName("ImageLayer");

    /** Returns the agent's non-interactive flags. */
    public static final String HEADLESS = AgentContracts.AGENT.wireName("Headless");

    /** Reads one answer's usage from what the proxy observed. */
    public static final String READ_USAGE = AgentContracts.AGENT.wireName("ReadUsage");

    /** The error of a call needing a function the adapter does not serve. */
    public static final String NOT_SUPPORTED = INTERFACE + "." + FunctionNotSupported.ERROR;

    /** Reads the agent's credential out of a config directory. */
    public static final String EXTRACT_CREDENTIAL =
            AgentContracts.AGENT.wireName("ExtractCredential");

    /** Says what the agent finds of itself on this machine; never a credential's value. */
    public static final String FIND = AgentContracts.AGENT.wireName("Find");

    /** Returns the files an agent needs placed in a container before it starts. */
    public static final String CONTAINER_SETUP = AgentContracts.AGENT.wireName("ContainerSetup");

    /** Builds the command line for a non-interactive run. */
    public static final String BUILD_COMMAND = AgentContracts.AGENT.wireName("BuildCommand");

    /** Streams formatted log lines read from a file. */
    public static final String FORMAT_LOG = AgentContracts.AGENT.wireName("FormatLog");

    /** Formats lines of the agent's output in place; a line it hides answers null. */
    public static final String FORMAT = AgentContracts.AGENT.wireName("Format");

    /**
     * Reads one line of the agent's output for the end of its run. Answered by an agent that knows
     * its end.
     */
    public static final String ENDED = AgentContracts.AGENT.wireName("Ended");

    /**
     * Reads lines of the agent's output for the tool calls they start or end, each event naming the
     * index of its line in the batch. Covered by the optional {@code tool-events} function.
     */
    public static final String TOOL_EVENTS = AgentContracts.AGENT.wireName("ToolEvents");

    private AgentProtocol() {
        throw new UnsupportedOperationException("Utility class");
    }
}
