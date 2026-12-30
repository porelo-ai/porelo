package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.StringReader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.account.Offer;
import org.fuin.porelo.app.model.ImageChoice;
import org.fuin.porelo.app.model.RepositoryOwnSettings;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.core.project.file.RepositorySettings;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/** Tests {@link TaskImageNaming} alone, over a hand-built input and fake ports. */
class TaskImageNamingTest {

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

    private static final Repository APP = new Repository("app", null, "");

    private static final ImageChoice IMAGE =
            new ImageChoice(
                    "ubuntu:24.04",
                    "the project",
                    null,
                    null,
                    List.of(),
                    java.util.Map.of(),
                    java.util.Map.of());

    private final List<String> seen = new ArrayList<>();

    private boolean noGate;

    private @Nullable String nameNote;

    private ImageChoice.@Nullable Preview preview = new ImageChoice.Preview(IMAGE, null);

    private ImageChoice.@Nullable NotAllowed notAllowed;

    private LaunchRequest request() {
        return LaunchRequest.builder()
                .task("t")
                .projectFile(Path.of("porelo.yml"))
                .agentName(null)
                .providerName(null)
                .credentialType(null)
                .tokenHours(1)
                .upstream(null)
                .noGate(noGate)
                .dryRun(false)
                .clearance("deny")
                .keep(true)
                .minutes(60)
                .build();
    }

    private TaskImageNaming naming() {
        return new TaskImageNaming(
                new TaskImageNaming.Ports() {
                    @Override
                    public LaunchRequest request() {
                        return TaskImageNamingTest.this.request();
                    }

                    @Override
                    public @Nullable String nameNote() {
                        return nameNote;
                    }

                    @Override
                    public boolean noAgent() {
                        return false;
                    }

                    @Override
                    public void checking() {
                        seen.add("checking");
                    }

                    @Override
                    public RepositoryOwnSettings.@Nullable Found repositorySettings(
                            final Project project, final Path file, final Repository repository) {
                        return null;
                    }

                    @Override
                    public void ownSettingsHash(final String hash) {
                        seen.add("hash '" + hash + "'");
                    }

                    @Override
                    public Offer offer() {
                        return Offer.NOBODY;
                    }

                    @Override
                    public List<RepositorySettings.Asked> notAllowed(
                            final RepositoryOwnSettings.Found own, final String repository) {
                        return List.of();
                    }

                    @Override
                    public void allowSettings(
                            final String repository, final RepositoryOwnSettings.Found own) {}

                    @Override
                    public ImageChoice.Preview preview(
                            final Project project, final Repository repository) {
                        if (notAllowed != null) {
                            throw notAllowed;
                        }
                        return java.util.Objects.requireNonNull(preview);
                    }

                    @Override
                    public void allowImage(final ImageChoice.NotAllowed asked) {}

                    @Override
                    public void reasoned(final List<String> lines) {
                        seen.add("reasoned " + lines);
                    }
                });
    }

    private StepOutcome<ImageNamed> name(final Notices notices) {
        return naming().run(
                        new RepositorySettled(request(), PROJECT, Path.of("porelo.yml"), APP),
                        notices);
    }

    @Test
    void saysTheTaskTheProjectTheRepositoryAndTheImageInOrder() {
        final Notices notices = new Notices();
        nameNote = "named          marker";

        final StepOutcome<ImageNamed> outcome = name(notices);

        assertThat(notices.lines)
                .containsExactly(
                        "named          marker",
                        "task           t",
                        "project        uc",
                        "repository     app",
                        "security class guarded",
                        "base image     ubuntu:24.04  (from the project)",
                        "task image     porelo/uc_app");
        assertThat(seen).containsExactly("checking", "hash ''");
        final ImageNamed named = ((StepOutcome.GoOn<ImageNamed>) outcome).value();
        assertThat(named.gated()).isTrue();
        assertThat(named.asDeclared()).isSameAs(PROJECT);
        assertThat(named.image()).isSameAs(IMAGE);
        assertThat(named.previewRefusal()).isNull();
    }

    @Test
    void aPersonsOwnViewIsNamedAlsoWhereItIsTheProjectsAndTheProjectsOwnIsNot() {
        preview = viewed("mine (local override)", true);
        final Notices persons = new Notices();
        name(persons);
        preview = viewed("the project", false);
        final Notices projects = new Notices();
        name(projects);

        assertThat(persons.lines)
                .contains("view           browser: true  (from mine (local override))");
        assertThat(projects.lines).noneMatch(line -> line.startsWith("view "));
    }

    private static ImageChoice.Preview viewed(final String from, final boolean named) {
        return new ImageChoice.Preview(
                new ImageChoice(
                        "ubuntu:24.04",
                        "the project",
                        null,
                        null,
                        List.of(),
                        java.util.Map.of(),
                        java.util.Map.of(),
                        List.of(),
                        new ImageChoice.ChosenView(
                                new org.fuin.porelo.core.project.View(true), from, false, named)),
                null);
    }

    @Test
    void aStartWithoutAGateIsNotGatedAndSaysNoGateLine() {
        noGate = true;

        final ImageNamed named = ((StepOutcome.GoOn<ImageNamed>) name(new Notices())).value();

        assertThat(named.gated()).isFalse();
    }

    @Test
    void aRefusedImageRefusesTheStartAndSaysWhatRefusedIt() {
        notAllowed =
                new ImageChoice.NotAllowed(
                        "uc",
                        "app",
                        "porelo.yml of app",
                        List.of(new RepositorySettings.Asked("image.from", "x", "", false)),
                        List.of(new RepositorySettings.Asked("image.from", "x", "", false)));
        final Notices notices = new Notices();

        final StepOutcome<ImageNamed> outcome = name(notices);

        assertThat(outcome).isInstanceOf(StepOutcome.Refused.class);
        final StartResult.Refused refused = ((StepOutcome.Refused<ImageNamed>) outcome).refusal();
        assertThat(refused.reason()).isEqualTo(StartRefusal.SETTINGS_REFUSED);
        assertThat(refused.nothingCreated()).isTrue();
        assertThat(refused.detail()).isEmpty();
        assertThat(seen).anyMatch(line -> line.startsWith("reasoned ["));
        assertThat(notices.lines).noneMatch(line -> line.startsWith("base image"));
    }

    @Test
    void aMirrorRefusalRefusesAStartWithoutAGateWithTheAgeDetail() {
        noGate = true;
        preview = new ImageChoice.Preview(IMAGE, new ProjectException("mirror marker"));

        final StepOutcome<ImageNamed> outcome = name(new Notices());

        final StartResult.Refused refused = ((StepOutcome.Refused<ImageNamed>) outcome).refusal();
        assertThat(refused.reason()).isEqualTo(StartRefusal.SETTINGS_REFUSED);
        assertThat(refused.nothingCreated()).isTrue();
        assertThat(refused.detail())
                .containsExactly("mirror marker", TaskImageNaming.MIRROR_IMAGE_AGE_DETAIL);
    }

    @Test
    void aMirrorRefusalOfAGatedStartGoesOnAndIsKept() {
        final ProjectException refusal = new ProjectException("mirror marker");
        preview = new ImageChoice.Preview(IMAGE, refusal);

        final ImageNamed named = ((StepOutcome.GoOn<ImageNamed>) name(new Notices())).value();

        assertThat(named.previewRefusal()).isSameAs(refusal);
    }

    private static final class Notices implements StartNotices {

        final List<String> lines = new ArrayList<>();

        @Override
        public void notice(final Notice notice) {
            lines.add(notice.text());
        }

        @Override
        public void ended(final StartResult result) {}
    }
}
