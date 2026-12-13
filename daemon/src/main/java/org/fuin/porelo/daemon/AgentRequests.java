package org.fuin.porelo.daemon;

import java.util.List;
import org.fuin.porelo.app.agents.AgentSignInStartRequest;
import org.fuin.porelo.app.agents.AgentSignInWaitRequest;
import org.fuin.porelo.app.agents.EcosystemsRequest;
import org.fuin.porelo.app.agents.ModelsRequest;
import org.fuin.porelo.daemon.TypedMethods.RequestType;

/** The requests of the contract part 40-agent, each with its record and reading. */
final class AgentRequests {

    static final RequestType<NoRequest> PROVIDERS = NoRequest.type("Providers");
    static final RequestType<ModelsRequest> MODELS =
            new RequestType<>("Models", ModelsRequest.class, ModelsRequest::from);
    static final RequestType<NoRequest> AGENTS = NoRequest.type("Agents");
    static final RequestType<NoRequest> AGENT_SIGN_INS = NoRequest.type("AgentSignIns");
    static final RequestType<AgentSignInStartRequest> AGENT_SIGN_IN_START =
            new RequestType<>(
                    "AgentSignInStart",
                    AgentSignInStartRequest.class,
                    AgentSignInStartRequest::from);
    static final RequestType<AgentSignInWaitRequest> AGENT_SIGN_IN_WAIT =
            new RequestType<>(
                    "AgentSignInWait", AgentSignInWaitRequest.class, AgentSignInWaitRequest::from);
    static final RequestType<EcosystemsRequest> ECOSYSTEMS =
            new RequestType<>("Ecosystems", EcosystemsRequest.class, EcosystemsRequest::from);
    static final RequestType<NoRequest> INSTALLABLE = NoRequest.type("Installable");

    /** Every method of the part, in the contract's order. */
    static final List<RequestType<?>> ALL =
            List.of(
                    PROVIDERS,
                    MODELS,
                    AGENTS,
                    AGENT_SIGN_INS,
                    AGENT_SIGN_IN_START,
                    AGENT_SIGN_IN_WAIT,
                    ECOSYSTEMS,
                    INSTALLABLE);

    private AgentRequests() {}
}
