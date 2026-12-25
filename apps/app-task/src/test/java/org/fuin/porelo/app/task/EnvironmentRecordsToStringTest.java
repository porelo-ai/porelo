package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.agent.api.InstalledAgents;
import org.fuin.porelo.app.taskstate.TaskWiring;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.gate.review.TaskParts;
import org.fuin.porelo.runtime.ImageLayers;
import org.fuin.porelo.wire.TaskMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests that the records a start's steps pass on never print a value of the container's
 * environment, which holds the phantom token the broker gave, in their text form.
 */
class EnvironmentRecordsToStringTest {

    private static final String KEY = "PORELO_TOKEN_FORGE";

    private static final String MARKER = "marker-value";

    @TempDir Path dir;

    private static BrokerWired wired() {
        return new BrokerWired(
                new TaskWiring(null, 0, null),
                Map.of(KEY, MARKER),
                null,
                List.of("example.org"),
                Map.of(),
                null,
                null,
                List.of());
    }

    @Test
    void theWiringAStartsBrokerMadeNamesTheEnvironmentsKeysAndNeverItsValues() {
        final String text = wired().toString();

        assertThat(text).contains(KEY).doesNotContain(MARKER);
    }

    @Test
    void whatSettlingTheEnvironmentReadsNamesTheEnvironmentsKeysAndNeverItsValues() {
        final Project project = AgentSideFixture.project("");
        final LaunchRequest request = AgentSideFixture.request(TaskMode.AGENT, Map.of(), false);
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            final String text =
                    new EnvironmentAsked(
                                    installed,
                                    project,
                                    StepWorld.CONTAINER,
                                    request,
                                    TaskParts.ownWork(),
                                    Map.of(),
                                    wired())
                            .toString();

            assertThat(text).contains(KEY).doesNotContain(MARKER);
        }
    }

    @Test
    void whatCreatingTheContainerReadsNamesTheEnvironmentsKeysAndNeverItsValues() {
        final String text =
                new ContainerAsked(
                                AgentSideFixture.project(""),
                                AgentSideFixture.APP,
                                StepWorld.CONTAINER,
                                null,
                                null,
                                AgentSideFixture.request(TaskMode.AGENT, Map.of(), false),
                                TaskParts.ownWork(),
                                AgentSideFixture.APP,
                                "abc123",
                                Map.of(),
                                new ImageLayers(List.of("RUN echo marker"), List.of()),
                                wired(),
                                new PrintWriter(new StringWriter()))
                        .toString();

        assertThat(text).contains(KEY).doesNotContain(MARKER);
    }

    @Test
    void whatKeepingATaskForARebootReadsNamesWhetherATokenIsSetAndNeverItsValue() {
        final String set = new RebootToKeep(MARKER).toString();
        final String none = new RebootToKeep(null).toString();

        assertThat(set).contains("set").doesNotContain(MARKER);
        assertThat(none).contains("none").doesNotContain(MARKER);
    }

    @Test
    void theAddressesOfATasksRepositoriesAreNamedAndNeverPrinted() {
        final String text =
                new EnvironmentSettled(
                                new CredentialWiring.RepositoryPlumbing(
                                        Map.of("corp", "http://127.0.0.1:1/" + MARKER + "/corp/"),
                                        Map.of(KEY, "http://127.0.0.1:1/" + MARKER + "/corp/")))
                        .toString();

        assertThat(text).contains("corp").doesNotContain(MARKER);
    }
}
