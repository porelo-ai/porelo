package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.agent.api.InstalledAgents;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.gate.review.TaskParts;
import org.fuin.porelo.wire.TaskMode;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests {@link Enrolling} alone, over fake ports, an account in a temporary directory and the
 * clean-up a start takes back with: what a start that goes on records, what each refusal answers
 * and what the clean-up is left to take back.
 */
class EnrollingTest {

    private static final String PROJECT = "uc";

    @TempDir Path dir;

    private final List<String> seen = new ArrayList<>();

    private StepWorld world;

    private Enrolling.@Nullable Unreachable unreachable;

    private Enrolling.Reading reading = new Enrolling.Reading(false, List.of("app"), false);

    private final List<StartResult.Refused> cleanedUpAfter = new ArrayList<>();

    private StepOutcome<Enrolled> run(
            final InstalledAgents installed,
            final LaunchRequest request,
            final TaskParts parts,
            final @Nullable String callerKey,
            final CallerKeyClaims.@Nullable Held claim,
            final @Nullable TaskWorkspace workspace)
            throws IOException {
        final Project project = AgentSideFixture.project("");
        final Enrolling.Ports ports =
                new Enrolling.Ports() {
                    @Override
                    public void enrolling() {
                        seen.add("enrolling");
                    }

                    @Override
                    public Enrolling.@Nullable Unreachable enroll(
                            final Project given,
                            final String container,
                            final @Nullable String conversation,
                            final @Nullable String agent) {
                        seen.add(
                                "enroll "
                                        + given.name()
                                        + " "
                                        + container
                                        + " "
                                        + conversation
                                        + " "
                                        + agent);
                        return unreachable;
                    }

                    @Override
                    public void enrolledIn(final Project given, final boolean inConversations) {
                        seen.add("enrolledIn " + inConversations);
                        world.flags.enrolledIn = given;
                        world.flags.enrolledInConversations = inConversations;
                    }

                    @Override
                    public void callerKeyMade() {
                        seen.add("callerKeyMade");
                    }

                    @Override
                    public void recordedPlace(final @Nullable RunPlace place) {
                        seen.add("place " + (place == null ? "none" : place.name()));
                    }

                    @Override
                    public void recordStartingBranch(final Path state, final TaskWorkspace given) {
                        seen.add("branch");
                    }

                    @Override
                    public Enrolling.Reading read(
                            final Project given,
                            final Repository repository,
                            final String container,
                            final boolean readOnly) {
                        seen.add("read " + repository.name() + " " + readOnly);
                        return reading;
                    }

                    @Override
                    public StartResult cleanedUpAfter(final StartResult.Refused refused) {
                        seen.add("cleaned up");
                        cleanedUpAfter.add(refused);
                        world.cleanup.cleanUp(
                                StepWorld.CONTAINER, refused.exitCode(), false, world.notices);
                        return refused;
                    }
                };
        return new Enrolling(
                        world.context,
                        world.steps,
                        AgentSideFixture.selection(installed, request, false),
                        ports)
                .run(
                        new EnrollingAsked(
                                new AgentsOpen(
                                        AgentSideFixture.settled(request, project), installed),
                                StepWorld.CONTAINER,
                                workspace,
                                parts,
                                callerKey,
                                null,
                                claim,
                                null,
                                AgentSideFixture.APP),
                        world.notices);
    }

    private StepOutcome<Enrolled> run(final InstalledAgents installed, final LaunchRequest request)
            throws IOException {
        return run(installed, request, TaskParts.ownWork(), null, null, null);
    }

    private Path state() {
        return world.context.paths().tasks().containerState(StepWorld.CONTAINER);
    }

    private LaunchRequest request() {
        return AgentSideFixture.request(TaskMode.AGENT, Map.of(), false).toBuilder()
                .conversation("plan-1")
                .build();
    }

