package org.fuin.porelo.app.task;

import java.util.List;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.account.Offer;
import org.fuin.porelo.app.agents.AgentChoice;
import org.fuin.porelo.app.model.ImageChoice;
import org.fuin.porelo.app.model.OnlineStart;
import org.fuin.porelo.app.model.RepositoryOwnSettings;
import org.fuin.porelo.app.model.RepositorySettingsText;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.core.project.file.RepositorySettings;
import org.jspecify.annotations.Nullable;

/**
 * Says what is started and settles the image: the repository's own settings, the preview of the
 * image, and the project with that image applied.
 */
final class TaskImageNaming implements LaunchStep<RepositorySettled, ImageNamed> {

    /** What a refusal of a start for an image read from the mirror says last. */
    static final String MIRROR_IMAGE_AGE_DETAIL =
            "repository image read from the mirror as of its last fetch";

    /** What the step takes from the launch. */
    interface Ports {

        /**
         * Returns the request as it stands.
         *
         * @return The request.
         */
        LaunchRequest request();

        /**
         * Returns the line that says how the task's name was held.
         *
         * @return The line, or {@code null} for none.
         */
        @Nullable String nameNote();

        /**
         * Says whether the start's parts have no agent.
         *
         * @return {@code true} when none is wanted.
         */
        boolean noAgent();

        /** Keeps that the start's checks begin. */
        void checking();

        /**
         * Returns the repository's own settings; the one snapshot the start's credential check
         * reads too.
         *
         * @param project The project.
         * @param file The project's file.
         * @param repository The repository.
         * @return The settings, or {@code null} when it has none.
         * @throws ProjectException When a file cannot be read or makes no valid project.
         */
        RepositoryOwnSettings.@Nullable Found repositorySettings(
                Project project, java.nio.file.Path file, Repository repository);

        /**
         * Keeps the hash of the repository's own settings.
         *
         * @param hash The hash, empty for none.
         */
        void ownSettingsHash(String hash);

        /**
         * Returns who is asked what this machine has not allowed.
         *
         * @return The offer.
         */
        Offer offer();

        /**
         * Lists what of a repository's own settings this machine has not allowed.
         *
         * @param own The settings.
         * @param repository The repository's name.
         * @return What is new or changed.
         */
        List<RepositorySettings.Asked> notAllowed(
                RepositoryOwnSettings.Found own, String repository);

        /**
         * Allows a repository's own settings on this machine.
         *
         * @param repository The repository's name.
         * @param own The settings.
         */
        void allowSettings(String repository, RepositoryOwnSettings.Found own);

        /**
         * Previews the image.
         *
         * @param project The project as declared.
         * @param repository The repository.
         * @return The preview.
         * @throws ImageChoice.NotAllowed When the repository's file adds what is not allowed.
         */
        ImageChoice.Preview preview(Project project, Repository repository);

        /**
         * Allows the image lines a refused preview asked about.
         *
         * @param asked What was asked.
         */
        void allowImage(ImageChoice.NotAllowed asked);

        /**
         * Keeps why a start refuses, for the stage that fails.
         *
         * @param lines The lines.
         */
        void reasoned(List<String> lines);
    }

    private final Ports ports;

    /**
     * Creates the step.
     *
     * @param ports What it takes from the launch.
     */
    TaskImageNaming(final Ports ports) {
        this.ports = ports;
    }

