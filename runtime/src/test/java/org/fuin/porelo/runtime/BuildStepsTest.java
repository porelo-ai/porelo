package org.fuin.porelo.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.runtime.container.ImageCache;
import org.fuin.porelo.runtime.container.ImagePart;
import org.fuin.porelo.runtime.container.ImageProgress;
import org.fuin.porelo.runtime.container.Rebuild;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests which part of an image a build's lines are told as. Harm: time counted for the wrong part,
 * or a part called cached that was built, sends whoever looks for a slow start to the wrong place.
 */
class BuildStepsTest {

    /** As podman prints it for a step it did not run. */
    private static final String HIT = "--> Using cache " + "0123456789abcdef".repeat(4);

    private static final String DONE = "--> 0123456789ab";

    private static final List<ImagePart> PARTS =
            List.of(
                    ImagePart.BASE,
                    ImagePart.PACKAGES,
                    ImagePart.PACKAGES,
                    ImagePart.AGENT,
                    ImagePart.PROJECT,
                    ImagePart.AGENT,
                    ImagePart.END);

    private static final Project PROJECT =
            Project.builder()
                    .name("uc")
                    .description("")
                    .securityClass(SecurityClass.GUARDED)
                    .baseImage("ubuntu:24.04")
                    .imageSnippet(null)
                    .build();

    /** What a build told, one word group each. */
    private static final class Told implements ImageProgress {

        private final List<String> all = new ArrayList<>();

        private @Nullable ImagePart open;

        private @Nullable Throwable failure;

        @Override
        public void partBegan(final ImagePart part) {
            assertThat(open).as("one part is open at a time").isNull();
            open = part;
        }

        @Override
        public void partEnded(final @Nullable ImageCache cache, final @Nullable Throwable ending) {
            all.add(open + " " + cache + (ending == null ? "" : " broken"));
            open = null;
            failure = ending;
        }
    }

    private final Told told = new Told();

    private List<String> told(final String... lines) {
        final BuildSteps steps = new BuildSteps(PARTS, told);
        Stream.of(lines).filter(BuildSteps::tells).forEach(steps::line);
        steps.ended(null);
        return told.all;
    }

    @Test
    void eachPartIsToldWithWhatOfItCameFromTheCache() {
        assertThat(
                        told(
                                "STEP 1/7: FROM ubuntu",
                                "STEP 2/7: USER root",
                                HIT,
                                DONE,
                                "STEP 3/7: RUN packages",
                                HIT,
                                DONE,
                                "STEP 4/7: RUN agent",
                                HIT,
                                DONE,
                                "STEP 5/7: RUN project",
                                DONE,
                                "STEP 6/7: USER agent",
                                DONE,
                                "STEP 7/7: LABEL a=b",
                                "COMMIT porelo/uc",
                                DONE))
                .as("podman never says of the base image where it came from")
                .containsExactly(
                        "BASE null",
                        "PACKAGES ALL",
                        "AGENT ALL",
                        "PROJECT NONE",
                        "AGENT NONE",
                        "END NONE");
    }

    @Test
    void aPartOfWhichOnlyTheFirstStepWasCachedIsToldAsPartlyCached() {
        assertThat(
                        told(
                                "STEP 1/7: FROM ubuntu",
                                "STEP 2/7: USER root",
                                HIT,
                                "STEP 3/7: RUN packages",
                                DONE))
                .containsExactly("BASE null", "PACKAGES SOME");
    }

    @Test
    void anotherNumberOfStepsThanPoreloWroteIsAssignedToNoPart() {
        assertThat(told("STEP 1/6: FROM ubuntu", "STEP 2/6: USER root", HIT, "STEP 3/6: RUN x"))
                .containsExactly("OTHER SOME");
    }

    @Test
    void aBuildOfSeveralStagesIsAssignedToNoPart() {
        assertThat(
                        told(
                                "[1/2] STEP 1/7: FROM a",
                                "[1/2] STEP 2/7: RUN x",
                                HIT,
                                "[2/2] STEP 1/2: FROM b",
                                "[2/2] STEP 2/2: RUN y",
                                HIT))
                .containsExactly("OTHER ALL");
    }

