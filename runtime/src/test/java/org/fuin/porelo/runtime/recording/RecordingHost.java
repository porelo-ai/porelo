package org.fuin.porelo.runtime.recording;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.fuin.porelo.runtime.StalePause;
import org.fuin.porelo.runtime.container.RuntimeHost;

/** The machine a recording runtime runs on, as a test sets it in the state. */
final class RecordingHost implements RuntimeHost {

    private final RecordingRuntime.State state;

    RecordingHost(final RecordingRuntime.State state) {
        this.state = state;
    }

    @Override
    public void startNamespace() {
        state.ask("startNamespace");
    }

    @Override
    public Optional<StalePause> stalePause() {
        state.ask("stalePause");
        return Optional.empty();
    }

    @Override
    public Optional<String> hostAddress(final String image) {
        state.ask("hostAddress " + image);
        return Optional.ofNullable(state.hostAddress);
    }

    @Override
    public Optional<String> rootlessNetwork() {
        state.ask("rootlessNetwork");
        return Optional.ofNullable(state.rootlessNetwork);
    }

    @Override
    public Optional<Path> layers() {
        state.ask("layers");
        return Optional.ofNullable(state.layers);
    }

    @Override
    public Optional<Path> running() {
        state.ask("running");
        return Optional.ofNullable(state.layers).map(layers -> layers.resolveSibling("running"));
    }

    @Override
    public List<String> commandLine(final List<String> arguments) {
        final List<String> line = new ArrayList<>();
        line.add("recording");
        line.addAll(arguments);
        return List.copyOf(line);
    }
}
