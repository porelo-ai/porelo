package org.fuin.porelo.runtime.container;

import java.nio.file.Path;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.runtime.ImageLayers;
import org.fuin.porelo.runtime.ImageSettings;

/** A task's images: built, loaded, asked about and removed, within their limits and factors. */
public interface TaskImages {

    /**
     * Builds a project's image.
     *
     * @param project The project.
     * @param contextDirectory The build's context.
     * @param layers The layers it is built from.
     * @param rebuild How much of a previous build is discarded.
     * @param noted Told each line worth showing while it builds.
     * @return The image's name.
     */
    String build(
            Project project,
            Path contextDirectory,
            ImageLayers layers,
            Rebuild rebuild,
            Consumer<String> noted);

    /**
     * Returns a build of a project's image to run on the caller's own terminal: what the build says
     * shows while it works, and it runs without the build's time limit, as the person watching it
     * can stop it. The images it starts from are loaded first, through {@link #load}.
     *
     * @param project The project.
     * @param contextDirectory The build's context.
     * @param layers The layers it is built from.
     * @param rebuild How much of a previous build is discarded.
     * @return The build, ready to run.
     */
    Terminal building(Project project, Path contextDirectory, ImageLayers layers, Rebuild rebuild);

    /**
     * Loads the images a project's build starts from that are not there yet.
     *
     * @param project The project.
     * @param layers The layers it is built from.
     */
    void load(Project project, ImageLayers layers);

    /**
     * Tells whether an image is there.
     *
     * @param image Image name.
     * @return {@code true} if it is.
     */
    boolean has(String image);

    /**
     * Returns an image's id.
     *
     * @param image Image name.
     * @return Its id, or empty.
     */
    Optional<String> id(String image);

    /**
     * Returns the image a container runs, by name and id.
     *
     * @param container Container name.
     * @return The name and the id, or empty.
     */
    Optional<String[]> of(String container);

    /**
     * Returns when an image was built.
     *
     * @param image Image name.
     * @return ISO-8601 time, or empty.
     */
    Optional<String> built(String image);

    /**
     * Removes an image; one that is not there is the outcome asked for.
     *
     * @param image Image name.
     * @return {@code true} if something was removed.
     */
    boolean remove(String image);

    /**
     * Lists the images Porelo built.
     *
     * @return Image names.
     */
    Set<String> list();

    /**
     * Returns the recipe an image was built from, as its label holds it.
     *
     * @param image Image name.
     * @return The recipe, or empty.
     */
    Optional<String> recipe(String image);

    /**
     * Returns the settings an image was built with.
     *
     * @param image Image name.
     * @return The settings, or empty.
     */
    Optional<ImageSettings> settings(String image);
}
