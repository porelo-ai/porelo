package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.wire.TaskMode;
import org.junit.jupiter.api.Test;

/** Tests {@link CredentialNameCheck} alone, over a hand-built input. */
class CredentialNameCheckTest {

    private static final String DECLARED =
            """
            credentials:
              forge: "forge-a"
            """;

    private static StepOutcome<CredentialsNamed> run(
            final String declared, final Map<String, String> added) {
        final LaunchRequest request = AgentSideFixture.request(TaskMode.AGENT, added, false);
        return new CredentialNameCheck()
                .run(
                        AgentSideFixture.settled(request, AgentSideFixture.project(declared)),
                        new RecordedNotices());
    }

    @Test
    void theRunsCredentialsAreAddedToTheProjectsInTheOrderNamed() {
        final Map<String, String> added = new LinkedHashMap<>();
        added.put("npm", "registry");
        added.put("forge", "forge-a");

        final StepOutcome<CredentialsNamed> outcome = run(DECLARED, added);

        assertThat(outcome).isInstanceOf(StepOutcome.GoOn.class);
        assertThat(((StepOutcome.GoOn<CredentialsNamed>) outcome).value().declaredOrAdded())
                .containsExactly(Map.entry("forge", "forge-a"), Map.entry("npm", "registry"));
    }

    @Test
    void aRunThatPointsAProjectCredentialElsewhereRefusesAndSaysNothingWasMadeNothingOf() {
        final StartResult.Refused refused =
                AgentSideFixture.refusal(run(DECLARED, Map.of("forge", "forge-b")));

        assertThat(refused.reason()).isEqualTo(StartRefusal.PROJECT_REFUSED);
        assertThat(refused.detail())
                .isEqualTo(
                        List.of(
                                "the project already names credential 'forge' for 'forge-a'; a run"
                                        + " adds credentials and cannot point one of the project's"
                                        + " elsewhere"));
        assertThat(refused.nothingCreated()).isFalse();
    }

    @Test
    void aNameThatIsNoCredentialNameRefusesWithTheReasonAfterTheFirstLine() {
        final StartResult.Refused refused =
                AgentSideFixture.refusal(run("", Map.of("Bad Name", "x")));

        assertThat(refused.reason()).isEqualTo(StartRefusal.PROJECT_REFUSED);
        assertThat(refused.detail()).hasSize(1);
        assertThat(refused.detail().get(0)).startsWith("the run names 'Bad Name', which is no");
        assertThat(refused.nothingCreated()).isTrue();
    }
}