    /** {@inheritDoc} */
    @Override
    public StepOutcome<ImageNamed> run(final RepositorySettled input, final StartNotices notices) {
        final Project project = input.project();
        final Repository repository = input.repository();
        final LaunchRequest request = ports.request();
        ports.checking();
        final String note = ports.nameNote();
        if (note != null) {
            LaunchStep.say(notices, note);
        }
        LaunchStep.say(notices, "task           " + request.task());
        LaunchStep.say(notices, "project        " + project.name());
        LaunchStep.say(
                notices,
                "repository     "
                        + repository.name()
                        + (repository.name().equals(project.name()) ? " (the project's own)" : ""));
        final AgentChoice.Wanted wanted = AgentChoice.wanted(request.agentName(), repository);
        if (wanted.source() == AgentChoice.Source.REPOSITORY && !ports.noAgent()) {
            LaunchStep.say(
                    notices, "agent          " + wanted.name() + " (named for the repository)");
        }
        LaunchStep.say(notices, "security class " + project.securityClass().name().toLowerCase());
        // Chosen per repository, one source taken whole and named with where it came from: the
        // image is built as root outside the task's firewall, so which file said what is not a
        // detail. A task that reads every repository has none open behind a gate: it pushes
        // nothing.
        final boolean gated = !request.noGate() && !request.reads() && !request.dryRun();
        // A repository's own files in 'default' add to the project, the image aside: what they ask
        // of this machine is allowed once, as CanStart answers, before anything is built.
        final Project settled;
        try {
            settled = withOwnSettings(project, input.projectFile(), repository, notices);
        } catch (final OnlineStart.Refused ex) {
            return new StepOutcome.Refused<>(
                    new StartResult.Refused(
                            StartRefusal.ONLINE_REFUSED,
                            List.of(String.valueOf(ex.getMessage())),
                            true));
        } catch (ProjectException ex) {
            return refused(String.valueOf(ex.getMessage()));
        }
        if (settled == null) {
            return new StepOutcome.Refused<>(
                    new StartResult.Refused(StartRefusal.SETTINGS_REFUSED, List.of(), true));
        }
        final ImageChoice image;
        final ProjectException previewRefusal;
        try {
            final ImageChoice.Preview preview = allowedPreview(project, repository, notices);
            if (preview == null) {
                return new StepOutcome.Refused<>(
                        new StartResult.Refused(StartRefusal.SETTINGS_REFUSED, List.of(), true));
            }
            image = preview.choice();
            previewRefusal = preview.mirrorRefusal();
        } catch (ProjectException ex) {
            return refused(String.valueOf(ex.getMessage()));
        }
        if (!gated && previewRefusal != null) {
            return new StepOutcome.Refused<>(
                    new StartResult.Refused(
                            StartRefusal.SETTINGS_REFUSED,
                            List.of(
                                    String.valueOf(previewRefusal.getMessage()),
                                    MIRROR_IMAGE_AGE_DETAIL),
                            true));
        }
        final Project applied = image.applyTo(settled, repository);
        LaunchStep.say(
                notices,
                "base image     "
                        + applied.baseImage()
                        + "  (from "
                        + image.baseFrom()
                        // The fetch may bring another: then a second line names the one it runs on.
                        + (fetches(gated, settled, repository)
                                ? ", as it stands before the fetch"
                                : "")
                        + ")");
        if (image.snippetFrom() != null) {
            LaunchStep.say(notices, "image lines    from " + image.snippetFrom());
        }
        image.envFrom()
                .forEach(
                        (name, from) ->
                                LaunchStep.say(
                                        notices, "image env      " + name + " from " + from));
        if (image.view() != null && image.view().named()) {
            LaunchStep.say(notices, view(image.view(), ""));
        }
        LaunchStep.say(notices, "task image     " + applied.imageName());
        applied.containerImages()
                .forEach(each -> LaunchStep.say(notices, "for its builds " + each));
        return new StepOutcome.GoOn<>(
                new ImageNamed(gated, project, settled, image, previewRefusal, applied));
    }

    /**
     * Returns the line that names a task's view and the file it is from.
     *
     * @param view The view.
     * @param when What is said of when the file was read, or empty.
     * @return The line.
     */
    static String view(final ImageChoice.ChosenView view, final String when) {
        return "view           "
                + (view.view() == null ? "none" : "browser: " + view.view().browser())
                + "  (from "
                + view.from()
                + when
                + ")";
    }

    private static StepOutcome<ImageNamed> refused(final String line) {
        return new StepOutcome.Refused<>(
                new StartResult.Refused(StartRefusal.SETTINGS_REFUSED, List.of(line), true));
    }

    /** Whether a start fetches before its task runs: a gated start of a project that connects. */
    private boolean fetches(
            final boolean gated, final Project project, final Repository repository) {
        return gated
                && project.securityClass() != org.fuin.porelo.core.project.SecurityClass.OFFLINE
                && (repository.upstream() != null || ports.request().upstream() != null);
    }

    /** Says each setting a repository's own file gives, with the file that gave it. */
    private static void said(final RepositoryOwnSettings.Found own, final StartNotices notices) {
        for (final var each : own.asked()) {
            notices.notice(
                    Notice.said(
                            "setting        "
                                    + RepositorySettingsText.line(each)
                                    + (each.removed()
                                            ? ""
                                            : "  (from "
                                                    + own.sources().getOrDefault(each.key(), "?")
                                                    + ")")));
        }
        notices.flush();
    }

