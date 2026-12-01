package org.fuin.porelo.agent.api;

/** An agent of the module's own tests, found through ServiceLoader as a shipped agent would be. */
public final class NativeProbeAgent extends YamlAgent {

    /** Reads {@code /agent/native-probe.yaml}. */
    public NativeProbeAgent() {
        super("native-probe");
    }
}
