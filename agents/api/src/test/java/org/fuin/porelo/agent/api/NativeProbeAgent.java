package org.fuin.porelo.agent.api;

/** An agent of the module's own tests, found through ServiceLoader as a shipped agent would be. */
public final class NativeProbeAgent extends YamlAgent {

    /** Reads {@code /agent/native-probe.yaml}. */
    public NativeProbeAgent() {
        super("native-probe");
    }

    @Override
    public org.fuin.porelo.wire.adapter.AdapterDescription describe() {
        return org.fuin.porelo.wire.adapter.AdapterDescription.of(
                name(),
                java.util.List.of(),
                org.fuin.porelo.wire.adapter.AdapterDescription.Service.of(
                        AgentContracts.AGENT,
                        java.util.List.of("api-key"),
                        "definition",
                        "build-command"));
    }

    @Override
    public java.util.List<String> headlessCommand(RunRequest request) {
        return HeadlessCommandBuilder.build(definition(), request);
    }
}
