package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.agent.api.InstalledAgent;
import org.fuin.porelo.app.base.Destination;
import org.fuin.porelo.app.certify.TaskCertification;
import org.fuin.porelo.app.taskstate.StartSpec;
import org.fuin.porelo.app.taskstate.TaskWiring;
import org.fuin.porelo.core.project.Egress;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.gate.GateMode;
import org.fuin.porelo.gate.GitGate;
import org.fuin.porelo.gate.review.TaskParts;
import org.fuin.porelo.runtime.ImageLayers;
import org.fuin.porelo.wire.TaskMode;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests {@link ContainerCreation} alone, over fake ports and the clean-up a start takes back with:
 * what is written and spent before the container, what each refusal stops and what the clean-up is
 * asked to take back when the container's creation fails.
 *
 * <p>The fake port hands the clean-up the container's id itself, as the launch's wiring does by
 * giving the runner {@code cleanup::created}; that wiring is not reached here, so these tests pin
 * the step and {@link LaunchCleanup} alone.
 */
class ContainerCreationTest {

    private static final Destination FORGE_A =
            new Destination(
                    "forge-a", "Forge A", "https://forge-a.example", "Authorization", "", null);

    @TempDir Path dir;

    private final List<String> seen = new ArrayList<>();

    private final List<StartSpec> started = new ArrayList<>();

    private final List<String> credentialsGiven = new ArrayList<>();

    private final List<String> profileRefs = new ArrayList<>();

    private final List<String> profileViews = new ArrayList<>();

    /** What the task's resolver and proxy were started with. */
    private final List<NetworkServices.Names> names = new ArrayList<>();

    private StepWorld world;

    private boolean host;

    private boolean uncertifiedAgreed;

    private boolean drawn;

    private ProjectCertifiers.Answer certifying = new ProjectCertifiers.Answer.Listed(List.of());

    private @Nullable String heldNow;

    private @Nullable RuntimeException profileFails;

    private @Nullable RuntimeException stockRefuses;

    private @Nullable RuntimeException startFails;

    private boolean createdBeforeFailing;

    private Project project = AgentSideFixture.project("");

    private final List<Project> reachableProjects = new ArrayList<>();

    private final List<List<String>> reachableHostServices = new ArrayList<>();

    private ContainerAsked asked(
            final LaunchRequest request,
            final @Nullable TaskWorkspace workspace,
            final TaskParts parts,
            final Map<String, Destination> extras,
            final Map<String, String> environment,
            final CredentialWiring.@Nullable CredentialPlumbing plumbing) {
        return new ContainerAsked(
                project,
                AgentSideFixture.APP,
                StepWorld.CONTAINER,
                workspace,
                null,
                request,
                parts,
                AgentSideFixture.APP,
                "abc123",
                extras,
                new ImageLayers(List.of("RUN echo marker"), List.of()),
                new BrokerWired(
                        new TaskWiring(null, 0, null),
                        environment,
                        null,
                        List.of("example.org"),
                        Map.of(),
                        null,
                        plumbing,
                        List.of()),
                new PrintWriter(new StringWriter()));
    }

