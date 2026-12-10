package org.fuin.porelo.runtime.recording;

import java.util.List;
import java.util.Optional;
import org.fuin.porelo.runtime.container.RuntimeFacts;

/**
 * RuntimeFacts in memory: it names itself {@code recording}, keeps no promise for a task unless a
 * test names one, and says the version and the reason it is unsupported that the state holds.
 */
public final class RecordingFacts implements RuntimeFacts {

    private final RecordingRuntime.State state;

    RecordingFacts(final RecordingRuntime.State state) {
        this.state = state;
    }

    @Override
    public String kind() {
        state.ask("kind");
        return "recording";
    }

    @Override
    public String version() {
        state.ask("version");
        return state.version;
    }

    @Override
    public List<String> guarantees() {
        state.ask("guarantees");
        return List.copyOf(state.guarantees);
    }

    @Override
    public Optional<String> unsupported() {
        state.ask("unsupported");
        return Optional.ofNullable(state.unsupported);
    }
}
