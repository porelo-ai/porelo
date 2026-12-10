package org.fuin.porelo.runtime.container;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.runtime.ImageLayers;
import org.fuin.porelo.runtime.ImageSettings;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What every {@link TaskImages} answers for the same machine: written against the interface alone,
 * so each implementation runs it over its own way of holding images.
 */
public abstract class TaskImagesContract {

    /**
     * One image on the machine.
     *
     * @param name Its name, as Porelo names it.
     * @param id Its id.
     * @param built When it was built, ISO-8601.
     * @param recipe The recipe its label holds, or {@code null} for none.
     * @param settings The settings its label holds, or {@code null} for none.
     */
    public record Image(
            String name,
            String id,
            String built,
            @Nullable String recipe,
            @Nullable ImageSettings settings) {}

    /**
     * One container on the machine and the image it was made from.
     *
     * @param name Its name.
     * @param image The image's name.
     * @param imageId The image's id when the container was made.
     */
    public record Running(String name, String image, String imageId) {}

    /**
     * Returns the images of a machine holding these images and containers.
     *
     * @param images The images.
     * @param containers The containers.
     * @return The images.
     */
    protected abstract TaskImages given(List<Image> images, List<Running> containers);

    private static final ImageSettings SETTINGS =
            new ImageSettings(
                    "fedora:43",
                    "project.yml",
                    List.of(new ImageSettings.Sourced("maven", "project.yml")),
                    List.of(),
                    List.of("git"),
                    "an-agent",
                    "1.2.3",
                    "online",
                    "project.yml");

    private static final Image TASK =
            new Image("porelo/uc", "a1b2c3", "2026-11-05T08:22:05Z", "recipe-1", SETTINGS);

    private static final Image OLD =
            new Image("porelo/old", "d4e5f6", "2025-01-01T00:00:00Z", null, null);

    private static final Image FOREIGN =
            new Image("docker.io/library/ubuntu", "0a0b0c", "2025-02-02T00:00:00Z", null, null);

    private static final Project PROJECT =
            Project.builder()
                    .name("uc")
                    .description("")
                    .securityClass(SecurityClass.GUARDED)
                    .baseImage("docker.io/library/ubuntu")
                    .imageSnippet(null)
                    .build();

    private TaskImages machine() {
        return given(
                List.of(TASK, OLD, FOREIGN),
                List.of(new Running("porelo-uc-shell-1", "porelo/uc", "a1b2c3")));
    }

    @Test
    void hasAnImageThatIsThereAndNotOneThatIsNot() {
        assertThat(machine().has("porelo/uc")).isTrue();
        assertThat(machine().has("porelo/gone")).isFalse();
    }

    @Test
    void givesAnImagesIdAndNoneForOneThatIsNotThere() {
        assertThat(machine().id("porelo/uc")).contains("a1b2c3");
        assertThat(machine().id("porelo/gone")).isEmpty();
    }

    @Test
    void givesTheImageAContainerWasMadeFromByNameAndId() {
        assertThat(machine().of("porelo-uc-shell-1"))
                .hasValueSatisfying(
                        image -> assertThat(image).containsExactly("porelo/uc", "a1b2c3"));
        assertThat(machine().of("porelo-uc-shell-9")).isEmpty();
    }

    @Test
    void saysWhenAnImageWasBuiltAndNothingForOneThatIsNotThere() {
        assertThat(machine().built("porelo/uc")).contains("2026-11-05T08:22:05Z");
        assertThat(machine().built("porelo/gone")).isEmpty();
    }

    @Test
    void listsTheImagesPoreloBuiltAndNoOther() {
        assertThat(machine().list()).containsExactlyInAnyOrder("porelo/uc", "porelo/old");
    }

    @Test
    void readsTheRecipeAnImageRecordedAndNoneWhereItRecordedNone() {
        assertThat(machine().recipe("porelo/uc")).contains("recipe-1");
        assertThat(machine().recipe("porelo/old")).isEmpty();
        assertThat(machine().recipe("porelo/gone")).isEmpty();
    }

    @Test
    void readsTheSettingsAnImageRecordedAndNoneWhereItRecordedNone() {
        assertThat(machine().settings("porelo/uc")).contains(SETTINGS);
        assertThat(machine().settings("porelo/old")).isEmpty();
        assertThat(machine().settings("porelo/gone")).isEmpty();
    }

    @Test
    void removesAnImageAndTakesOneThatIsNotThereForTheOutcomeAskedFor() {
        assertThat(machine().remove("porelo/uc")).isTrue();
        assertThat(machine().remove("porelo/gone")).isFalse();
    }

    @Test
    void buildsAProjectsImageUnderItsOwnName(@TempDir Path context) {
        final String image =
                machine().build(PROJECT, context, ImageLayers.none(), Rebuild.CACHED, line -> {});

        assertThat(image).isEqualTo(PROJECT.imageName());
    }

    @Test
    void aBuildOnTheCallersTerminalRunsThere(@TempDir Path context) {
        final java.util.List<java.util.List<String>> ran = new java.util.ArrayList<>();

        final int exit =
                machine()
                        .building(PROJECT, context, ImageLayers.none(), Rebuild.CACHED)
                        .run(
                                arguments -> {
                                    ran.add(arguments);
                                    return 7;
                                });

        assertThat(exit).as("the terminal's exit code is the build's").isEqualTo(7);
        assertThat(ran).hasSize(1);
        assertThat(ran.getFirst()).contains("build").contains(PROJECT.imageName());
    }
}