    private StepOutcome<ContainerStarted> run(final ContainerAsked input) throws IOException {
        final ContainerCreation.Ports ports =
                new ContainerCreation.Ports() {
                    @Override
                    public ProjectCertifiers.Answer certifying(final Project project) {
                        seen.add("certifiers");
                        return certifying;
                    }

                    @Override
                    public boolean drawn() {
                        return drawn;
                    }

                    @Override
                    public TaskCertification.Issued takenFromStock(final Project project) {
                        seen.add("taken from stock");
                        throw stockRefuses;
                    }

                    @Override
                    public TaskCertification.@Nullable Issued certifyAtStart(
                            final Project project, final List<String> certifiers) {
                        seen.add("certify");
                        return null;
                    }

                    @Override
                    public boolean hostPresent() {
                        return host;
                    }

                    @Override
                    public boolean startsUncertified(final StartNotices notices) {
                        seen.add("asked about uncertified");
                        return uncertifiedAgreed;
                    }

                    @Override
                    public void reportReachable(
                            final Project given,
                            final List<String> hostServices,
                            final Map<String, String> origins,
                            final Map<String, String> refusals,
                            final PrintWriter out) {
                        seen.add("reachable");
                        reachableProjects.add(given);
                        reachableHostServices.add(hostServices);
                    }

                    @Override
                    public TaskWiring networkServices(
                            final NetworkServices.Names asked, final TaskWiring wiring) {
                        seen.add("network services");
                        names.add(asked);
                        return wiring;
                    }

                    @Override
                    public @Nullable String heldNow() {
                        seen.add("held now");
                        return heldNow;
                    }

                    @Override
                    public org.fuin.porelo.app.taskstate.TaskRunner.StartGate startGate() {
                        return org.fuin.porelo.app.taskstate.TaskRunner.StartGate.OPEN;
                    }

                    @Override
                    public void writeProfile(
                            final String container,
                            final @Nullable InstalledAgent selected,
                            final @Nullable String taskRef,
                            final org.fuin.porelo.wire.@Nullable ViewKind view,
                            final StartNotices notices) {
                        seen.add("profile");
                        profileViews.add(String.valueOf(view));
                        profileRefs.add(String.valueOf(taskRef));
                        if (profileFails != null) {
                            throw profileFails;
                        }
                    }

                    @Override
                    public void spendDrawn() {
                        seen.add("spend");
                    }

                    @Override
                    public void start(final StartSpec spec) {
                        seen.add("start");
                        started.add(spec);
                        if (createdBeforeFailing) {
                            world.cleanup.created(StepWorld.MADE);
                        }
                        if (startFails != null) {
                            throw startFails;
                        }
                    }

                    @Override
                    public StartSpec.@Nullable Exchange exchange() {
                        return null;
                    }

                    @Override
                    public void heldNothing(final String container) {
                        seen.add("held nothing");
                    }

                    @Override
                    public void credentialGiven(
                            final String project, final String container, final String text) {
                        credentialsGiven.add(text);
                    }
                };
        return new ContainerCreation(world.steps, ports).run(input, world.notices);
    }

    private LaunchRequest request() {
        return AgentSideFixture.request(TaskMode.AGENT, Map.of(), false);
    }

    private TaskWorkspace workspace() {
        final TaskWorkspace workspace =
                TaskWorkspace.gated(
                        new GitGate(
                                world.runner,
                                dir.resolve("mirror.git"),
                                GateMode.GATEKEEPING,
                                null),
                        "127.0.0.1");
        workspace.listensOn(41234);
        return workspace;
    }

