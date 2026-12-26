package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.agent.api.InstalledAgent;
import org.fuin.porelo.agent.api.InstalledAgents;
import org.fuin.porelo.app.account.PackagesNeed;
import org.fuin.porelo.app.taskstate.TaskWiring;
import org.fuin.porelo.core.project.Parameters;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.gate.review.TaskParts;
import org.fuin.porelo.wire.TaskMode;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests {@link EnvironmentSettling} alone, over fake ports and the clean-up a start takes back
 * with: what fills the container's environment, what is said and what the clean-up is left to end.
 *
 * <p>The fake port hands the clean-up the broker's process itself, as the launch's wiring does by
 * giving the builds port {@code cleanup::helperStarted}; that wiring is not reached here, so these
 * tests pin the step and {@link LaunchCleanup} alone.
 */
class EnvironmentSettlingTest {

    private static final String SECRET = "sk-the-real-credential";

    private static final String PARAMETERS =
            """
            parameters:
              ticket:
                env: "TASK_TICKET"
              note:
                env: none
            """;

    @TempDir Path dir;

    private final List<String> seen = new ArrayList<>();

    private StepWorld world;

    private CredentialWiring.@Nullable RepositoryPlumbing repositories;

    private @Nullable String variable = "AGENT_TOKEN";

    private EnvironmentSettling.@Nullable Held held =
            new EnvironmentSettling.Held("agent-key", Map.of("agent-key", SECRET));

    private @Nullable Process helper;

    private @Nullable RuntimeException brokerDown;

    private StepOutcome<EnvironmentSettled> run(
            final InstalledAgents installed,
            final Project project,
            final Map<String, Parameters.Given> values,
            final BrokerWired wired)
            throws IOException {
        final LaunchRequest request = AgentSideFixture.request(TaskMode.AGENT, Map.of(), false);
        final EnvironmentSettling.Ports ports =
                new EnvironmentSettling.Ports() {
                    @Override
                    public CredentialWiring.@Nullable RepositoryPlumbing startRepositories(
                            final List<PackagesNeed.Resolved> served,
                            final String container,
                            final int port) {
                        seen.add("repositories " + container + " " + port);
                        if (helper != null) {
                            world.cleanup.helperStarted(helper.toHandle());
                        }
                        if (brokerDown != null) {
                            throw brokerDown;
                        }
                        return repositories;
                    }

                    @Override
                    public @Nullable String tokenVariable(final InstalledAgent agent) {
                        seen.add("token variable " + agent.name());
                        return variable;
                    }

                    @Override
                    public EnvironmentSettling.@Nullable Held held(final InstalledAgent agent) {
                        seen.add("held " + agent.name());
                        return held;
                    }
                };
        return new EnvironmentSettling(AgentSideFixture.selection(installed, request, false), ports)
                .run(
                        new EnvironmentAsked(
                                installed,
                                project,
                                StepWorld.CONTAINER,
                                request,
                                TaskParts.ownWork(),
                                values,
                                wired),
                        world.notices);
    }

    /** One repository the task's broker serves, on the port held for it. */
    private static final List<PackagesNeed.Resolved> SERVED =
            List.of(
                    new PackagesNeed.Resolved(
                            new org.fuin.porelo.core.project.ToolRepository(
                                    "maven", "central", "https://nexus.corp.example/m/", "ghost"),
                            null,
                            null));

    private static BrokerWired serving(final Map<String, String> environment) {
        return new BrokerWired(
                new TaskWiring(null, 0, 0, 47, null, List.of()),
                environment,
                null,
                List.of(),
                Map.of(),
                null,
                null,
                SERVED);
    }

    private static BrokerWired wired(
            final CredentialWiring.@Nullable CredentialPlumbing plumbing,
            final Map<String, String> environment) {
        return new BrokerWired(
                new TaskWiring(null, 0, null),
                environment,
                null,
                List.of(),
                Map.of(),
                null,
                plumbing,
                List.of());
    }

