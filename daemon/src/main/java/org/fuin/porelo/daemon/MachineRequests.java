package org.fuin.porelo.daemon;

import java.util.List;
import org.fuin.porelo.app.CheckoutRequest;
import org.fuin.porelo.app.FolderRequest;
import org.fuin.porelo.app.TightenRequest;
import org.fuin.porelo.daemon.TypedMethods.RequestType;

/** The requests of the contract part 50-machine, each with its record and reading. */
final class MachineRequests {

    static final RequestType<NoRequest> DOCTOR = NoRequest.type("Doctor");
    static final RequestType<NoRequest> NODE = NoRequest.type("Node");
    static final RequestType<NoRequest> PROCESS = NoRequest.type("Process");
    static final RequestType<TightenRequest> TIGHTEN =
            new RequestType<>("Tighten", TightenRequest.class, TightenRequest::from);
    static final RequestType<NoRequest> LIMITS = NoRequest.type("Limits");
    static final RequestType<NoRequest> ACCOUNT_SETTINGS = NoRequest.type("AccountSettings");
    static final RequestType<NoRequest> MCP_METHODS = NoRequest.type("McpMethods");
    static final RequestType<NoRequest> INSTALLATION = NoRequest.type("Installation");
    static final RequestType<FolderRequest> FOLDER =
            new RequestType<>("Folder", FolderRequest.class, FolderRequest::from);
    static final RequestType<CheckoutRequest> CHECKOUT =
            new RequestType<>("Checkout", CheckoutRequest.class, CheckoutRequest::from);

    /** Every method of the part, in the contract's order. */
    static final List<RequestType<?>> ALL =
            List.of(
                    DOCTOR,
                    NODE,
                    PROCESS,
                    TIGHTEN,
                    LIMITS,
                    ACCOUNT_SETTINGS,
                    MCP_METHODS,
                    INSTALLATION,
                    FOLDER,
                    CHECKOUT);

    private MachineRequests() {}
}
