package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.StringReader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.core.project.Parameters;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/** Tests {@link ValuesAndBranchSettling} alone, over a hand-built input and fake ports. */
class ValuesAndBranchSettlingTest {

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

    private static final Project WITH_HOST_SERVICES =
            ProjectReader.read(
                    new StringReader(
                            """
                            project:
                              name: "uc"
                              security_class: "guarded"
                            image:
                              from: "ubuntu:24.04"
                            egress:
                              host_services: [forge.example]
                            """),
                    "test");

    private static final Repository APP = new Repository("app", null, "");

    private final List<String> seen = new ArrayList<>();

    private boolean noGate;

    private boolean subagentsOk = true;

    private @Nullable String branchRefusal;

    private @Nullable String trailersRefusal;

    private @Nullable String branch = "task/t";

    private LaunchRequest request(final Map<String, Parameters.Given> parameters) {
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
                .parameters(parameters)
                .build();
    }

    private StepOutcome<ValuesSettled> settle(
            final Project project,
            final Map<String, Parameters.Given> parameters,
            final RecordedNotices notices) {
        return new ValuesAndBranchSettling(
                        new ValuesAndBranchSettling.Ports() {
                            @Override
                            public void values(final Map<String, Parameters.Given> values) {
                                seen.add("values " + values.keySet());
                            }

                            @Override
                            public Map<String, List<String>> trailers(
                                    final Project project, final Repository repository) {
                                if (trailersRefusal != null) {
                                    throw new ProjectException(trailersRefusal);
                                }
                                return Map.of("Task", List.of("t"));
                            }

                            @Override
                            public boolean subagentsSettled(
                                    final Project project, final StartNotices notices) {
                                notices.notice(Notice.said("subagents      none"));
                                return subagentsOk;
                            }

                            @Override
                            public @Nullable String branchRefusal(
                                    final Project project, final Repository repository) {
                                return branchRefusal;
                            }

                            @Override
                            public @Nullable String forgeBranch() {
                                return branch;
                            }
                        })
                .run(
                        new RepositorySettled(
                                request(parameters), project, Path.of("porelo.yml"), APP),
                        notices);
    }

    private static StartResult.Refused refusal(final StepOutcome<ValuesSettled> outcome) {
        assertThat(outcome).isInstanceOf(StepOutcome.Refused.class);
        return ((StepOutcome.Refused<ValuesSettled>) outcome).refusal();
    }

    @Test
    void saysTheSubagentsAndTheBranchAndKeepsTheTrailers() {
        final RecordedNotices notices = new RecordedNotices();

        final StepOutcome<ValuesSettled> outcome = settle(PROJECT, Map.of(), notices);

        assertThat(notices.lines).containsExactly("subagents      none", "branch         task/t");
        final ValuesSettled settled = ((StepOutcome.GoOn<ValuesSettled>) outcome).value();
        assertThat(settled.trailers()).containsEntry("Task", List.of("t"));
        assertThat(settled.forgeBranch()).isEqualTo("task/t");
        assertThat(seen).containsExactly("values []");
    }

    @Test
    void aValueNothingAllowsRefusesTheStartAndNothingIsSaid() {
        final RecordedNotices notices = new RecordedNotices();

        final StartResult.Refused refused =
                refusal(
                        settle(
                                PROJECT,
                                Map.of("nope", new Parameters.Given("a", "command line")),
                                notices));

        assertThat(refused.reason()).isEqualTo(StartRefusal.WRONG_USE);
        assertThat(refused.nothingCreated()).isTrue();
        assertThat(refused.detail()).hasSize(1);
        assertThat(notices.lines).isEmpty();
    }

    @Test
    void aTrailerNoValueFillsRefusesTheStartWithItsMessage() {
        trailersRefusal = "trailer marker";

        final StartResult.Refused refused =
                refusal(settle(PROJECT, Map.of(), new RecordedNotices()));

        assertThat(refused.reason()).isEqualTo(StartRefusal.WRONG_USE);
        assertThat(refused.detail()).containsExactly("trailer marker");
        assertThat(refused.nothingCreated()).isTrue();
    }

    @Test
    void aSubagentsRefusalIsPrintedByThePortAndRefusesWithoutLinesOfItsOwn() {
        subagentsOk = false;

        final StartResult.Refused refused =
                refusal(settle(PROJECT, Map.of(), new RecordedNotices()));

        assertThat(refused.reason()).isEqualTo(StartRefusal.WRONG_USE);
        assertThat(refused.detail()).isEmpty();
        assertThat(refused.nothingCreated()).isFalse();
    }

    @Test
    void aBranchTheForgeRefusesRefusesTheStartAndSaysNoBranchLine() {
        branchRefusal = "branch marker";
        final RecordedNotices notices = new RecordedNotices();

        final StartResult.Refused refused = refusal(settle(PROJECT, Map.of(), notices));

        assertThat(refused.reason()).isEqualTo(StartRefusal.WRONG_USE);
        assertThat(refused.detail()).containsExactly("branch marker");
        assertThat(notices.lines).noneMatch(line -> line.startsWith("branch"));
    }

    @Test
    void aStartWithoutAGateSettlesNoBranchAndASetOfHostServicesRefusesIt() {
        noGate = true;

        final StepOutcome<ValuesSettled> goes = settle(PROJECT, Map.of(), new RecordedNotices());
        final StartResult.Refused refused =
                refusal(settle(WITH_HOST_SERVICES, Map.of(), new RecordedNotices()));

        assertThat(((StepOutcome.GoOn<ValuesSettled>) goes).value().trailers())
                .as("the fake answers; the real port answers none for a task without a gate")
                .isNotEmpty();
        assertThat(refused.reason()).isEqualTo(StartRefusal.WRONG_USE);
        assertThat(refused.detail().getFirst())
                .startsWith("--no-gate: the project's host services (forge.example)")
                .endsWith("; start it with its gate");
    }
}
