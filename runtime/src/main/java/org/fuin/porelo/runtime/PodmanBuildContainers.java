package org.fuin.porelo.runtime;

import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.runtime.container.BuildContainers;
import org.jspecify.annotations.Nullable;

/** What podman tells and gives for the containers a task's builds start. */
final class PodmanBuildContainers implements BuildContainers {

    private final PodmanSettings settings;

    PodmanBuildContainers(final PodmanSettings settings) {
        this.settings = settings;
    }

    @Override
    public Place place(final String task) {
        final CommandResult image =
                settings.runner()
                        .run(
                                settings.podman(
                                        "container", "inspect", "--format", "{{.Image}}", task));
        final String id = image.trimmedOutput();
        if (!image.successful() || !id.matches("[0-9a-f]{64}")) {
            throw new ContainerException("podman names no image of the task's container " + task);
        }
        final GvisorContainer.Seen seen = GvisorContainer.seen(settings, task);
        final @Nullable String slice =
                seen.gvisor()
                        ? seen.recorded().slice()
                        : SharedSlice.of(seen).map(SharedSlice::name).orElse(null);
        return new Place(id, slice, seen.gvisor());
    }

    @Override
    public ContainerCarrier carrier(final String image, final Path folder) {
        return ContainerCarrier.of(settings, image, folder);
    }

    @Override
    public String program() {
        return settings.executable();
    }

    @Override
    public List<String> gvisorOptions() {
        return GvisorContainer.OPTIONS;
    }
}
