package org.fuin.porelo.app;

import java.util.List;
import org.fuin.porelo.agent.api.*;
import org.fuin.porelo.wire.adapter.AdapterDescription;

/** An explicit implementation of the common test agent's behavior. */
public abstract class TestAgent implements Agent {
    public static TestAgent of(AgentDefinition definition) {
        return new TestAgent() {
            @Override
            public AgentDefinition definition() {
                return definition;
            }
        };
    }

    @Override
    public AdapterDescription describe() {
        String name;
        try {
            name = definition().name();
        } catch (UnsupportedOperationException ex) {
            name = "test";
        }
        return AdapterDescription.of(
                name,
                List.of(),
                AdapterDescription.Service.of(
                        AgentContracts.AGENT,
                        List.of("api-key", "oauth", "access-token"),
                        "definition",
                        "build-command",
                        "extract-credential",
                        "find",
                        "container-setup",
                        "format-log",
                        "ended",
                        "tool-events",
                        "image-layer",
                        "headless"));
    }

    @Override
    public List<String> headlessCommand(RunRequest request) {
        return HeadlessCommandBuilder.build(definition(), request);
    }

    @Override
    public CredentialExtractor credentialExtractor() {
        return CredentialExtractor.none();
    }

    @Override
    public Finder finder() {
        return Finder.cannotSay();
    }

    @Override
    public ContainerSetup containerSetup() {
        return ContainerSetup.none();
    }

    @Override
    public LogFormatter logFormatter() {
        return LogFormatter.plain();
    }

    @Override
    public @org.jspecify.annotations.Nullable AgentEnd ended(String line) {
        return null;
    }

    @Override
    public List<ToolEvent> toolEvents(String line) {
        return List.of();
    }

    @Override
    public ImageLayer imageLayer() {
        return definition().imageLayer();
    }

    @Override
    public HeadlessFlags headless() {
        return definition().headless();
    }
}