    @Test
    void whatAStepPrintsIsNoStepOfTheBuild() {
        assertThat(
                        told(
                                "STEP 1/7: FROM ubuntu",
                                "STEP 2/7: USER root",
                                "STEP 7/7: printed",
                                "STEP 3/9: printed",
                                "STEP 1/7: printed",
                                " STEP 3/7: printed",
                                "STEP 99999999999/7: printed",
                                "--> Using cache of my own",
                                "[1/2] STEP 3/7: printed"))
                .containsExactly("BASE null", "PACKAGES NONE");
    }

    /** The lines of a build of the project's own Containerfile, up to one of its steps. */
    private static String printed(final ImageLayers layers, final int last) {
        final int total = Containerfile.steps(PROJECT, layers).size();
        final StringBuilder lines = new StringBuilder();
        for (int step = 1; step <= last; step++) {
            lines.append("STEP " + step + "/" + total + ": marker\n" + DONE + "\n");
        }
        return lines.toString();
    }

    private void build(final CommandRunner runner, final Path context) {
        new PodmanImages(runner)
                .build(
                        PROJECT,
                        context,
                        ImageLayers.none(),
                        Rebuild.CACHED,
                        line -> {
                            throw new AssertionError("a step is nothing a person is shown");
                        },
                        told);
    }

    @Test
    void aBuildThatPassesEndsItsLastPartWell(@TempDir final Path context) {
        build(
                new FakeCommandRunner().answering(" build ", printed(ImageLayers.none(), 20)),
                context);

        assertThat(told.all).containsExactly("BASE ALL", "PACKAGES NONE", "AGENT NONE", "END NONE");
    }

    @Test
    void aBuildThatFailsEndsItsOpenPartWithTheFailureItsCallerHears(@TempDir final Path context) {
        final FakeCommandRunner runner =
                new FakeCommandRunner()
                        .failing(" build ", 125, printed(ImageLayers.none(), 3), "Error: marker");

        final Throwable failure = catchThrowable(() -> build(runner, context));

        assertThat(failure)
                .isInstanceOf(CommandException.class)
                .hasMessageEndingWith("failed with exit code 125: Error: marker");
        assertThat(told.all).containsExactly("BASE ALL", "PACKAGES NONE broken");
        assertThat(told.failure).isSameAs(failure);
    }

    @Test
    void aBuildThatIsCalledOffEndsItsOpenPartWithTheCancellation(@TempDir final Path context) {
        final CommandRunner calledOff =
                new FakeCommandRunner() {
                    @Override
                    public CommandResult followOutput(
                            final Command command,
                            final Predicate<String> wanted,
                            final Consumer<String> lines) {
                        printed(ImageLayers.none(), 2).lines().filter(wanted).forEach(lines);
                        throw CommandException.cancelled(command, "");
                    }
                };

        final Throwable failure = catchThrowable(() -> build(calledOff, context));

        assertThat(told.all).containsExactly("BASE ALL", "PACKAGES NONE broken");
        assertThat(told.failure).isSameAs(failure);
        assertThat(((CommandException) failure).cancelled()).isTrue();
    }

    private static final String COPIED =
            "registry.test/tool@sha256:" + "0123456789abcdef".repeat(4);

    /** Builds an image that copies from another one, on a machine without some of them. */
    private void copying(final CommandRunner runner, final Path context) {
        new PodmanImages(runner)
                .build(
                        PROJECT,
                        context,
                        ImageLayers.none()
                                .forProject(List.of("COPY --from=" + COPIED + " /tool /tool")),
                        Rebuild.CACHED,
                        line -> {},
                        told);
    }

    // Harm: the longest wait of a first start, a download, has no name, or is said to be cached.
    @Test
    void theBaseImagesPartSaysWhetherTheImagesHadToBeLoaded(@TempDir final Path context) {
        copying(new FakeCommandRunner().failing("image exists", 1, ""), context);
        copying(new FakeCommandRunner().failing("image exists " + COPIED, 1, ""), context);
        copying(new FakeCommandRunner(), context);

        assertThat(told.all).containsExactly("BASE NONE", "BASE SOME", "BASE ALL");
    }

