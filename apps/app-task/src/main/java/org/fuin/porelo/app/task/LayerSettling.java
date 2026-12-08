package org.fuin.porelo.app.task;

import java.util.List;
import org.fuin.porelo.agent.api.AgentException;
import org.fuin.porelo.agent.api.InstalledAgent;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.runtime.CommitHook;
import org.fuin.porelo.runtime.ImageLayers;
import org.jspecify.annotations.Nullable;

/**
 * Settles the layers the task's image is built from: the agent's, then the chosen image's.
 *
 * <p>The project's go last so they can rely on the agent already being installed - which is the
 * usual reason for having them at all. Nothing outside memory is written here, so nothing is
 * undone.
 */
final class LayerSettling implements LaunchStep<LayersToSettle, LayersSettled> {

    /** What the step takes from the launch. */
    interface Ports {

        /**
         * Returns the agent the task runs.
         *
         * @return The agent, or {@code null} for a task without one.
         */
        @Nullable InstalledAgent agent();

        /**
         * Stages what the agent brings to the image.
         *
         * @param agent The agent.
         * @param project The project.
         * @param notices Where the staging says what it does.
         * @return The lines it adds.
         * @throws AgentException When the agent cannot be staged.
         */
        List<String> staged(InstalledAgent agent, Project project, NoticeWriter notices);
    }

    private final Ports ports;

    /**
     * Creates the step.
     *
     * @param ports What it takes from the launch.
     */
    LayerSettling(final Ports ports) {
        this.ports = ports;
    }

    /** {@inheritDoc} */
    @Override
    public StepOutcome<LayersSettled> run(final LayersToSettle input, final StartNotices notices) {
        try {
            return new StepOutcome.GoOn<>(
                    new LayersSettled(layers(input.project(), input.image(), notices)));
        } catch (AgentException ex) {
            return new StepOutcome.Refused<>(
                    new StartResult.Refused(
                            StartRefusal.AGENT_UNAVAILABLE,
                            List.of(String.valueOf(ex.getMessage())),
                            false));
        }
    }

    private ImageLayers layers(
            final Project project,
            final org.fuin.porelo.app.model.ImageChoice image,
            final StartNotices notices) {
        ImageLayers layers = ImageLayers.none();
        final InstalledAgent agent = ports.agent();
        if (agent != null) {
            notices.notice(
                    Notice.said(
                            "agent     "
                                    + agent.name()
                                    + " "
                                    + (agent.definition().version() == null
                                            ? ""
                                            : agent.definition().version())));
            // The definition's own layers, so each artifact is fetched on its owner's side of the
            // user switch: a root one before the root steps, the agent's after it.
            final org.fuin.porelo.agent.api.ImageLayer own = agent.definition().imageLayer();
            layers = layers.and(own.asRoot(), own.asAgent());
            final NoticeWriter staging = NoticeWriter.of(notices, Notice.Stream.OUT);
            try {
                layers = layers.and(ports.staged(agent, project, staging), List.of());
            } finally {
                staging.flush();
            }
            // Porelo's one commit hook, running the command the agent names for its trailers.
            layers =
                    layers.and(
                            CommitHook.layer(agent.definition().commitTrailerArguments()),
                            List.of());
            // Resolved after every layer, the project's too, as the start will find it.
            layers = layers.pinning(agent.definition().binary());
        }
        if (!project.imageSnippetLines().isEmpty()) {
            notices.notice(
                    Notice.said(
                            "snippet   "
                                    + project.imageSnippetLines().size()
                                    + " lines from "
                                    + (image.snippetFrom() == null
                                            ? "the image environment"
                                            : image.snippetFrom())));
            layers = layers.and(project.imageSnippetLines(), List.of());
        }
        return layers.recording(ImageRecording.of(project, image, agent));
    }
}
