package org.fuin.porelo.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.runtime.container.TaskImages;
import org.fuin.porelo.runtime.container.TaskImagesContract;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Runs the {@link TaskImages} contract against podman, over a fake command runner, and pins how
 * podman builds, loads and reads an image.
 */
class PodmanImagesTest extends TaskImagesContract {

    @Override
    protected TaskImages given(final List<Image> images, final List<Running> containers) {
        final FakeCommandRunner machine = new FakeCommandRunner();
        final StringBuilder listed = new StringBuilder();
        // Matched by the first entry the command line contains, so each image's own answers go
        // before the failures that answer for every image that is not there.
        for (final Image image : images) {
            final String name = image.name();
            listed.append(name.startsWith("porelo/") ? "localhost/" + name : name).append('\n');
            machine.answering("image exists " + name, "");
            machine.answering("{{.Id}} " + name, image.id() + "\n");
            machine.answering("2006-01-02T15:04:05Z07:00\"}} " + name, image.built() + "\n");
            machine.answering(
                    "org.fuin.porelo.recipe\"}} " + name,
                    (image.recipe() == null ? "<no value>" : image.recipe()) + "\n");
            final ImageSettings recorded = image.settings();
            machine.answering(
                    ImageSettings.LABEL + "\"}} " + name,
                    (recorded == null ? "<no value>" : recorded.json()) + "\n");
            machine.answering("rmi --force " + name, "");
        }
        for (final Running container : containers) {
            machine.answering(
                    "{{.ImageName}}\t{{.Image}} " + container.name(),
                    container.image() + "\t" + container.imageId() + "\n");
        }
        listed.append("<none>\n");
        machine.failing("image exists", 1, "");
        machine.failing("{{.Id}}", 125, "Error: no such image");
        machine.failing("Created", 125, "Error: no such image");
        machine.failing("org.fuin.porelo.recipe", 125, "Error: no such image");
        machine.failing(ImageSettings.LABEL, 125, "Error: no such image");
        machine.failing("rmi", 1, "Error: image not known");
        machine.failing("{{.ImageName}}", 125, "Error: no such container");
        machine.answering("images --format", listed.toString());
        return new Podman(machine).images();
    }

    private static final Project PROJECT =
            Project.builder()
                    .name("uc")
                    .description("Ultimate Container")
                    .securityClass(SecurityClass.GUARDED)
                    .baseImage("ubuntu:24.04")
                    .imageSnippet(null)
                    .build();

    private final FakeCommandRunner runner = new FakeCommandRunner();

    private final PodmanImages podman = new PodmanImages(runner);

    @Test
    void namesTheProjectImagesBuiltHereWithoutPodmansLocalPrefix() {
        runner.answering(
                "images",
                "localhost/porelo/uc\nlocalhost/porelo/porelo-login\ndocker.io/library/ubuntu\n<none>\n");

        assertThat(podman.list()).containsExactly("porelo/uc", "porelo/porelo-login");
    }

    @Test
    void readsTheSettingsAnImageRecordedByTheIdItIsAsked() {
        final ImageSettings recorded =
                new ImageSettings(
                        "fedora:43",
                        "project.yml",
                        List.of(new ImageSettings.Sourced("maven", "project.yml")),
                        List.of(new ImageSettings.Sourced("RUN dnf install maven", "project.yml")),
                        List.of("git"),
                        "an-agent",
                        "1.2.3",
                        "online",
                        "project.yml");
        runner.answering("org.fuin.porelo.settings\"}} sha256abc", recorded.json() + "\n");

        assertThat(podman.settings("sha256abc")).contains(recorded);
    }

    @Test
    void anImageWithoutTheLabelRecordedNothing() {
        // Both things podman answers for a label an image does not carry, and no image at all.
        runner.answering("org.fuin.porelo.settings", "<no value>\n");
        assertThat(podman.settings("old")).isEmpty();

        runner.answering("org.fuin.porelo.settings", "\n");
        assertThat(podman.settings("old")).isEmpty();

        runner.failing("org.fuin.porelo.settings", 125, "no such image");
        assertThat(podman.settings("gone")).isEmpty();
    }

