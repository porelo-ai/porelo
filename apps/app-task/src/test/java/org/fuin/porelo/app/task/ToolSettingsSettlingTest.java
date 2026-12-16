package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.StringReader;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.fuin.porelo.app.model.PackagesNeed;
import org.fuin.porelo.core.credential.CredentialException;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.junit.jupiter.api.Test;

/** Tests {@link ToolSettingsSettling} alone, over a hand-built input and fake ports. */
class ToolSettingsSettlingTest {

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

    private boolean unreadable;

    private ToolSettings.Answer answer = new ToolSettings.Answer.Files(List.of());

    private StepOutcome<ToolsSettled> settle() {
        return new ToolSettingsSettling(
                        new ToolSettingsSettling.Ports() {
                            @Override
                            public List<PackagesNeed.Resolved> readBy(final Project project) {
                                if (unreadable) {
                                    throw new CredentialException("vault marker");
                                }
                                return List.of();
                            }

                            @Override
                            public ToolSettings.Answer ask(
                                    final Project project, final Set<String> brokered) {
                                return answer;
                            }
                        })
                .run(
                        new RepositorySettled(
                                LaunchRequest.builder()
                                        .task("t")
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
                                        .build(),
                                PROJECT,
                                Path.of("porelo.yml"),
                                new Repository("app", null, "")),
                        new RecordedNotices());
    }

    @Test
    void aProjectWithoutToolRepositoriesGoesOnWithNothingToPlace() {
        final ToolsSettled settled = ((StepOutcome.GoOn<ToolsSettled>) settle()).value();

        assertThat(settled.readBy()).isEmpty();
        assertThat(settled.files()).isEmpty();
    }

    @Test
    void credentialsThatCannotBeReadRefuseTheStartAndNameWhy() {
        unreadable = true;

        final StartResult.Refused refused =
                ((StepOutcome.Refused<ToolsSettled>) settle()).refusal();

        assertThat(refused.reason()).isEqualTo(StartRefusal.TOOL_SETTINGS_REFUSED);
        assertThat(refused.nothingCreated()).isTrue();
        assertThat(refused.detail())
                .containsExactly(
                        "the credentials this machine records cannot be read, so the project's"
                                + " tool repositories cannot be matched to one: vault marker");
    }

    @Test
    void anAdapterThatRefusesTheToolSettingsRefusesTheStartWithItsReason() {
        answer = new ToolSettings.Answer.Refused("adapter marker");

        final StartResult.Refused refused =
                ((StepOutcome.Refused<ToolsSettled>) settle()).refusal();

        assertThat(refused.reason()).isEqualTo(StartRefusal.TOOL_SETTINGS_REFUSED);
        assertThat(refused.detail()).containsExactly("adapter marker");
        assertThat(refused.nothingCreated()).isTrue();
    }
}
