package org.fuin.porelo.agent.api;

import java.util.List;
import org.fuin.porelo.wire.adapter.ServiceContract;
import org.fuin.porelo.wire.adapter.ServiceContract.Declaration;
import org.fuin.porelo.wire.adapter.ServiceContract.Function;
import org.fuin.porelo.wire.adapter.ServiceContract.Signature;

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
                                    Function.optional("read-usage", "ReadUsage")))
                    .withSignatures(
                            Signature.of("Definition", "", "definition: object"),
                            Signature.of(
                                    "ExtractCredential",
                                    "configDirectory: string, provider: ?string",
                                    "found: bool, type: ?string, secret: ?string, attributes: ?[string]string, provider: ?string"),
                            Signature.of("Find", "configDirectory: string", "findings: []object"),
                            Signature.of(
                                    "ContainerSetup",
                                    "token: string, credentialType: string, workspace: string, endpoint: ?string, provider: ?string, subagents: ?int",
                                    "files: []ContainerFile"),
                            Signature.of(
                                    "BuildCommand",
                                    "prompt: string, model: ?string, maxTurns: ?int, resumeSession: ?string, verbose: ?bool, machineReadable: ?bool, subagents: ?int",
                                    "command: []string"),
                            Signature.of("Format", "lines: []string", "lines: []?string"),
                            Signature.of("FormatLog", "source: string", "line: ?string"),
                            Signature.of("Ended", "line: string", "ended: ?object"),
                            Signature.of("ToolEvents", "lines: []string", "events: []object"),
                            Signature.of("ImageLayer", "", "asRoot: []string, asAgent: []string"),
                            Signature.of(
                                    "Headless",
                                    "",
                                    "promptFlag: string, modelFlag: ?string, maxTurnsFlag: ?string, verboseFlag: ?string, outputFormatFlags: []string"),
                            Signature.of(
                                    "ReadUsage",
                                    "target: string, request: string, stream: bool, events: []string, status: int, headers: [string]string",
                                    "usage: ?Usage"))
                    .withDeclarations(
                            Declaration.type(
                                    "ContainerFile",
                                    "path: string, content: string, ownerOnly: bool"),
                            Declaration.type(
                                    "Usage",
                                    "format: string, modelAsked: ?string, modelAnswered: ?string, input: ?int, cacheRead: ?int, cacheWrite: ?int, output: ?int, reasoning: ?int, reported: []string, tools: [string]int, reportedCost: [string]string, finishReason: ?string, complete: bool, error: bool, limitReached: ?bool, limitResets: ?string"),
                            Declaration.error("NotSupported", "function: string"),
                            Declaration.error("Failed", "message: string"));

    /** The services an agent executable may describe. */
    public static final List<ServiceContract> KNOWN = List.of(AGENT);

    private AgentContracts() {
        throw new UnsupportedOperationException("Constants");
    }
}
