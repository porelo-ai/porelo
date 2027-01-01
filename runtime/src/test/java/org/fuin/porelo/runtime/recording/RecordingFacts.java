package org.fuin.porelo.runtime.recording;

import java.util.Optional;
import java.util.Set;
import org.fuin.porelo.core.project.TaskRuntime;
import org.fuin.porelo.runtime.container.Guarantee;
import org.fuin.porelo.runtime.container.RuntimeFacts;

/**
 * RuntimeFacts in memory: it names itself {@code recording}, keeps every promise for a task unless
 * a test takes one away, and says the version and the reason it is unsupported that the state
 * holds.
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
    public Set<Guarantee> guarantees() {
        state.ask("guarantees");
        return Set.copyOf(state.guarantees);
    }

    @Override
    public boolean selinuxLabels() {
        state.ask("selinuxLabels");
        return state.selinuxLabels;
    }

    @Override
    public boolean sharesFolders(final TaskRuntime runtime) {
        return state.sharesFolders;
    }

    @Override
    public Optional<String> unsupported() {
        state.ask("unsupported");
        return Optional.ofNullable(state.unsupported);
    }
}
