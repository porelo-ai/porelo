package org.fuin.porelo.agent.api;

import java.util.List;
import org.fuin.porelo.contracts.adapter.agent.AgentContract;
import org.fuin.porelo.contracts.base.Contract;

/** The agent service's contract: its version, its functions and the calls each covers. */
public final class AgentContracts {

    /** The agent service. */
    public static final Contract AGENT = AgentContract.CONTRACT;

    /** The contracts an agent is held to. */
    public static final List<Contract> KNOWN = List.of(AGENT);

    private AgentContracts() {
        throw new UnsupportedOperationException("Constants");
    }
}
