package org.fuin.porelo.agent.api;

/**
 * The version of the contract between Porelo and an agent binary.
 *
 * <p>Porelo and the agents are packaged, versioned and installed separately, so at some point an
 * operator will have a combination nobody tested. The version here is what makes that a clear
 * message instead of a strange failure: an agent states which protocol it speaks, and Porelo
 * refuses another major or a higher minor than its own, while accepting an agent of the same major
 * at a lower or equal minor. Optional behavior is named explicitly in the adapter's describe.
 */
public final class AgentProtocol {

    /** The major of the agent service's contract, which the packages provide and require. */
    public static final int VERSION = AgentContracts.AGENT.major();

    private AgentProtocol() {
        throw new UnsupportedOperationException("Utility class");
    }
}
