package org.fuin.porelo.runtime.recording;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.runtime.ContainerDescription;
import org.fuin.porelo.runtime.ImageLayers;
import org.fuin.porelo.runtime.ImageSettings;
import org.fuin.porelo.runtime.container.Rebuild;
import org.fuin.porelo.runtime.container.TaskImages;
import org.fuin.porelo.runtime.container.TaskImagesContract;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Runs the {@link TaskImages} contract against the runtime in memory, and pins that a build makes
 * the image a container is then made from, recording each call without any runtime's flags.
 */
class RecordingImagesTest extends TaskImagesContract {

    @Override
    protected TaskImages given(final List<Image> images, final List<Running> containers) {
        final RecordingRuntime runtime = new RecordingRuntime();
        final RecordingRuntime.State state = runtime.state();
        for (final Image image : images) {
            final RecordingRuntime.Image held =
                    new RecordingRuntime.Image(image.name(), image.id());
            held.built = image.built();
            final String recipe = image.recipe();
            if (recipe != null) {
                held.labels.put(RecordingImages.RECIPE_LABEL, recipe);
            }
            final ImageSettings settings = image.settings();
            if (settings != null) {
                held.labels.put(ImageSettings.LABEL, settings.json());
            }
            state.images.put(image.name(), held);
        }
        for (final Running container : containers) {
            final RecordingRuntime.Task task =
                    new RecordingRuntime.Task(container.name(), "c-" + container.name());
            task.image = container.image();
            task.imageId = container.imageId();
            state.tasks.put(container.name(), task);
        }
        return runtime.images();
    }

    private static final Project PROJECT =
            Project.builder()
                    .name("uc")
                    .description("")
                    .securityClass(SecurityClass.GUARDED)
                    .baseImage("docker.io/library/ubuntu")
                    .imageSnippet(null)
                    .build();

    @Test
    void aContainerIsMadeFromTheImageABuildMade(@TempDir Path context) {
        final RecordingRuntime runtime = new RecordingRuntime();

        final String image =
                runtime.images()
                        .build(PROJECT, context, ImageLayers.none(), Rebuild.CACHED, line -> {});
        runtime.containers().create(new ContainerDescription("porelo-uc-shell-1", image));

        assertThat(runtime.images().list()).containsExactly("porelo/uc");
        assertThat(runtime.images().of("porelo-uc-shell-1"))
                .hasValueSatisfying(
                        made ->
                                assertThat(made)
                                        .containsExactly(
                                                "porelo/uc",
                                                runtime.state().images.get("porelo/uc").id));
        assertThat(runtime.state().asked)
                .containsExactly(
                        "build porelo/uc",
                        "create porelo-uc-shell-1",
                        "list",
                        "of porelo-uc-shell-1");
    }

    @Test
    void aRebuildGivesTheImageANewId(@TempDir Path context) {
        final RecordingRuntime runtime = new RecordingRuntime();
        final TaskImages images = runtime.images();
        images.build(PROJECT, context, ImageLayers.none(), Rebuild.CACHED, line -> {});
        final String first = images.id("porelo/uc").orElseThrow();

        images.build(PROJECT, context, ImageLayers.none(), Rebuild.EVERYTHING, line -> {});

        assertThat(images.id("porelo/uc")).isPresent().get().isNotEqualTo(first);
    }

    @Test
    void loadsTheBaseImageABuildStartsFrom() {
        final RecordingRuntime runtime = new RecordingRuntime();

        runtime.images().load(PROJECT, ImageLayers.none());

        assertThat(runtime.images().has("docker.io/library/ubuntu")).isTrue();
        assertThat(runtime.images().list()).as("not one Porelo built").isEmpty();
        assertThat(runtime.state().asked).first().isEqualTo("load docker.io/library/ubuntu");
    }

    @Test
    void answersForAnImageByItsIdAsByItsName() {
        final RecordingRuntime runtime = new RecordingRuntime();
        final RecordingRuntime.Image held = new RecordingRuntime.Image("porelo/uc", "a1b2c3");
        held.built = "2026-11-05T08:22:05Z";
        runtime.state().images.put("porelo/uc", held);

        assertThat(runtime.images().built("a1b2c3")).contains("2026-11-05T08:22:05Z");
    }

    @Test
    void removingAnImageRemovesTheContainersMadeFromItAsPodmanRmiForceDoes() {
        final RecordingRuntime runtime = new RecordingRuntime();
        final RecordingRuntime.State state = runtime.state();
        state.images.put("porelo/uc", new RecordingRuntime.Image("porelo/uc", "1111"));
        state.images.put("porelo/other", new RecordingRuntime.Image("porelo/other", "2222"));
        final RecordingRuntime.Task byBoth = new RecordingRuntime.Task("porelo-uc-shell-1", "c1");
        byBoth.image = "porelo/uc";
        byBoth.imageId = "1111";
        final RecordingRuntime.Task byName = new RecordingRuntime.Task("porelo-uc-shell-2", "c2");
        byName.image = "porelo/uc";
        final RecordingRuntime.Task other = new RecordingRuntime.Task("porelo-other-shell-1", "c3");
        other.image = "porelo/other";
        other.imageId = "2222";
        final RecordingRuntime.Task login =
                new RecordingRuntime.Task("porelo-login-1700000000000", "c4");
        login.imageId = "1111";
        for (final RecordingRuntime.Task task : List.of(byBoth, byName, other)) {
            state.tasks.put(task.name, task);
        }
        state.logins.put(login.name, login);

        assertThat(runtime.images().remove("porelo/uc")).isTrue();

        assertThat(state.images).containsOnlyKeys("porelo/other");
        assertThat(state.tasks)
                .as("the tasks made from it went with it")
                .containsOnlyKeys("porelo-other-shell-1");
        assertThat(state.logins).as("a login container made from it too").isEmpty();
    }
}
