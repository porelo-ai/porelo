package org.fuin.porelo.app.task;

import java.util.List;
import org.fuin.porelo.app.model.ImageChoice;
import org.fuin.porelo.app.model.RepositorySettingsText;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.Repository;

/**
 * Settles the image again from the file the fetch brought; only it can settle a refused preview.
 *
 * <p>Nothing outside memory is written, so nothing is undone when a later step refuses.
 */
final class FetchedImageSettling implements LaunchStep<ImageToSettle, ImageReady> {

    /** What the step takes from the launch. */
    interface Ports {

        /**
         * Reads the image from the files as they stand now.
         *
         * @param project The project as declared.
         * @param repository The repository.
         * @return The image.
         * @throws ImageChoice.NotAllowed When the files add what this machine has not allowed.
         * @throws ProjectException When the files give no image.
         */
        ImageChoice image(Project project, Repository repository);

        /**
         * Asks once for what the image's files add that this machine has not allowed.
         *
         * @param asked What was refused.
         * @param asDeclared The project as declared.
         * @param repository The repository.
         * @param notices Where it says what it asks and a refusal.
         * @return Whether a person allowed it.
         */
        boolean allowed(
                ImageChoice.NotAllowed asked,
                Project asDeclared,
                Repository repository,
                StartNotices notices);
    }

    private final Ports ports;

    /**
     * Creates the step.
     *
     * @param ports What it takes from the launch.
     */
    FetchedImageSettling(final Ports ports) {
        this.ports = ports;
    }

    /** {@inheritDoc} */
    @Override
    public StepOutcome<ImageReady> run(final ImageToSettle input, final StartNotices notices) {
        if (!input.opened()) {
            return new StepOutcome.GoOn<>(new ImageReady(input.project(), input.image()));
        }
        final Project asDeclared = input.asDeclared();
        final Repository repository = input.repository();
        ImageChoice fetched;
        try {
            try {
                fetched = ports.image(asDeclared, repository);
            } catch (ImageChoice.NotAllowed ex) {
                // The fetch brought the file, or changed it: asked here, as before it.
                for (final var each : ex.toAllow()) {
                    LaunchStep.say(notices, "setting        " + RepositorySettingsText.line(each));
                }
                if (!ports.allowed(ex, asDeclared, repository, notices)) {
                    return new StepOutcome.Refused<>(
                            new StartResult.Refused(
                                    StartRefusal.SETTINGS_REFUSED, List.of(), true));
                }
                LaunchStep.say(
                        notices,
                        "settings       allowed for "
                                + repository.name()
                                + " of "
                                + asDeclared.name()
                                + " on this machine");
                fetched = ports.image(asDeclared, repository);
            }
        } catch (ProjectException ex) {
            return new StepOutcome.Refused<>(
                    new StartResult.Refused(
                            StartRefusal.SETTINGS_REFUSED,
                            List.of(String.valueOf(ex.getMessage())),
                            true));
        }
        Project project = input.project();
        if (input.previewRefusal() != null || !fetched.equals(input.image())) {
            project = fetched.applyTo(input.settled(), repository);
            LaunchStep.say(
                    notices,
                    "base image     "
                            + project.baseImage()
                            + "  (from "
                            + fetched.baseFrom()
                            + ", read after the fetch)");
            if (fetched.snippetFrom() != null) {
                LaunchStep.say(notices, "image lines    from " + fetched.snippetFrom());
            }
            fetched.envFrom()
                    .forEach(
                            (name, from) ->
                                    LaunchStep.say(
                                            notices, "image env      " + name + " from " + from));
            final ImageChoice.ChosenView view = fetched.view();
            final ImageChoice.ChosenView before = input.image().view();
            // One named before the fetch is said again when the fetch took it away.
            if (view != null
                    && !view.equals(before)
                    && (view.named() || before != null && before.named())) {
                LaunchStep.say(notices, TaskImageNaming.view(view, ", read after the fetch"));
            }
            LaunchStep.say(notices, "task image     " + project.imageName());
        }
        return new StepOutcome.GoOn<>(new ImageReady(project, fetched));
    }
}