    @Test
    void anImageSaysWhenItWasBuilt() {
        runner.answering("Created", "2026-11-05T08:22:05Z\n");
        assertThat(podman.built("sha256abc")).contains("2026-11-05T08:22:05Z");

        runner.failing("Created", 125, "no such image");
        assertThat(podman.built("gone")).isEmpty();
    }

    @Test
    void buildsTheImageFromAGeneratedContainerfile(@TempDir Path context) {

        final String image = podman.buildImage(PROJECT, context);

        assertThat(image).isEqualTo("porelo/uc");
        assertThat(context.resolve("Containerfile")).exists();
        assertThat(runner.only("build").describe()).contains("--tag porelo/uc").contains("--file");
    }

    @Test
    void boundsImageBuildsByDefault(@TempDir Path context) {
        podman.buildImage(PROJECT, context);
        assertThat(runner.only("build").arguments())
                .as("image builds must not exhaust a small host or size pools from a large one")
                .startsWith("podman", "build")
                .doesNotContain("taskset")
                .containsSequence("--build-arg", "OMP_NUM_THREADS=4")
                .containsSequence("--memory", "8g")
                .containsSequence("--cpu-period", "100000", "--cpu-quota", "400000");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "2.5, 250000, 2",
        "0.5, 50000, 1",
        "999999, 99999900000, 999999"
    })
    void usesTheProjectsQuotaAndRoundsTheBuildThreadHintDown(
            String cpus, String quota, int threads, @TempDir Path context) {
        final Project project =
                Project.builder()
                        .name("bounded")
                        .description("Bounded")
                        .securityClass(SecurityClass.GUARDED)
                        .baseImage("ubuntu:24.04")
                        .imageSnippet(null)
                        .limits(
                                new org.fuin.porelo.core.project.Limits(
                                        "2g",
                                        cpus,
                                        512,
                                        org.fuin.porelo.core.project.Limits.DEFAULT_HAND_IN))
                        .build();
        assertThat(
                        podman.buildArguments(
                                project,
                                context,
                                ImageLayers.none(),
                                org.fuin.porelo.runtime.container.Rebuild.CACHED))
                .as("the quota and build thread hint must come from the same CPU limit")
                .startsWith("podman", "build")
                .doesNotContain("taskset")
                .containsSequence("--build-arg", "OMP_NUM_THREADS=" + threads)
                .containsSequence("--memory", "2g")
                .containsSequence("--cpu-period", "100000", "--cpu-quota", quota);
    }

    @Test
    void leavesBuildsUnboundedWhenTheProjectOptsOutOfCpuLimits(@TempDir Path context) {
        final Project project =
                Project.builder()
                        .name("unbounded")
                        .description("Unbounded")
                        .securityClass(SecurityClass.GUARDED)
                        .baseImage("ubuntu:24.04")
                        .imageSnippet(null)
                        .limits(
                                new org.fuin.porelo.core.project.Limits(
                                        "2g",
                                        null,
                                        512,
                                        org.fuin.porelo.core.project.Limits.DEFAULT_HAND_IN))
                        .build();
        assertThat(
                        podman.buildArguments(
                                project,
                                context,
                                ImageLayers.none(),
                                org.fuin.porelo.runtime.container.Rebuild.CACHED))
                .as("a CPU opt-out removes the build thread hint and build resource flags")
                .startsWith("podman", "build")
                .doesNotContain(
                        "taskset", "--build-arg", "--cpu-period", "--cpu-quota", "--memory");
    }

    @Test
    void writesTheContainerfileBeforeBuilding(@TempDir Path context) throws Exception {

        podman.buildImage(PROJECT, context);

        assertThat(Files.readString(context.resolve("Containerfile")))
                .contains("FROM ubuntu:24.04");
    }

    @Test
    void reportsAFailedBuildWithPodmansOwnMessage(@TempDir Path context) {

        runner.failing("build", 125, "Error: short-name resolution enforced but cannot prompt");

        assertThatThrownBy(() -> podman.buildImage(PROJECT, context))
                .isInstanceOf(CommandException.class)
                .hasMessageContaining("short-name resolution");
    }

    private static final String COPIED =
            "registry.test/tool@sha256:" + "0123456789abcdef".repeat(4);

    private static ImageLayers copying() {
        return new ImageLayers(
                java.util.List.of("COPY --from=" + COPIED + " /tool /usr/bin/tool"),
                java.util.List.of());
    }

    @Test
    void anImageThatIsNotThereIsLoadedWithinALimitBeforeTheBuild(@TempDir Path context) {

        runner.failing("image exists", 1, "");

        podman.buildImage(PROJECT, context, copying());

        final java.util.List<Command> builds =
                runner.invocations().stream()
                        .filter(command -> command.arguments().contains("build"))
                        .toList();
        assertThat(builds).as("the base, the copied image, the task image").hasSize(3);
        assertThat(builds.get(0).input()).isEqualTo("FROM ubuntu:24.04\n");
        assertThat(builds.get(1).input()).isEqualTo("FROM " + COPIED + "\n");
        assertThat(builds.subList(0, 2))
                .as("each ends within its own limit")
                .allSatisfy(
                        load -> {
                            assertThat(load.timeout()).isEqualTo(java.time.Duration.ofMinutes(10));
                            assertThat(load.limitInstead()).isTrue();
                        });
        assertThat(builds.get(2).describe()).contains("--tag porelo/uc");
    }

    @Test
    void anImageThatIsThereIsNotLoaded(@TempDir Path context) {

        podman.buildImage(PROJECT, context, copying());

        assertThat(runner.lines().stream().filter(line -> line.startsWith("podman build")))
                .as("the task image alone")
                .hasSize(1);
    }

    @Test
    void aRegistryThatStallsEndsTheBuildNamingTheImageAndTheTime(@TempDir Path context) {

        runner.failing("image exists", 1, "").timingOut("build");

        assertThatThrownBy(() -> podman.buildImage(PROJECT, context, copying()))
                .isInstanceOf(ContainerException.class)
                .hasMessageContaining("ubuntu:24.04")
                .hasMessageContaining("registry")
                .hasMessageContaining("10 minutes")
                .hasMessageContaining("registries.conf");
        assertThat(runner.lines()).noneMatch(line -> line.contains("--tag"));
    }

    @Test
    void aRegistryThatRefusesIsQuotedWithoutControlsOrSecrets(@TempDir Path context) {

        runner.failing("image exists", 1, "")
                .failing(
                        "build",
                        125,
                        "Trying to pull ubuntu:24.04...\nError: \u001b[31mpinging"
                                + " https://me:secret@registry.test/v2/?token=secret: 503\n");

        assertThatThrownBy(() -> podman.buildImage(PROJECT, context))
                .isInstanceOf(ContainerException.class)
                .hasMessageContaining("ubuntu:24.04")
                .hasMessageContaining("registry.test/v2/")
                .hasMessageContaining("503")
                .hasMessageNotContaining("secret")
                .hasMessageNotContaining("\u001b");
    }

    @Test
    void aBuildThatPassedSaysWhichMirrorItLeft(@TempDir Path context) {

        // The runner collects the output, so a person saw nothing of it unless the build failed.
        runner.answering(
                "build",
                "STEP 4/20: RUN\n",
                "+ echo 'porelo: x'\n"
                        + "porelo: a.test stalled in apt-get update after 180 s; trying the next"
                        + " mirror, http://me:secret@b.test/ubuntu/\n");
        final java.util.List<String> noted = new java.util.ArrayList<>();

        podman.build(
                PROJECT,
                context,
                ImageLayers.none(),
                org.fuin.porelo.runtime.container.Rebuild.CACHED,
                noted::add);

        assertThat(noted)
                .containsExactly(
                        "porelo: a.test stalled in apt-get update after 180 s; trying the next"
                                + " mirror, http://b.test/ubuntu/");
    }
}
