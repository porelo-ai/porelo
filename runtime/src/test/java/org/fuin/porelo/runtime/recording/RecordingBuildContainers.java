package org.fuin.porelo.runtime.recording;

import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.runtime.ContainerCarrier;
import org.fuin.porelo.runtime.container.BuildContainers;

/**
 * BuildContainers in memory: each task runs where the test says, and nothing is copied.
 *
 * @param place Where.
 */
record RecordingBuildContainers(Place place) implements BuildContainers {

    @Override
    public Place place(final String task) {
        return place;
    }

    @Override
    public ContainerCarrier carrier(final String image, final Path folder) {
        return new ContainerCarrier(folder, "ld-linux-x86-64.so.2");
    }

    @Override
    public String program() {
        return "recording";
    }

    @Override
    public List<String> gvisorOptions() {
        return List.of();
    }
}