    @Test
    void anAgentWithoutABrokerIsGivenAPhantomTokenNeverTheCredential() throws IOException {
        world = new StepWorld(dir);
        final Map<String, String> environment = new LinkedHashMap<>();
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            final StepOutcome<EnvironmentSettled> outcome =
                    run(
                            installed,
                            AgentSideFixture.project(""),
                            Map.of(),
                            wired(null, environment));

            assertThat(((StepOutcome.GoOn<EnvironmentSettled>) outcome).value())
                    .isEqualTo(new EnvironmentSettled(null));
        }
        assertThat(environment).containsOnlyKeys("AGENT_TOKEN");
        assertThat(environment.get("AGENT_TOKEN")).isNotBlank().isNotEqualTo(SECRET);
        assertThat(world.notices.lines).containsExactly("token     AGENT_TOKEN");
        assertThat(seen)
                .as("no repository broker is asked for where none is served")
                .containsExactly("token variable agent-a", "held agent-a");
    }

    @Test
    void anAgentThatTakesNoTokenOrHoldsNoCredentialAddsNothingAndSaysNothing() throws IOException {
        world = new StepWorld(dir);
        final Map<String, String> environment = new LinkedHashMap<>();
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            variable = null;
            run(installed, AgentSideFixture.project(""), Map.of(), wired(null, environment));
            variable = "AGENT_TOKEN";
            held = null;
            run(installed, AgentSideFixture.project(""), Map.of(), wired(null, environment));
        }
        assertThat(environment).isEmpty();
        assertThat(world.notices.lines).isEmpty();
    }

    @Test
    void aBrokerThatIsUpGivesItsEnvironmentAndSaysTheCredentialIsNotReachable() throws IOException {
        world = new StepWorld(dir);
        final Map<String, String> environment = new LinkedHashMap<>();
        final CredentialWiring.CredentialPlumbing plumbing =
                new CredentialWiring.CredentialPlumbing(
                        "api.example", Map.of("AGENT_TOKEN", "phantom"));
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            final StepOutcome<EnvironmentSettled> outcome =
                    run(
                            installed,
                            AgentSideFixture.project(""),
                            Map.of(),
                            wired(plumbing, environment));
            assertThat(outcome).isInstanceOf(StepOutcome.GoOn.class);
        }
        assertThat(environment).containsExactly(Map.entry("AGENT_TOKEN", "phantom"));
        assertThat(world.notices.lines)
                .containsExactly(
                        "provider  api.example reachable; the credential is not, only a"
                                + " task-scoped token");
        assertThat(seen).doesNotContain("held agent-a");
    }

    @Test
    void theRepositoryBrokersAddressesGoIntoTheEnvironmentAndTheBrokerIsHanded()
            throws IOException {
        world = new StepWorld(dir);
        repositories =
                new CredentialWiring.RepositoryPlumbing(
                        Map.of("central", "http://127.0.0.1:1/"),
                        Map.of("PORELO_REPOSITORY_CENTRAL_URL", "http://127.0.0.1:1/"));
        variable = null;
        final Map<String, String> environment = new LinkedHashMap<>();
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            final StepOutcome<EnvironmentSettled> outcome =
                    run(installed, AgentSideFixture.project(""), Map.of(), serving(environment));

            assertThat(((StepOutcome.GoOn<EnvironmentSettled>) outcome).value().repositories())
                    .isSameAs(repositories);
        }
        assertThat(seen).startsWith("repositories " + StepWorld.CONTAINER + " 47");
        assertThat(environment)
                .containsExactly(Map.entry("PORELO_REPOSITORY_CENTRAL_URL", "http://127.0.0.1:1/"));
    }

    @Test
    void theValuesATaskWasStartedWithGoUnderTheirDeclaredVariableAndOneDeclaredNoneStaysOut()
            throws IOException {
        world = new StepWorld(dir);
        variable = null;
        final Map<String, String> environment = new LinkedHashMap<>();
        final Map<String, Parameters.Given> values = new LinkedHashMap<>();
        values.put("ticket", new Parameters.Given(List.of("ABC-1", "ABC-2"), "--set"));
        values.put("note", new Parameters.Given(List.of("quiet"), "--set"));
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            run(installed, AgentSideFixture.project(PARAMETERS), values, wired(null, environment));
        }
        assertThat(environment)
                .containsExactly(Map.entry("TASK_TICKET", values.get("ticket").joined()));
    }

    @Test
    void aBrokerThatIsDownAfterItsProcessStartedLeavesItForTheCleanUpToEnd() throws Exception {
        world = new StepWorld(dir);
        helper = new ProcessBuilder("sleep", "30").start();
        brokerDown = new CredentialWiring.BrokerDown("the repository broker did not come up");
        final Map<String, String> environment = new LinkedHashMap<>();
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            org.assertj.core.api.Assertions.assertThatThrownBy(
                            () ->
                                    run(
                                            installed,
                                            AgentSideFixture.project(""),
                                            Map.of(),
                                            serving(environment)))
                    .isInstanceOf(CredentialWiring.BrokerDown.class);

            world.takeBack();

            assertThat(helper.waitFor(10, java.util.concurrent.TimeUnit.SECONDS))
                    .as("the broker the step started has ended")
                    .isTrue();
        } finally {
            helper.destroyForcibly();
        }
        assertThat(environment).as("nothing was added").isEmpty();
    }
}
