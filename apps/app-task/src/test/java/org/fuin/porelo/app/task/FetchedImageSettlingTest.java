package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.StringReader;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.model.ImageChoice;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.core.project.View;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.core.project.file.RepositorySettings;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/** Tests {@link FetchedImageSettling} alone, over a hand-built input and fake ports. */
class FetchedImageSettlingTest {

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
                    "ubuntu:24.04", "the project", null, null, List.of(), Map.of(), Map.of());

    private static final ImageChoice FETCHED =
            new ImageChoice(
                    "debian:13", "porelo.yml of app", null, null, List.of(), Map.of(), Map.of());

    private ImageChoice before = IMAGE;

    private ImageChoice read = FETCHED;

    private boolean allow = true;

    private int reads;

    private @Nullable ProjectException failure;

    private ImageChoice.@Nullable NotAllowed firstRead;

    private StepOutcome<ImageReady> settle(
            final boolean opened,
            final @Nullable ProjectException previewRefusal,
            final RecordedNotices notices) {
        return new FetchedImageSettling(
                        new FetchedImageSettling.Ports() {
                            @Override
                            public ImageChoice image(
                                    final Project project, final Repository repository) {
                                reads++;
                                if (failure != null) {
                                    throw failure;
                                }
                                if (reads == 1 && firstRead != null) {
                                    throw firstRead;
                                }
                                return read;
                            }

                            @Override
                            public boolean allowed(
                                    final ImageChoice.NotAllowed asked,
                                    final Project asDeclared,
                                    final Repository repository,
                                    final StartNotices said) {
                                return allow;
                            }
                        })
                .run(
                        new ImageToSettle(
                                opened, PROJECT, PROJECT, PROJECT, before, previewRefusal, APP),
                        notices);
    }

    private static StartResult.Refused refusal(final StepOutcome<ImageReady> outcome) {
        assertThat(outcome).isInstanceOf(StepOutcome.Refused.class);
        return ((StepOutcome.Refused<ImageReady>) outcome).refusal();
    }

    @Test
    void aStartWithoutAWorkspaceKeepsTheImageAndSaysNothing() {
        final RecordedNotices notices = new RecordedNotices();

        final ImageReady ready =
                ((StepOutcome.GoOn<ImageReady>) settle(false, null, notices)).value();

        assertThat(ready.image()).isSameAs(IMAGE);
        assertThat(ready.project()).isSameAs(PROJECT);
        assertThat(notices.lines).isEmpty();
        assertThat(reads).isZero();
    }

    @Test
    void anImageTheFetchChangedIsSaidAndBecomesTheProjectsImage() {
        final RecordedNotices notices = new RecordedNotices();

        final ImageReady ready =
                ((StepOutcome.GoOn<ImageReady>) settle(true, null, notices)).value();

        assertThat(ready.image()).isSameAs(FETCHED);
        assertThat(ready.project().baseImage()).isEqualTo("debian:13");
        assertThat(notices.lines)
                .containsExactly(
                        "base image     debian:13  (from porelo.yml of app, read after the fetch)",
                        "task image     " + ready.project().imageName());
    }

    private static ImageChoice viewed(
            final @Nullable View view, final String from, final boolean own, final boolean named) {
        return new ImageChoice(
                "ubuntu:24.04",
                "the project",
                null,
                null,
                List.of(),
                Map.of(),
                Map.of(),
                List.of(),
                new ImageChoice.ChosenView(view, from, own, named));
    }

    @Test
    void aViewTheFetchChangedIsSaidAndOneItLeftAloneIsNot() {
        final ImageChoice none = viewed(null, "the project", false, false);
        final ImageChoice own = viewed(new View(true), "porelo.yml of app", true, true);

        before = none;
        read = own;
        final RecordedNotices brought = new RecordedNotices();
        settle(true, null, brought);
        assertThat(brought.lines)
                .contains(
                        "view           browser: true"
                                + "  (from porelo.yml of app, read after the fetch)");

        before = own;
        read = none;
        final RecordedNotices gone = new RecordedNotices();
        settle(true, null, gone);
        assertThat(gone.lines)
                .as("a view named before the fetch does not stand when the fetch took it")
                .contains("view           none  (from the project, read after the fetch)");

        before = viewed(new View(true), "the project", false, false);
        read = viewed(new View(true), "porelo.yml of app", false, false);
        final RecordedNotices same = new RecordedNotices();
        settle(true, null, same);
        assertThat(same.lines).noneMatch(line -> line.startsWith("view "));

        read = viewed(new View(true), "mine (local override)", false, true);
        final RecordedNotices persons = new RecordedNotices();
        settle(true, null, persons);
        assertThat(persons.lines)
                .as("the person's own word is named, also where it is the project's")
                .contains(
                        "view           browser: true"
                                + "  (from mine (local override), read after the fetch)");
    }

    @Test
    void anImageTheFetchLeftAloneSaysNothingAndKeepsTheProject() {
        read = IMAGE;
        final RecordedNotices notices = new RecordedNotices();

        final ImageReady ready =
                ((StepOutcome.GoOn<ImageReady>) settle(true, null, notices)).value();

        assertThat(ready.project()).isSameAs(PROJECT);
        assertThat(notices.lines).isEmpty();
    }

    @Test
    void anImageThatIsNotAllowedRefusesTheStartAfterNamingTheSettings() {
        firstRead =
                new ImageChoice.NotAllowed(
                        "uc",
                        "app",
                        "porelo.yml of app",
                        List.of(new RepositorySettings.Asked("image.from", "x", "", false)),
                        List.of(new RepositorySettings.Asked("image.from", "x", "", false)));
        allow = false;
        final RecordedNotices notices = new RecordedNotices();

        final StartResult.Refused refused = refusal(settle(true, null, notices));

        assertThat(refused.reason()).isEqualTo(StartRefusal.SETTINGS_REFUSED);
        assertThat(refused.nothingCreated()).isTrue();
        assertThat(refused.detail()).isEmpty();
        assertThat(notices.lines).hasSize(1).allMatch(line -> line.startsWith("setting        "));
    }

    @Test
    void anImageThePersonAllowsIsReadAgainAndSaid() {
        firstRead =
                new ImageChoice.NotAllowed(
                        "uc",
                        "app",
                        "porelo.yml of app",
                        List.of(new RepositorySettings.Asked("image.from", "x", "", false)),
                        List.of(new RepositorySettings.Asked("image.from", "x", "", false)));
        final RecordedNotices notices = new RecordedNotices();

        settle(true, null, notices);

        assertThat(reads).isEqualTo(2);
        assertThat(notices.lines).contains("settings       allowed for app of uc on this machine");
    }

    @Test
    void aFileThatGivesNoImageRefusesTheStartWithWhatItSays() {
        failure = new ProjectException("no image marker");

        final StartResult.Refused refused = refusal(settle(true, null, new RecordedNotices()));

        assertThat(refused.reason()).isEqualTo(StartRefusal.SETTINGS_REFUSED);
        assertThat(refused.detail()).containsExactly("no image marker");
    }
}
