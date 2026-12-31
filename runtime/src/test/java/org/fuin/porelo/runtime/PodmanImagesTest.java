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
    protected TaskImages given(final List<Image> images) {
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
            machine.answering("rmi " + name, "");
        }
        listed.append("<none>\n");
        machine.failing("image exists", 1, "");
        machine.failing("{{.Id}}", 125, "Error: no such image");
        machine.failing("Created", 125, "Error: no such image");
        machine.failing("org.fuin.porelo.recipe", 125, "Error: no such image");
        machine.failing(ImageSettings.LABEL, 125, "Error: no such image");
        machine.failing("rmi", 1, "Error: image not known");
        machine.answering("images --format", listed.toString());
        return new Podman(machine).images().orElseThrow();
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

    // Harm: an account's data is removed while its images could not even be listed.
    @Test
    void imagesThatCannotBeListedOrReadAreNotNoImages() {
        runner.answering("org.fuin.porelo.recipe\"}} porelo/uc", "r1\n")
                .answering("org.fuin.porelo.recipe\"}} porelo/old", "<no value>\n")
                .answering("images", "localhost/porelo/uc\nlocalhost/porelo/old\n");
        assertThat(podman.recipes())
                .isEqualTo(
                        java.util.Map.of(
                                "porelo/uc",
                                java.util.Optional.of("r1"),
                                "porelo/old",
                                java.util.Optional.empty()));

        final FakeCommandRunner unread = new FakeCommandRunner();
        unread.failing("org.fuin.porelo.recipe", 125, "cannot read storage")
                .answering("images", "localhost/porelo/uc\n");
        assertThatThrownBy(() -> new PodmanImages(unread).recipes())
                .hasMessageContaining("cannot read storage");

        final FakeCommandRunner unlisted = new FakeCommandRunner();
        unlisted.failing("images", 125, "cannot open storage");
        assertThatThrownBy(() -> new PodmanImages(unlisted).recipes())
                .hasMessageContaining("cannot open storage");
    }

    // Harm: a person's directory is opened to an account of this host that is not the task's.
    @Test
    void anImagesUserIsMappedToThisHostAsPodmanMapsIt() {
        runner.answering("--entrypoint=id c0ffee -u agent", "1001\n")
                .answering(
                        "IDMappings",
                        "{\"gidmap\":[],\"uidmap\":["
                                + "{\"container_id\":0,\"host_id\":1000,\"size\":1},"
                                + "{\"container_id\":1,\"host_id\":100000,\"size\":65536}]}\n");

        assertThat(podman.hostUser("c0ffee", "agent")).as("in the second range").hasValue(101000);
    }

    @Test
    void aUserPodmanDoesNotMapOrTheImageLacksHasNoNumber() {
        runner.answering("--entrypoint=id c0ffee -u agent", "70000\n")
                .failing("--entrypoint=id c0ffee -u gone", 1, "id: 'gone': no such user")
                .answering(
                        "IDMappings",
                        "{\"uidmap\":[{\"container_id\":0,\"host_id\":1000,\"size\":1}]}\n");

        assertThat(podman.hostUser("c0ffee", "agent")).as("outside every range").isEmpty();
        assertThat(podman.hostUser("c0ffee", "gone")).as("no such user").isEmpty();
    }

    // Harm: a container of the person's goes with an image of Porelo's.
    @Test
    void anImageAContainerUsesIsRemovedOnlyByForce() {
        // As podman answers: forced, it takes the container too.
        runner.answering("rmi --force porelo/uc", "")
                .answering("rmi -f porelo/uc", "")
                .failing("rmi porelo/uc", 2, "image is in use by a container");

        assertThat(podman.removeUnused("porelo/uc")).isFalse();
        assertThat(podman.remove("porelo/uc")).isTrue();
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

    /** An architecture this machine does not have, whichever it has. */
    private static final String OTHER =
            "arm64".equals(PodmanImages.podmanName(System.getProperty("os.arch")))
                    ? "amd64"
                    : "arm64";

    // Harm of the ones below: an agent and tools fetched for the wrong processor, built in on an
    // image that fails at a step that names no reason, or passes and fails in the task.
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"amd64, aarch64, arm64", "arm64, amd64, amd64"})
    void anImageMadeForAnotherProcessorIsRefusedNamingBoth(
            final String told, final String java, final String machine) {
        runner.answering("{{.Architecture}} ubuntu:24.04", told + "\n");

        assertThatThrownBy(
                        () -> podman.checkProcessor("ubuntu:24.04", PodmanImages.podmanName(java)))
                .isInstanceOf(MadeForAnotherProcessor.class)
                .hasMessage(
                        "the image ubuntu:24.04 is made for "
                                + told
                                + ", and this machine is "
                                + machine);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "amd64, amd64",
        "x86_64, amd64",
        "aarch64, arm64",
        "riscv64, riscv64"
    })
    void anImageMadeForThisMachineIsTaken(final String java, final String told) {
        runner.answering("{{.Architecture}} ubuntu:24.04", told + "\n");

        podman.checkProcessor("ubuntu:24.04", PodmanImages.podmanName(java));

        assertThat(runner.lines())
                .containsExactly("podman image inspect --format {{.Architecture}} ubuntu:24.04");
    }

    @Test
    void anImageWhoseProcessorPodmanDoesNotSayIsRefused() {
        runner.answering("{{.Architecture}}", "\n");
        assertThatThrownBy(() -> podman.checkProcessor("ubuntu:24.04", "amd64"))
                .isInstanceOf(MadeForAnotherProcessor.class)
                .hasMessageContaining("ubuntu:24.04")
                .hasMessageContaining("amd64");

        runner.failing("{{.Architecture}}", 125, "Error: marker\n");
        assertThatThrownBy(() -> podman.checkProcessor("ubuntu:24.04", "amd64"))
                .isInstanceOf(MadeForAnotherProcessor.class)
                .hasMessageContaining("ubuntu:24.04")
                .hasMessageContaining("Error: marker");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void aBaseImageMadeForAnotherProcessorEndsTheBuildBeforeItBegins(
            final boolean there, @TempDir Path context) {
        if (!there) {
            runner.failing("image exists", 1, "");
        }
        runner.answering("{{.Architecture}} ubuntu:24.04", OTHER + "\n");

        assertThatThrownBy(() -> podman.buildImage(PROJECT, context))
                .isInstanceOf(MadeForAnotherProcessor.class);
        assertThat(runner.lines()).noneMatch(line -> line.contains("--tag"));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(
            strings = {
                "COPY --from=%s /tool /usr/bin/tool",
                "copy --chmod=755 --from=%s /tool /usr/bin/tool",
                "COPY \\\n    # a comment\n    --from=%s \\\n    /tool /usr/bin/tool"
            })
    void anImageAProjectsLineCopiesFromIsHeldToTheSame(final String line, @TempDir Path context) {
        runner.answering("{{.Architecture}} " + COPIED, OTHER + "\n");
        final ImageLayers layers =
                ImageLayers.none().forProject(List.of(line.formatted(COPIED).split("\n")));

        assertThatThrownBy(() -> podman.buildImage(PROJECT, context, layers))
                .isInstanceOf(MadeForAnotherProcessor.class)
                .hasMessageContaining(COPIED);
        assertThat(runner.lines()).noneMatch(each -> each.contains("--tag"));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(
            strings = {
                "COPY --from=builder /tool /usr/bin/tool",
                "RUN echo \\\n    COPY --from=%s /tool /tool",
                "RUN cat <<EOF > /tmp/recipe\nCOPY --from=%s /tool /tool\nEOF",
                "RUN cat <<-'EOF' > /tmp/recipe \\\n    && true\nCOPY --from=%s /tool /tool\n    EOF"
            })
    void aBuildStageAndTextALineOnlyPrintsAreNoImages(final String lines, @TempDir Path context) {
        // Harm: a start waits for, or is refused for, an image its build never reads.
        final List<String> named = List.of(lines.replace("%s", COPIED).split("\n"));

        podman.buildImage(PROJECT, context, ImageLayers.none().forProject(named));
        podman.buildImage(PROJECT, context, new ImageLayers(named, List.of()));

        assertThat(runner.lines()).noneMatch(line -> line.contains(COPIED));
        assertThat(runner.lines())
                .filteredOn(line -> line.contains("{{.Architecture}}"))
                .containsOnly("podman image inspect --format {{.Architecture}} ubuntu:24.04");
    }

    @Test
    void anImageCopiedFromAfterTextALinePrintsIsHeldToTheSame(@TempDir Path context) {
        runner.answering("{{.Architecture}} " + COPIED, OTHER + "\n");
        final ImageLayers layers =
                ImageLayers.none()
                        .forProject(
                                List.of(
                                        "RUN cat <<EOF > /tmp/recipe",
                                        "text \\",
                                        "EOF",
                                        "COPY --from=" + COPIED + " /tool /tool"));

        assertThatThrownBy(() -> podman.buildImage(PROJECT, context, layers))
                .isInstanceOf(MadeForAnotherProcessor.class);
    }
}
