package org.fuin.porelo.runtime;

import java.nio.file.Path;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.runtime.container.Rebuild;
import org.fuin.porelo.runtime.container.TaskImages;

/** A task's images through podman, with its limits and factors. */
final class PodmanImages implements TaskImages {

    private final Podman podman;

    /**
     * Constructor with the settings of the runtime it acts for.
     *
     * @param settings The runtime's settings.
     */
    PodmanImages(final PodmanSettings settings) {
        this.podman = new Podman(settings);
    }

    @Override
    public String build(
            final Project project,
            final Path contextDirectory,
            final ImageLayers layers,
            final Rebuild rebuild,
            final Consumer<String> noted) {
        return podman.buildImage(project, contextDirectory, layers, rebuild, noted);
    }

    @Override
    public void load(final Project project, final ImageLayers layers) {
        podman.loadImages(project, layers);
    }

    @Override
    public boolean has(final String image) {
        return podman.hasImage(image);
    }

    @Override
    public Optional<String> id(final String image) {
        return podman.imageId(image);
    }

    @Override
    public Optional<String[]> of(final String container) {
        return podman.imageOf(container);
    }

    @Override
    public Optional<String> built(final String image) {
        return podman.imageBuilt(image);
    }

    @Override
    public boolean remove(final String image) {
        return podman.removeImage(image);
    }

    @Override
    public Set<String> list() {
        return podman.poreloImages();
    }

    @Override
    public Optional<String> recipe(final String image) {
        return podman.imageRecipe(image);
    }

    @Override
    public Optional<ImageSettings> settings(final String image) {
        return podman.imageSettings(image);
    }
}