    /**
     * Returns the project with a repository's own files in 'default' added, each setting they ask
     * for shown with its source; asked once when this machine has not allowed it.
     *
     * @return The project to start under, or {@code null} when what is asked was not allowed, which
     *     is said.
     * @throws ProjectException If a file cannot be read, says what only the project may, or makes
     *     no valid project.
     */
    private @Nullable Project withOwnSettings(
            final Project project,
            final java.nio.file.Path projectFile,
            final Repository repository,
            final StartNotices notices) {
        final RepositoryOwnSettings.Found own =
                ports.repositorySettings(project, projectFile, repository);
        if (!DefaultProject.is(project.name())) {
            ports.ownSettingsHash(own == null ? "" : own.hash());
            if (own == null) {
                return project;
            }
            said(own, notices);
            return own.project();
        }
        ports.ownSettingsHash(own == null ? "" : own.hash());
        if (own == null) {
            return project;
        }
        said(own, notices);
        final List<RepositorySettings.Asked> toAllow = ports.notAllowed(own, repository.name());
        if (toAllow.isEmpty()) {
            return own.project();
        }
        if (ports.request().dryRun()) {
            notices.notice(
                    Notice.said(
                            "settings       "
                                    + toAllow.size()
                                    + " not allowed on this machine yet; a start asks first"));
            return own.project();
        }
        final String refused = RepositorySettingsText.notAllowed(repository.name(), toAllow);
        // What was said comes before the question about it.
        notices.flush();
        final Offer offer = ports.offer();
        if (offer == Offer.NOBODY
                || !offer.confirm(
                        "the porelo.yml of "
                                + repository.name()
                                + " asks for what this machine has not allowed: "
                                + String.join(
                                        "; ",
                                        toAllow.stream()
                                                .map(RepositorySettingsText::line)
                                                .toList()),
                        "Allow it for " + repository.name() + " on this machine?",
                        "",
                        true)) {
            ports.reasoned(List.of(refused));
            TaskLaunch.warn(notices, StartLines.PREFIX + refused);
            return null;
        }
        ports.allowSettings(repository.name(), own);
        notices.notice(
                Notice.said(
                        "settings       allowed for " + repository.name() + " on this machine"));
        return own.project();
    }

    /**
     * Previews the image, asking once for the lines a repository's unsigned {@code porelo.yml} adds
     * that this machine has not allowed for the project, as its own settings in 'default' are
     * asked.
     *
     * @return The preview, or {@code null} when what is asked was not allowed, which is said.
     * @throws ProjectException If a source is refused, or the file changed again before the yes.
     */
    private ImageChoice.@Nullable Preview allowedPreview(
            final Project asDeclared, final Repository repository, final StartNotices notices) {
        final ImageChoice.NotAllowed asked;
        try {
            return ports.preview(asDeclared, repository);
        } catch (ImageChoice.NotAllowed ex) {
            asked = ex;
        }
        if (ports.request().dryRun() && DefaultProject.is(asDeclared.name())) {
            // The checkout's settings were said with the rest, the image among them.
            return asked.preview();
        }
        for (final var each : asked.toAllow()) {
            notices.notice(Notice.said("setting        " + RepositorySettingsText.line(each)));
        }
        if (ports.request().dryRun()) {
            LaunchStep.say(
                    notices,
                    "settings       "
                            + asked.toAllow().size()
                            + " not allowed on this machine yet; a start asks first");
            return asked.preview();
        }
        if (!allowedImage(asked, asDeclared, repository, notices)) {
            return null;
        }
        LaunchStep.say(
                notices,
                "settings       allowed for "
                        + repository.name()
                        + " of "
                        + asDeclared.name()
                        + " on this machine");
        return ports.preview(asDeclared, repository);
    }

    /**
     * Asks once for the image lines and the view a repository's unsigned file adds that this
     * machine has not allowed, before the fetch or after it, when the fetch brought the file first.
     *
     * @param asked What was refused.
     * @param asDeclared The project as declared.
     * @param repository The repository.
     * @param notices Where it says what it asks and a refusal.
     * @return Whether a person allowed them; a refusal is said.
     */
    boolean allowedImage(
            final ImageChoice.NotAllowed asked,
            final Project asDeclared,
            final Repository repository,
            final StartNotices notices) {
        // What was said comes before the question about it.
        notices.flush();
        final Offer offer = ports.offer();
        if (offer == Offer.NOBODY
                || !offer.confirm(
                        "the "
                                + asked.origin()
                                + " asks for what this machine has not allowed: "
                                + String.join(
                                        "; ",
                                        asked.toAllow().stream()
                                                .map(RepositorySettingsText::line)
                                                .toList()),
                        "Allow them for "
                                + repository.name()
                                + " of "
                                + asDeclared.name()
                                + " on this machine?",
                        "",
                        true)) {
            ports.reasoned(List.of(String.valueOf(asked.getMessage())));
            TaskLaunch.warn(notices, StartLines.PREFIX + asked.getMessage());
            return false;
        }
        ports.allowImage(asked);
        return true;
    }
}
