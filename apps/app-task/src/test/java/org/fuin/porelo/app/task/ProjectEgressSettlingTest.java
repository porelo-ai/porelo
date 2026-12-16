package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.StringReader;
import java.nio.file.Path;
import java.util.Map;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.shield.EgressSetException;
import org.junit.jupiter.api.Test;

/** Tests {@link ProjectEgressSettling} alone, over a hand-built input and a fake port. */
class ProjectEgressSettlingTest {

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

    private static RepositorySettled input() {
        return new RepositorySettled(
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
                new Repository("app", null, ""));
    }

    @Test
    void keepsWhereEachThingTheProjectLetsTheTaskReachComesFrom() {
        final StepOutcome<EgressSettled> outcome =
                new ProjectEgressSettling(project -> Map.of("example.org", "the project"))
                        .run(input(), new RecordedNotices());

        assertThat(((StepOutcome.GoOn<EgressSettled>) outcome).value().projectOrigins())
                .containsExactly(Map.entry("example.org", "the project"));
    }

    @Test
    void aSetTheProjectNamesAndNoneHasRefusesTheStartAsAProjectMistake() {
        final StepOutcome<EgressSettled> outcome =
                new ProjectEgressSettling(
                                project -> {
                                    throw new EgressSetException("set marker");
                                })
                        .run(input(), new RecordedNotices());

        final StartResult.Refused refused =
                ((StepOutcome.Refused<EgressSettled>) outcome).refusal();
        assertThat(refused.reason()).isEqualTo(StartRefusal.PROJECT_REFUSED);
        assertThat(refused.detail()).containsExactly("set marker");
        assertThat(refused.nothingCreated()).isFalse();
    }
}
