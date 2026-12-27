package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.StringReader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.fuin.porelo.app.account.ProjectSource;
import org.fuin.porelo.app.kernel.TaskIdentity;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.junit.jupiter.api.Test;

/** Tests {@link ProjectReading} alone, over hand-built requests and fake ports. */
class ProjectReadingTest {

    private static final Project PROJECT =
            ProjectReader.read(
                    new StringReader(
                            """
                            project:
                              name: "uc"
                              security_class: "guarded"
                            image:
                              from: "ubuntu:24.04"
                            """),
                    "test");

    private static LaunchRequest request(final String task) {
        return LaunchRequest.builder()
                .task(task)
                .projectFile(Path.of("porelo.yml"))
                .agentName(null)
                .providerName(null)
                .credentialType(null)
                .tokenHours(1)
                .upstream(null)
                .noGate(false)
                .dryRun(false)
                .clearance("deny")
                .keep(true)
                .minutes(60)
                .build();
    }

    private static ProjectSource.Found none() {
        return new ProjectSource.Found(ProjectSource.Outcome.UNKNOWN, null, "");
    }

    private static LaunchParts parts(
            final java.util.function.Function<Path, Project> files,
            final java.util.function.BiFunction<String, String, TaskIdentities.Result> lookup) {
        return new LaunchParts(
                () -> Optional.empty(),
                () -> (peer, text) -> Optional.empty(),
                files,
                name -> none(),
                lookup,
                (project, task) -> Optional.empty(),
                org.fuin.porelo.core.feature.FeatureLocks.at(
                        java.nio.file.Path.of("/nonexistent-porelo-features")),
                () -> false);
    }

    private static StepOutcome<ProjectRead> read(
            final LaunchParts parts, final LaunchRequest request, final Notices notices) {
        return new ProjectReading(parts).run(new Requested(request), notices);
    }

    @Test
    void aPlainTaskNameIsTakenAsGivenAndAsksNoLookup() {
        final Notices notices = new Notices();

        final StepOutcome<ProjectRead> outcome =
                read(
                        parts(
                                file -> PROJECT,
                                (task, project) -> {
                                    throw new AssertionError("a plain name asks nothing");
                                }),
                        request("marker"),
                        notices);

        assertThat(outcome)
                .isEqualTo(
                        new StepOutcome.GoOn<>(
                                new ProjectRead(
                                        request("marker"), PROJECT, Path.of("porelo.yml"), "")));
        assertThat(notices.lines).isEmpty();
    }

    @Test
    void aContainerNameThatNamesAnotherTaskStartsThatTask() {
        final Notices notices = new Notices();
        final TaskIdentity identity =
                new TaskIdentity(
                        TaskIdentity.Format.ENCODED,
                        "uc",
                        "other",
                        "porelo-uc-marker",
                        "id",
                        null,
                        null);

        final StepOutcome<ProjectRead> outcome =
                read(
                        parts(
                                file -> PROJECT,
                                (task, project) -> new TaskIdentities.Found(identity)),
                        request("porelo-uc-marker"),
                        notices);

        assertThat(outcome).isInstanceOf(StepOutcome.GoOn.class);
        final ProjectRead found = ((StepOutcome.GoOn<ProjectRead>) outcome).value();
        assertThat(found.request().task()).isEqualTo("other");
        assertThat(notices.lines)
                .containsExactly(
                        "task      'porelo-uc-marker' is the container of task 'other';"
                                + " starting that");
    }

    @Test
    void anUnreadableProjectFileIsRefusedForTheProjectWithTheReadersWords() {
        final StepOutcome<ProjectRead> outcome =
                read(
                        parts(
                                file -> {
                                    throw new ProjectException("porelo.yml: no such field");
                                },
                                (task, project) -> {
                                    throw new AssertionError("nothing to look up");
                                }),
                        request("marker"),
                        new Notices());

        assertThat(outcome)
                .isEqualTo(
                        new StepOutcome.Refused<ProjectRead>(
                                new StartResult.Refused(
                                        StartRefusal.PROJECT_REFUSED,
                                        List.of("porelo.yml: no such field"),
                                        false)));
    }

    @Test
    void aTaskNameThatCannotNameAContainerIsRefusedAsWrongUse() {
        final LaunchParts base =
                parts(
                        file -> PROJECT,
                        (task, project) -> {
                            throw new AssertionError("a plain name asks nothing");
                        });
        final LaunchParts refusing =
                new LaunchParts(
                        base.missingInit(),
                        base.givenFilter(),
                        base.projectFiles(),
                        base.organization(),
                        base.taskLookup(),
                        (project, task) -> Optional.of("the name is too long"),
                        org.fuin.porelo.core.feature.FeatureLocks.at(
                                java.nio.file.Path.of("/nonexistent-porelo-features")),
                        () -> false);

        final StepOutcome<ProjectRead> outcome = read(refusing, request("marker"), new Notices());

        assertThat(outcome)
                .isEqualTo(
                        new StepOutcome.Refused<ProjectRead>(
                                new StartResult.Refused(
                                        StartRefusal.WRONG_USE,
                                        List.of("the name is too long"),
                                        false)));
    }

    /** Takes the lines a step says. */
    private static final class Notices implements StartNotices {

        final List<String> lines = new ArrayList<>();

        @Override
        public void notice(final Notice notice) {
            lines.add(notice.text());
        }

        @Override
        public void ended(final StartResult result) {}
    }

    // Harm: an online start says guarded, and the person waits for work that is out already.
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"guarded", "online"})
    void theLineOfDefaultNamesTheClassTheTaskHas(final String named) {
        final Project project =
                ProjectReader.read(
                        new StringReader(
                                """
                                project:
                                  name: "default"
                                  security_class: "%s"
                                  central: "https://forge.example/you/shop.git"
                                image:
                                  from: "ubuntu:24.04"
                                """
                                        .formatted(named)),
                        "test");
        final Notices notices = new Notices();

        read(parts(file -> project, (task, of) -> null), request("marker"), notices);

        assertThat(notices.lines)
                .singleElement(org.assertj.core.api.InstanceOfAssertFactories.STRING)
                .startsWith("project        default - Porelo's settings: " + named + ", ");
    }
}
