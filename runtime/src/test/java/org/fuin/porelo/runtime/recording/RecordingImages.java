package org.fuin.porelo.runtime.recording;

import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.runtime.ContainerException;
import org.fuin.porelo.runtime.ImageLayers;
import org.fuin.porelo.runtime.ImageSettings;
import org.fuin.porelo.runtime.container.ImageProgress;
import org.fuin.porelo.runtime.container.Rebuild;
import org.fuin.porelo.runtime.container.TaskImages;
import org.fuin.porelo.runtime.container.Terminal;
import org.jspecify.annotations.Nullable;

/**
 * TaskImages in memory: what a test asks is recorded in the runtime's state, and nothing runs.
 *
 * <p>It holds the images in {@link RecordingRuntime.State#images}, each named by its name or its
 * id. A build makes the project's image anew, with an id of its own, and writes no Containerfile; a
 * load makes the project's base image where it is not there yet. A removal takes every container
 * made from the image with it, as {@code podman rmi --force} does.
 */
public final class RecordingImages implements TaskImages {

    /** The label an image holds its recipe in. */
    public static final String RECIPE_LABEL = "org.fuin.porelo.recipe";

    /** The prefix of the images Porelo builds. */
    private static final String PORELO = "porelo/";

    private final RecordingRuntime.State state;

    RecordingImages(final RecordingRuntime.State state) {
        this.state = state;
    }

    @Override
    public String build(
            final Project project,
            final Path contextDirectory,
            final ImageLayers layers,
            final Rebuild rebuild,
            final Consumer<String> noted,
            final ImageProgress progress) {
        final String name = project.imageName();
        state.ask("build " + name);
        final Consumer<ImageProgress> building = state.building;
        if (building != null) {
            building.accept(progress);
        }
        state.made++;
        final RecordingRuntime.Image image =
                new RecordingRuntime.Image(name, String.format("%064x", state.made));
        image.built = Instant.now().truncatedTo(ChronoUnit.SECONDS).toString();
        state.images.put(name, image);
        return name;
    }

    /**
     * {@inheritDoc}
     *
     * <p>In memory there is no build to run on a terminal: the terminal hands the caller's runner
     * {@code build} and the image's name, and makes no image, whatever its exit code.
     */
    @Override
    public Terminal building(
            final Project project,
            final Path contextDirectory,
            final ImageLayers layers,
            final Rebuild rebuild) {
        final String name = project.imageName();
        state.ask("building " + name);
        return Terminal.of(List.of("build", name));
    }

    @Override
    public void load(final Project project, final ImageLayers layers) {
        final String base = project.baseImage();
        state.ask("load " + base);
        if (image(base) == null) {
            state.made++;
            state.images.put(
                    base, new RecordingRuntime.Image(base, String.format("%064x", state.made)));
        }
    }

    @Override
    public void load(final String image) {
        state.ask("load " + image);
        if (image(image) == null) {
            state.made++;
            state.images.put(
                    image, new RecordingRuntime.Image(image, String.format("%064x", state.made)));
        }
    }

    @Override
    public Optional<String> digest(final String image) {
        state.ask("digest " + image);
        return Optional.ofNullable(image(image)).map(held -> "sha256:" + held.id);
    }

    @Override
    public boolean has(final String image) {
        state.ask("has " + image);
        return image(image) != null;
    }

    @Override
    public Optional<String> id(final String image) {
        state.ask("id " + image);
        return Optional.ofNullable(image(image)).map(held -> held.id);
    }

    @Override
    public java.util.OptionalLong hostUser(final String id, final String user) {
        state.ask("hostUser " + id + " " + user);
        final Long number = state.hostUser;
        return number == null ? java.util.OptionalLong.empty() : java.util.OptionalLong.of(number);
    }

    @Override
    public Optional<String> built(final String image) {
        state.ask("built " + image);
        return Optional.ofNullable(image(image)).map(held -> held.built);
    }

    @Override
    public boolean remove(final String image) {
        state.ask("remove " + image);
        final RecordingRuntime.Image held = image(image);
        if (held == null) {
            return false;
        }
        state.tasks.values().removeIf(task -> madeFrom(task, held));
        state.logins.values().removeIf(task -> madeFrom(task, held));
        return state.images.remove(held.name) != null;
    }

    @Override
    public boolean removeUnused(final String image) {
        state.ask("removeUnused " + image);
        final RecordingRuntime.Image held = image(image);
        if (held == null || HeldTasks.all(state).stream().anyMatch(task -> madeFrom(task, held))) {
            return false;
        }
        return state.images.remove(held.name) != null;
    }

    /** Tells whether a container was made from an image, by the image's id or its name. */
    private static boolean madeFrom(
            final RecordingRuntime.Task task, final RecordingRuntime.Image image) {
        return image.id.equals(task.imageId) || image.name.equals(task.image);
    }

    @Override
    public Set<String> list() {
        state.ask("list");
        final Set<String> names = new LinkedHashSet<>();
        state.images.keySet().stream().filter(name -> name.startsWith(PORELO)).forEach(names::add);
        return names;
    }

    @Override
    public Map<String, Optional<String>> recipes() {
        final String refused = state.refusing.get("recipes");
        if (refused != null) {
            throw new ContainerException(refused);
        }
        final Map<String, Optional<String>> recipes = new LinkedHashMap<>();
        list().forEach(name -> recipes.put(name, recipe(name)));
        return recipes;
    }

    @Override
    public Optional<String> recipe(final String image) {
        state.ask("recipe " + image);
        return Optional.ofNullable(image(image)).map(held -> held.labels.get(RECIPE_LABEL));
    }

    @Override
    public Optional<ImageSettings> settings(final String image) {
        state.ask("settings " + image);
        return Optional.ofNullable(image(image))
                .map(held -> held.labels.get(ImageSettings.LABEL))
                .flatMap(ImageSettings::parse);
    }

    /** Returns the image a name or an id names, or {@code null} when there is none. */
    private RecordingRuntime.@Nullable Image image(final String image) {
        return RecordingContainers.image(state, image);
    }
}
