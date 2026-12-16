package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.StringReader;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.agent.api.AgentException;
import org.fuin.porelo.agent.api.InstalledAgent;
import org.fuin.porelo.app.model.ImageChoice;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/** Tests {@link LayerSettling} alone, over a hand-built input and fake ports. */
class LayerSettlingTest {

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

    private static final ImageChoice IMAGE =
            new ImageChoice(
                    "ubuntu:24.04", "the project", null, null, List.of(), Map.of(), Map.of());

    private @Nullable String unavailable;

    private StepOutcome<LayersSettled> settle(
            final Project project, final RecordedNotices notices) {
        return new LayerSettling(
                        new LayerSettling.Ports() {
                            @Override
                            public @Nullable InstalledAgent agent() {
                                if (unavailable != null) {
                                    throw new AgentException(unavailable);
                                }
                                return null;
                            }

                            @Override
                            public List<String> staged(
                                    final InstalledAgent agent,
                                    final Project staged,
                                    final NoticeWriter writer) {
                                throw new AssertionError("no agent to stage");
                            }
                        })
                .run(new LayersToSettle(project, IMAGE), notices);
    }

    @Test
    void aTaskWithoutAnAgentOrLayersSettlesNoLayersAndSaysNothing() {
        final RecordedNotices notices = new RecordedNotices();

        final StepOutcome<LayersSettled> outcome = settle(PROJECT, notices);

        assertThat(outcome).isInstanceOf(StepOutcome.GoOn.class);
        assertThat(notices.lines).isEmpty();
    }

    @Test
    void theProjectsImageLinesAreSaidWithWhereTheyCameFrom() {
        final RecordedNotices notices = new RecordedNotices();

        final StepOutcome<LayersSettled> outcome =
                settle(
                        PROJECT.forImage("ubuntu:24.04", "RUN echo marker\nRUN echo second", null),
                        notices);

        assertThat(outcome).isInstanceOf(StepOutcome.GoOn.class);
        assertThat(notices.lines).containsExactly("snippet   2 lines from the image environment");
    }

    @Test
    void anAgentThatCannotBeUsedRefusesTheStartAndSaysWhy() {
        unavailable = "agent marker is unavailable";

        final StepOutcome<LayersSettled> outcome = settle(PROJECT, new RecordedNotices());

        assertThat(outcome).isInstanceOf(StepOutcome.Refused.class);
        final StartResult.Refused refused =
                ((StepOutcome.Refused<LayersSettled>) outcome).refusal();
        assertThat(refused.reason()).isEqualTo(StartRefusal.AGENT_UNAVAILABLE);
        assertThat(refused.nothingCreated()).isFalse();
        assertThat(refused.detail()).containsExactly("agent marker is unavailable");
    }
}
