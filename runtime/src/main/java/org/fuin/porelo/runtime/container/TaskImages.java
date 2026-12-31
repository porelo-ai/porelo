package org.fuin.porelo.runtime.container;

import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.runtime.ImageLayers;
import org.fuin.porelo.runtime.ImageSettings;

/**
 * A task's images: built, loaded, asked about and removed, within their limits and factors. A
 * runtime may lack the role; which image a container was made from is told by {@link
 * TaskContainers#imageOf}.
 */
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
    default String build(
            Project project,
            Path contextDirectory,
            ImageLayers layers,
            Rebuild rebuild,
            Consumer<String> noted) {
        return build(project, contextDirectory, layers, rebuild, noted, new ImageProgress() {});
    }

    /**
     * Builds a project's image and tells which part of it is being built.
     *
     * @param project The project.
     * @param contextDirectory The build's context.
     * @param layers The layers it is built from.
     * @param rebuild How much of a previous build is discarded.
     * @param noted Told each line worth showing while it builds.
     * @param progress Told each part as it begins and ends, where the runtime can tell.
     * @return The image's name.
     */
    String build(
            Project project,
            Path contextDirectory,
            ImageLayers layers,
            Rebuild rebuild,
            Consumer<String> noted,
            ImageProgress progress);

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
     * Loads the images a project's build starts from that are not there yet, and refuses one the
     * project names that is made for another processor than this machine's.
     *
     * @param project The project.
     * @param layers The layers it is built from.
     * @throws org.fuin.porelo.runtime.MadeForAnotherProcessor If one is.
     */
    void load(Project project, ImageLayers layers);

    /**
     * Loads one image that is not on this machine, within a limit of its own.
     *
     * @param image The image's full name.
     * @throws org.fuin.porelo.runtime.ContainerException When it cannot be loaded, naming it.
     */
    void load(String image);

    /**
     * Returns the digest an image on this machine has at its registry.
     *
     * @param image The image's full name.
     * @return The digest, or empty when there is no such image or it has none.
     */
    Optional<String> digest(String image);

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
     * Returns every image Porelo built, as {@link #list} and {@link #recipe} say it, but fails
     * where the runtime does not answer: for a caller that removes what the images rest on.
     *
     * @return Each image's name with the recipe it records, or empty when it records none.
     * @throws RuntimeException When the images cannot be listed or one cannot be read.
     */
    Map<String, Optional<String>> recipes();

    /**
     * Removes an image no container was made from; {@link #remove} takes such containers with it.
     *
     * @param image Image name.
     * @return {@code true} if it was removed; {@code false} leaves it and its containers as they
     *     were.
     */
    boolean removeUnused(String image);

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

    /**
     * Returns the number an account of an image has on this host, where a container of the image
     * runs as this account's ordinary containers do.
     *
     * @param id The image's id, so no other image can come to stand under the name meanwhile.
     * @param user The account's name in the image.
     * @return The number, or empty when the image has no such account, or the runtime does not say.
     */
    default java.util.OptionalLong hostUser(final String id, final String user) {
        return java.util.OptionalLong.empty();
    }
}