    @Test
    void aTaskWithAGateIsEnrolledAndRecordedInTheOrderTheCleanUpNeeds() throws IOException {
        world = new StepWorld(dir);
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            final StepOutcome<Enrolled> outcome =
                    run(installed, request(), TaskParts.ownWork(), "key-1", null, null);

            assertThat(outcome).isInstanceOf(StepOutcome.GoOn.class);
            assertThat(((StepOutcome.GoOn<Enrolled>) outcome).value().selected().name())
                    .isEqualTo("agent-a");
        }
        assertThat(seen)
                .as("began to enroll before the conversations were asked, then enrolled")
                .containsExactly(
                        "enrolling",
                        "enroll uc " + StepWorld.CONTAINER + " plan-1 agent-a",
                        "enrolledIn true",
                        "place t");
        assertThat(world.flags.enrolledIn).isNotNull();
        assertThat(state().resolve("caller-key")).hasContent("key-1");
        assertThat(RunPlace.recordedPlace(world.context, StepWorld.CONTAINER)).isNotNull();
        assertThat(world.progress).as("the image is next").endsWith("IMAGE STARTED");
        assertThat(world.notices.lines).isEmpty();
    }

    @Test
    void aTaskAnotherTaskStartedTakesPartInNoConversationAndSaysSo() throws IOException {
        world = new StepWorld(dir);
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            run(installed, request(), TaskParts.anothersWork(List.of()), null, null, null);
        }
        assertThat(seen).contains("enrolledIn false");
        assertThat(world.flags.enrolledInConversations).isFalse();
    }

    @Test
    void aStartThatNamesNoConversationLeavesNoAccountToRetire() throws IOException {
        world = new StepWorld(dir);
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            run(installed, request().toBuilder().conversation(null).build());
        }
        assertThat(seen).contains("enrolledIn false");
    }

    @Test
    void aTaskWithoutAGateHasNoPlaceAtAll() throws IOException {
        world = new StepWorld(dir);
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            run(
                    installed,
                    request().toBuilder().noGate(true).build(),
                    TaskParts.withoutGate(false, false),
                    null,
                    null,
                    null);
        }
        assertThat(seen).contains("place none");
        assertThat(RunPlace.recordedPlace(world.context, StepWorld.CONTAINER)).isNull();
    }

    @Test
    void aMadeCallerKeyIsKeptAndItsClaimMadeGood() throws IOException {
        world = new StepWorld(dir);
        final CallerKeyClaims.Held claim =
                new CallerKeyClaims(world.context).claim(PROJECT, "key-2", StepWorld.CONTAINER);
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            run(installed, request(), TaskParts.ownWork(), "key-2", claim, null);
        }
        assertThat(seen).containsSubsequence("enrolledIn true", "callerKeyMade");
        assertThat(state().resolve("caller-key")).hasContent("key-2");
    }

    @Test
    void aVaultThatIsNeededRefusesBeforeEnrollmentAndLeavesNothingToTakeBack() throws IOException {
        world = new StepWorld(dir);
        unreachable = new Enrolling.Unreachable(true, "the vault is shut");
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            final StartResult.Refused refused = AgentSideFixture.refusal(run(installed, request()));

            assertThat(refused.reason()).isEqualTo(StartRefusal.VAULT_NEEDED);
            assertThat(refused.detail()).containsExactly("the vault is shut");
            assertThat(refused.nothingCreated()).isTrue();
        }
        assertThat(seen).startsWith("enrolling").doesNotContain("enrolledIn true");
        assertThat(state()).as("nothing was written").doesNotExist();

        world.takeBack();

        assertThat(world.flags.enrolledIn).as("refused before it joined anything").isNull();
        assertThat(world.flags.forgotten).containsExactly(true);
        assertThat(world.podmanCommands()).isEmpty();
    }

    @Test
    void conversationsThatCannotBeReachedRefuseWithTheirOwnReason() throws IOException {
        world = new StepWorld(dir);
        unreachable = new Enrolling.Unreachable(false, "the server did not answer");
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            final StartResult.Refused refused = AgentSideFixture.refusal(run(installed, request()));

            assertThat(refused.reason()).isEqualTo(StartRefusal.CONVERSATIONS_UNREACHABLE);
            assertThat(refused.detail()).containsExactly("the server did not answer");
        }
    }

    @Test
    void aConversationWhoseFeatureIsBeingTakenOutRefusesSayingSo() throws IOException {
        world = new StepWorld(dir);
        unreachable =
                new Enrolling.Unreachable(
                        false, "the installation's matrix is being taken out", true);
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            final StartResult.Refused refused = AgentSideFixture.refusal(run(installed, request()));

            assertThat(refused.reason()).isEqualTo(StartRefusal.CONVERSATION_BEING_TAKEN_OUT);
            assertThat(refused.reason().exitCode()).isEqualTo(75);
            assertThat(refused.detail())
                    .containsExactly("the installation's matrix is being taken out");
        }
    }

    @Test
    void aTaskThatReadsIsReadIntoItsDirectoryBeforeTheImage() throws IOException {
        world = new StepWorld(dir);
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            final StepOutcome<Enrolled> outcome =
                    run(installed, request().toBuilder().readOnly(true).build());

            assertThat(outcome).isInstanceOf(StepOutcome.GoOn.class);
        }
        assertThat(seen).contains("read app true");
        assertThat(world.progress).containsSubsequence("WORKSPACE STARTED", "IMAGE STARTED");
    }

    @Test
    void secretsFoundWhileReadingEndTheStartAfterTheCleanUpTookBackWhatItMade() throws IOException {
        world = new StepWorld(dir);
        reading = new Enrolling.Reading(true, List.of("app"), false);
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            final StepOutcome<Enrolled> outcome =
                    run(installed, request().toBuilder().readOnly(true).build());

            assertThat(outcome).isInstanceOf(StepOutcome.Ended.class);
            final StartResult.Refused refused =
                    (StartResult.Refused) ((StepOutcome.Ended<Enrolled>) outcome).result();
            assertThat(refused.reason()).isEqualTo(StartRefusal.SECRETS_FOUND);
            assertThat(refused.detail()).isEmpty();
            assertThat(refused.nothingCreated()).isFalse();
        }
        assertThat(seen).endsWith("cleaned up");
        assertThat(world.flags.forgotten)
                .as("what it made, its state with it, is gone again")
                .containsExactly(true);
        assertThat(state()).doesNotExist();
        assertThat(world.progress).doesNotContain("IMAGE STARTED");
        assertThat(world.podmanCommands()).isEmpty();
    }

    @Test
    void nothingReadableRefusesNamingTheRepositoryItWasToRead() throws IOException {
        world = new StepWorld(dir);
        reading = new Enrolling.Reading(false, List.of(), false);
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            final StepOutcome<Enrolled> outcome =
                    run(installed, request().toBuilder().readOnly(true).build());

            final StartResult.Refused refused =
                    (StartResult.Refused) ((StepOutcome.Ended<Enrolled>) outcome).result();
            assertThat(refused.reason()).isEqualTo(StartRefusal.NOTHING_TO_READ);
            assertThat(refused.nothingCreated()).isTrue();
            assertThat(refused.detail())
                    .containsExactly(
                            "repository 'app' could not be read here, so this task would have nothing"
                                    + " to read; fix what is said above and start again");
        }
        assertThat(state()).doesNotExist();
    }

    @Test
    void nothingReadableOfAWholeProjectNamesTheProject() throws IOException {
        world = new StepWorld(dir);
        reading = new Enrolling.Reading(false, List.of(), false);
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            final StepOutcome<Enrolled> outcome =
                    run(installed, AgentSideFixture.request(TaskMode.AGENT, Map.of(), true));

            final StartResult.Refused refused =
                    (StartResult.Refused) ((StepOutcome.Ended<Enrolled>) outcome).result();
            assertThat(refused.detail())
                    .containsExactly(
                            "no repository of 'uc' could be read here, so this task would have"
                                    + " nothing to read; fix what is said above and start again");
        }
        assertThat(Files.exists(state())).isFalse();
    }

    // Harm: without a network no assistant comes up at all.
    @Test
    void aStartWhoseHostsDoNotAnswerGoesOnWithNothingToRead() throws IOException {
        world = new StepWorld(dir);
        reading = new Enrolling.Reading(false, List.of(), true);
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            assertThat(run(installed, AgentSideFixture.request(TaskMode.AGENT, Map.of(), true)))
                    .isInstanceOf(StepOutcome.GoOn.class);
        }
        assertThat(world.progress).contains("IMAGE STARTED");
    }
}