    @Test
    void theProfileIsWrittenThenTheKeySpentThenTheContainerStartedInThatOrder() throws IOException {
        world = new StepWorld(dir);
        final Map<String, String> environment = new LinkedHashMap<>();
        environment.put("A", "1");

        final StepOutcome<ContainerStarted> outcome =
                run(asked(request(), null, TaskParts.ownWork(), Map.of(), environment, null));

        assertThat(outcome).isEqualTo(new StepOutcome.GoOn<>(new ContainerStarted(null)));
        assertThat(seen)
                .as("its resolver and proxy are up before its container is made")
                .containsExactly(
                        "reachable", "held now", "profile", "spend", "network services", "start");
        assertThat(names)
                .singleElement()
                .satisfies(given -> assertThat(given.allowed()).containsExactly("example.org"));
        assertThat(started)
                .singleElement()
                .satisfies(
                        spec -> {
                            assertThat(spec.container()).isEqualTo(StepWorld.CONTAINER);
                            assertThat(spec.environment()).containsEntry("A", "1");
                            assertThat(spec.allowedDomains()).containsExactly("example.org");
                            assertThat(spec.commit()).isEqualTo("abc123");
                        });
        assertThat(credentialsGiven).isEmpty();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"false, SCREEN", "true, BROWSER"})
    void aTaskWithAViewFindsItsScreenInItsOwnEnvironmentAndRecordsIt(
            final boolean browser, final String recorded) throws IOException {
        world = new StepWorld(dir);
        project = project.toBuilder().view(new org.fuin.porelo.core.project.View(browser)).build();

        run(asked(request(), null, TaskParts.ownWork(), Map.of(), new LinkedHashMap<>(), null));

        assertThat(started.getFirst().environment())
                .as("the container's own, so every session and every run in it has it")
                .containsEntry("DISPLAY", org.fuin.porelo.runtime.ViewScreen.DISPLAY);
        assertThat(profileViews).containsExactly(recorded);
    }

    @Test
    void aTaskWithoutAViewIsToldOfNoScreen() throws IOException {
        world = new StepWorld(dir);

        run(asked(request(), null, TaskParts.ownWork(), Map.of(), new LinkedHashMap<>(), null));

        assertThat(started.getFirst().environment()).doesNotContainKey("DISPLAY");
        assertThat(profileViews).containsExactly("null");
    }

    /** Without this a person believes a task's commits are signed when they are not. */
    @Test
    void aStartThatNobodyCertifiesSaysWhy() throws IOException {
        for (final ProjectCertifiers.Answer answer :
                List.of(
                        new ProjectCertifiers.Answer.Nobody(false, "the reason"),
                        new ProjectCertifiers.Answer.Own("ssh-ed25519 AAAA"))) {
            world = new StepWorld(dir);
            certifying = answer;

            run(
                    asked(
                            request(),
                            workspace(),
                            TaskParts.ownWork(),
                            Map.of(),
                            new LinkedHashMap<>(),
                            null));

            assertThat(world.notices.lines)
                    .anyMatch(line -> line.contains("starts without a certificate"));
        }
    }

    @Test
    void aGatedTaskGetsItsWorkspaceEnvironmentAndItsRefIsWrittenWithItsProfile()
            throws IOException {
        world = new StepWorld(dir);
        final Map<String, String> environment = new LinkedHashMap<>();

        run(asked(request(), workspace(), TaskParts.ownWork(), Map.of(), environment, null));

        assertThat(seen).startsWith("certifiers", "certify");
        assertThat(environment).containsEntry("PORELO_TASK_REF", "refs/porelo/incoming/t");
        assertThat(profileRefs).containsExactly(environment.get("PORELO_TASK_REF"));
    }

    @Test
    void aReviewerReadsItsPinnedRefAndHasNoRefToPushTo() throws IOException {
        world = new StepWorld(dir);
        final Map<String, String> environment = new LinkedHashMap<>();

        run(
                asked(
                        request(),
                        workspace(),
                        TaskParts.anothersWork(List.of()),
                        Map.of(),
                        environment,
                        null));

        assertThat(environment).doesNotContainKeys("PORELO_TASK_REF", "PORELO_BASE_BRANCH");
        assertThat(environment).containsKey("PORELO_PINNED_REF");
    }

    @Test
    void aHostThatFindsNoCertificateRefusesBeforeAnythingIsWrittenOrMade() {
        world = new StepWorld(dir);
        host = true;

        assertThatThrownBy(
                        () ->
                                run(
                                        asked(
                                                request(),
                                                workspace(),
                                                TaskParts.ownWork(),
                                                Map.of(),
                                                new LinkedHashMap<>(),
                                                null)))
                .isInstanceOf(TaskCertification.Refused.class);
        assertThat(seen)
                .endsWith("asked about uncertified")
                .doesNotContain("profile", "spend", "start");
        assertThat(started).as("no container was started").isEmpty();
        assertThat(profileRefs).as("no profile was written").isEmpty();
        assertThat(credentialsGiven).as("no credential was recorded").isEmpty();
    }

    @Test
    void anOwnWorkTaskIsToldTheProjectAndItsHostServicesAndAReviewerTheProjectAndNone()
            throws IOException {
        world = new StepWorld(dir);
        project =
                AgentSideFixture.project("")
                        .withEgress(
                                new Egress(
                                        List.of(),
                                        List.of(),
                                        List.of(),
                                        List.of("svc.example.org")));

        run(asked(request(), null, TaskParts.ownWork(), Map.of(), new LinkedHashMap<>(), null));
        run(
                asked(
                        request(),
                        null,
                        TaskParts.anothersWork(List.of()),
                        Map.of(),
                        new LinkedHashMap<>(),
                        null));

        assertThat(reachableProjects)
                .as("the project as it is, both times")
                .containsExactly(project, project);
        assertThat(reachableHostServices)
                .as("its host services for its own work, none for a reviewer")
                .containsExactly(List.of("svc.example.org"), List.of());
    }

    @Test
    void aHostMayStartUncertifiedOnceThePersonAgreedAfterTheWarning() throws IOException {
        world = new StepWorld(dir);
        host = true;
        uncertifiedAgreed = true;

        run(
                asked(
                        request(),
                        workspace(),
                        TaskParts.ownWork(),
                        Map.of(),
                        new LinkedHashMap<>(),
                        null));

        assertThat(seen).contains("asked about uncertified", "start");
    }

    @Test
    void aKeyTheStockRefusesStopsTheStartBeforeAnyCertificateIsMade() {
        world = new StepWorld(dir);
        drawn = true;
        stockRefuses = new TaskCertification.Refused("the signer is no certifier any more");

        assertThatThrownBy(
                        () ->
                                run(
                                        asked(
                                                request(),
                                                workspace(),
                                                TaskParts.ownWork(),
                                                Map.of(),
                                                new LinkedHashMap<>(),
                                                null)))
                .isInstanceOf(TaskCertification.Refused.class)
                .hasMessage("the signer is no certifier any more");
        assertThat(seen).containsExactly("certifiers", "taken from stock");
    }

    @Test
    void startsThatAreHeldRefuseRightBeforeTheContainerWithNothingWrittenOrSpent() {
        world = new StepWorld(dir);
        heldNow = "starts are held after a restart";

        assertThatThrownBy(
                        () ->
                                run(
                                        asked(
                                                request(),
                                                null,
                                                TaskParts.ownWork(),
                                                Map.of(),
                                                new LinkedHashMap<>(),
                                                null)))
                .isInstanceOf(StartsHolds.Refused.class)
                .hasMessage("starts are held after a restart");
        assertThat(seen).endsWith("held now").doesNotContain("profile", "spend", "start");
    }

    @Test
    void aProfileThatCannotBeKeptStopsTheStartBeforeTheKeyIsSpent() {
        world = new StepWorld(dir);
        profileFails = new TaskRecords.ProfileNotKept("the disk is full");

        assertThatThrownBy(
                        () ->
                                run(
                                        asked(
                                                request(),
                                                null,
                                                TaskParts.ownWork(),
                                                Map.of(),
                                                new LinkedHashMap<>(),
                                                null)))
                .isInstanceOf(TaskRecords.ProfileNotKept.class);
        assertThat(seen).endsWith("profile");
    }

    @Test
    void aContainerThatFailsAfterItWasCreatedIsTakenBackByTheIdItsCreateGave() {
        world = new StepWorld(dir);
        createdBeforeFailing = true;
        startFails = new IllegalStateException("podman refused");

        assertThatThrownBy(
                        () ->
                                run(
                                        asked(
                                                request(),
                                                null,
                                                TaskParts.ownWork(),
                                                Map.of(),
                                                new LinkedHashMap<>(),
                                                null)))
                .hasMessage("podman refused");
        assertThat(seen).endsWith("spend", "network services", "start");

        world.takeBack();

        assertThat(world.podmanCommands())
                .as("stopped, removed and asked about, by the id, in this order")
                .satisfiesExactly(
                        stop -> assertThat(stop).contains("stop").endsWith(StepWorld.MADE),
                        runtime ->
                                assertThat(runtime).contains("OCIRuntime").endsWith(StepWorld.MADE),
                        remove -> assertThat(remove).contains("rm").endsWith(StepWorld.MADE),
                        asked ->
                                assertThat(asked)
                                        .contains("container inspect")
                                        .endsWith(StepWorld.MADE));
        assertThat(world.flags.failedCleanUps).isZero();
    }

    @Test
    void aTaskThatReadsIsNotedAsHoldingNothingOnceItsContainerIsUp() throws IOException {
        world = new StepWorld(dir);

        run(
                asked(
                        request().toBuilder().readOnly(true).build(),
                        null,
                        TaskParts.ownWork(),
                        Map.of(),
                        new LinkedHashMap<>(),
                        null));

        assertThat(seen).endsWith("start", "held nothing");
    }

    @Test
    void aCredentialIsRecordedAsGivenOnlyWhereTheBrokerGaveATokenForIt() throws IOException {
        world = new StepWorld(dir);
        final Map<String, Destination> extras = new LinkedHashMap<>();
        extras.put("forge", FORGE_A);
        extras.put("other", FORGE_A);
        final CredentialWiring.CredentialPlumbing plumbing =
                new CredentialWiring.CredentialPlumbing(
                        "api.example", Map.of("PORELO_TOKEN_FORGE", "phantom"));

        run(
                asked(
                        AgentSideFixture.request(TaskMode.AGENT, Map.of("forge", "forge-a"), false),
                        null,
                        TaskParts.ownWork(),
                        extras,
                        new LinkedHashMap<>(),
                        plumbing));

        assertThat(credentialsGiven).containsExactly("forge for forge-a, given with --credential");
    }
}
