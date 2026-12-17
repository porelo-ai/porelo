package org.fuin.porelo.ecosystem.api;

import java.util.List;
import org.fuin.porelo.wire.adapter.ServiceContract;
import org.fuin.porelo.wire.adapter.ServiceContract.Declaration;
import org.fuin.porelo.wire.adapter.ServiceContract.Function;
import org.fuin.porelo.wire.adapter.ServiceContract.Signature;

/** The build-tool service's functions and their methods, as data. */
public final class EcosystemContracts {

    /** The build-tool service, using the Ecosystem contract at version 4. */
    public static final ServiceContract BUILD_TOOL =
            new ServiceContract(
                            "build-tool",
                            "Ecosystem",
                            4,
                            List.of(
                                    Function.mandatory("detect", "Detect"),
                                    Function.mandatory("configure", "Configure"),
                                    Function.optional("resolve", "Resolve"),
                                    Function.optional("offered-credentials", "OfferedCredentials"),
                                    Function.optional("offered-secret", "OfferedSecret")))
                    .withSignatures(
                            Signature.of(
                                    "Detect",
                                    "directory: string, home: string",
                                    "findings: []Finding, unplaced: []Unplaced"),
                            Signature.of(
                                    "Resolve",
                                    "directory: string, home: string, findings: []Finding",
                                    "findings: []Finding"),
                            Signature.of(
                                    "Configure",
                                    "repositories: []Repository, extension: ?object",
                                    "files: []File"),
                            Signature.of(
                                    "OfferedCredentials",
                                    "directory: string, home: string",
                                    "offers: []Offer, notOffered: []NotOffered"),
                            Signature.of(
                                    "OfferedSecret",
                                    "directory: string, home: string, id: string",
                                    "value: string"))
                    .withDeclarations(
                            Declaration.type(
                                    "Finding",
                                    "part: (TOOLS, RULES), key: string, value: string, file: string, line: int, origin: (YOURS, CHECKOUT, MACHINE), unknown: bool, note: string"),
                            Declaration.type("Unplaced", "file: string, line: int, note: string"),
                            Declaration.type("Repository", "name: string, url: string"),
                            Declaration.type(
                                    "File", "path: string, content: string, ownerOnly: bool"),
                            Declaration.type(
                                    "Offer",
                                    "id: string, address: string, addressFrom: (YOURS, MACHINE, CHECKOUT), kind: (basic, header), login: string, header: string, file: string, line: int, origin: (YOURS, MACHINE), typed: bool"),
                            Declaration.type(
                                    "NotOffered",
                                    "id: string, reason: string, file: string, line: int, origin: (YOURS, MACHINE)"),
                            Declaration.error("NotRecognized", ""),
                            Declaration.error("Unreadable", "detail: string"),
                            Declaration.error("NotSupported", "function: string"),
                            Declaration.error("OfferGone", "id: string"));

    /** The services a build-tool executable may describe. */
    public static final List<ServiceContract> KNOWN = List.of(BUILD_TOOL);

    private EcosystemContracts() {
        throw new UnsupportedOperationException("Constants");
    }
}