    @Test
    void theBaseImagesPartIsOpenWhileImagesAreLoadedAndEachIsAskedForOnce(
            @TempDir final Path context) {
        final List<ImagePart> open = new ArrayList<>();
        final FakeCommandRunner runner =
                new FakeCommandRunner() {
                    @Override
                    public CommandResult run(final Command command) {
                        if (command.input() != null) {
                            open.add(told.open);
                        }
                        return super.run(command);
                    }
                };

        copying(runner.failing("image exists", 1, ""), context);

        assertThat(open).as("at each load").containsExactly(ImagePart.BASE, ImagePart.BASE);
        assertThat(runner.lines()).filteredOn(line -> line.contains("image exists")).hasSize(2);
    }

    @Test
    void aLoadThatFailsEndsTheBaseImagesPartWithTheRefusal(@TempDir final Path context) {
        final FakeCommandRunner runner =
                new FakeCommandRunner()
                        .failing("image exists", 1, "")
                        .failing(" build ", 125, "Error: marker");

        final Throwable failure = catchThrowable(() -> build(runner, context));

        assertThat(failure)
                .isInstanceOf(ContainerException.class)
                .hasMessage("the image ubuntu:24.04 could not be loaded: Error: marker");
        assertThat(told.all).containsExactly("BASE NONE broken");
        assertThat(told.failure).isSameAs(failure);
    }

    @Test
    void aLoadThatIsCalledOffEndsTheBaseImagesPartWithTheCancellation(@TempDir final Path context) {
        final CommandRunner calledOff =
                command -> {
                    if (command.input() != null) {
                        throw CommandException.cancelled(command, "");
                    }
                    return new CommandResult(command, 1, "", "");
                };

        final Throwable failure = catchThrowable(() -> build(calledOff, context));

        assertThat(((CommandException) failure).cancelled()).isTrue();
        assertThat(told.all).containsExactly("BASE NONE broken");
        assertThat(told.failure).isSameAs(failure);
    }

    @Test
    void aBuildOfAnotherTotalKeepsTheLoadApart(@TempDir final Path context) {
        build(
                new FakeCommandRunner()
                        .answering(" build ", "STEP 1/2: FROM a\nSTEP 2/2: RUN b\n" + DONE + "\n"),
                context);

        assertThat(told.all).containsExactly("BASE ALL", "OTHER NONE");
    }

    @Test
    void theContainerfilesStepsAreCountedByWhoseTheyAre() {
        final ImageLayers layers =
                new ImageLayers(
                                List.of(
                                        "# a comment",
                                        "RUN one \\",
                                        "    # a comment within \\",
                                        "",
                                        "    && two"),
                                List.of("RUN three"))
                        .forProject(List.of("RUN four \\\n    && five", "ENV A=b"))
                        .pinning("tool");

        assertThat(Containerfile.steps(PROJECT, layers))
                .containsExactlyElementsOf(
                        Stream.of(
                                        of(1, ImagePart.BASE),
                                        of(9, ImagePart.PACKAGES),
                                        // Two ARG and the agent's own as root.
                                        of(3, ImagePart.AGENT),
                                        of(2, ImagePart.PROJECT),
                                        // Its user, directory and paths, its own, its program.
                                        of(8, ImagePart.AGENT),
                                        of(4, ImagePart.END))
                                .flatMap(List::stream)
                                .toList());
    }

    private static List<ImagePart> of(final int count, final ImagePart part) {
        return java.util.Collections.nCopies(count, part);
    }

    @Test
    void theProjectsLinesStandWhereTheyStoodAmongTheRootOnes() {
        final ImageLayers agent = new ImageLayers(List.of("RUN one"), List.of("RUN two"));
        final List<String> lines = List.of("RUN three");

        assertThat(Containerfile.render(PROJECT, agent.forProject(lines)))
                .as("an image built before must stay in podman's cache")
                .isEqualTo(Containerfile.render(PROJECT, agent.and(lines, List.of())));
    }

    @Test
    void anImageTheProjectsLinesCopyFromIsLoadedBeforeTheBuild(@TempDir final Path context) {
        final String copied = "registry.test/tool@sha256:" + "0123456789abcdef".repeat(4);
        final FakeCommandRunner runner = new FakeCommandRunner().failing("image exists", 1, "");

        new PodmanImages(runner)
                .load(
                        PROJECT,
                        ImageLayers.none()
                                .forProject(List.of("COPY --from=" + copied + " /tool /tool")));

        assertThat(runner.invocations())
                .extracting(Command::input)
                .as("podman alone waits on a silent registry without an end")
                .contains("FROM " + copied + "\n");
    }
}
