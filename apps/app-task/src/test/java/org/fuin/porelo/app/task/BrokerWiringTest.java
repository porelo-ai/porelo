package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.agent.api.InstalledAgent;
import org.fuin.porelo.app.base.Destination;
import org.fuin.porelo.app.kernel.SelectedProvider;
import org.fuin.porelo.core.project.Parameters;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.gate.review.TaskParts;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests {@link BrokerWiring} alone, over fake ports and the clean-up a start takes back with: what
 * a wired broker hands the next steps, what each refusal says and what the clean-up is left to end.
 *
 * <p>The fake port hands the clean-up the broker's process itself, as the launch's wiring does by
 * giving the builds port {@code cleanup::helperStarted}; that wiring is not reached here, so these
 * tests pin the step and {@link LaunchCleanup} alone.
 */
class BrokerWiringTest {

    private static final Destination FORGE_A =
            new Destination(
                    "forge-a", "Forge A", "https://forge-a.example", "Authorization", "", null);

    @TempDir Path dir;

    private final List<String> seen = new ArrayList<>();

    private StepWorld world;

    private McpWiring.@Nullable Endpoint mcp;

    private String unkept = "";

    private CredentialWiring.@Nullable CredentialPlumbing plumbing;

    private @Nullable Process helper;

    private @Nullable RuntimeException failsRecording;

    private CredentialWiring.@Nullable McpRoute routeGiven;

    private final Map<String, String> credentialsWritten = new LinkedHashMap<>();

    private StepOutcome<BrokerWired> run(final Map<String, Destination> extras) throws IOException {
        final Project project = AgentSideFixture.project("");
        final BrokerWiring.Ports ports =
                new BrokerWiring.Ports() {
                    @Override
                    public void informed(final Project given, final String container) {
                        seen.add("informed " + container);
                    }

                    @Override
                    public String gateAddress(final Project given) {
                        seen.add("gate address");
                        return "10.0.2.2";
                    }

                    @Override
                    public @Nullable SelectedProvider provider(
                            final @Nullable InstalledAgent agent) {
                        seen.add("provider");
                        return null;
                    }

                    @Override
                    public void servingName(final @Nullable String name) {
                        seen.add("serving " + name);
                    }

                    @Override
                    public Optional<McpWiring.Endpoint> openMcp(
                            final String container, final String given) {
                        seen.add("open mcp");
                        return Optional.ofNullable(mcp);
                    }

                    @Override
                    public String keepMcpKey(final String container, final String key) {
                        seen.add("keep mcp key");
                        return unkept;
                    }

                    @Override
                    public CredentialWiring.@Nullable CredentialPlumbing startVault(
                            final @Nullable InstalledAgent selected,
                            final String container,
                            final Map<String, Destination> given,
                            final CredentialWiring.@Nullable McpRoute mcpRoute) {
                        seen.add("start vault");
                        routeGiven = mcpRoute;
                        if (helper != null) {
                            world.cleanup.helperStarted(helper.toHandle());
                        }
                        return plumbing;
                    }

                    @Override
                    public void writeParameters(
                            final String container,
                            final Map<String, Parameters.Given> values,
                            final StartNotices notices) {
                        seen.add("write parameters");
                        if (failsRecording != null) {
                            throw failsRecording;
                        }
                    }

                    @Override
                    public void writeCredentials(
                            final String container,
                            final Map<String, String> given,
                            final StartNotices notices) {
                        seen.add("write credentials");
                        credentialsWritten.putAll(given);
                    }

                    @Override
                    public void recordGrants(
                            final String container, final String given, final Set<String> names) {
                        seen.add("grants " + names);
                    }
                };
        return new BrokerWiring(world.context, ports)
                .run(
                        new BrokerWiringAsked(
                                project,
                                StepWorld.CONTAINER,
                                null,
                                null,
                                Map.of(),
                                TaskParts.ownWork(),
                                Map.of(),
                                extras),
                        world.notices);
    }

    private static BrokerWired wired(final StepOutcome<BrokerWired> outcome) {
        return ((StepOutcome.GoOn<BrokerWired>) outcome).value();
    }

    @Test
    void aTaskWithNoCredentialsAndNoEndpointGetsItsMailboxAndItsGuideAndNothingMore()
            throws IOException {
        world = new StepWorld(dir);

        final BrokerWired wired = wired(run(Map.of()));

        assertThat(seen)
                .containsExactly(
                        "informed " + StepWorld.CONTAINER,
                        "provider",
                        "serving null",
                        "open mcp",
                        "start vault",
                        "write parameters");
        assertThat(wired.taskWiring().gateAddress()).as("no workspace, no gate").isNull();
        assertThat(wired.taskWiring().gatePort()).isZero();
        assertThat(wired.taskWiring().mailbox())
                .isEqualTo(
                        world.context
                                .paths()
                                .messaging()
                                .mailbox(StepWorld.CONTAINER)
                                .resolve("box"));
        assertThat(
                        Files.isDirectory(
                                world.context.paths().messaging().mailbox(StepWorld.CONTAINER)))
                .as("the mailbox exists")
                .isTrue();
        assertThat(wired.environmentCache()).isEmpty();
        assertThat(wired.serving()).isNull();
        assertThat(wired.mcp()).isNull();
        assertThat(wired.plumbing()).isNull();
        assertThat(routeGiven).isNull();
        assertThat(world.notices.lines).isEmpty();
    }

    @Test
    void theCredentialsATaskIsGivenAreRecordedByNameAndDestinationNeverByToken()
            throws IOException {
        world = new StepWorld(dir);
        final Map<String, Destination> extras = new LinkedHashMap<>();
        extras.put("forge", FORGE_A);

        run(extras);

        assertThat(seen).endsWith("write parameters", "write credentials", "grants [forge]");
        assertThat(credentialsWritten).containsExactly(Map.entry("forge", "forge-a"));
    }

    @Test
    void anEndpointThatIsOpenIsGivenToTheBrokerAsARouteWithItsKeyKept() throws IOException {
        world = new StepWorld(dir);
        mcp =
                new McpWiring.Endpoint(
                        StepWorld.CONTAINER,
                        dir.resolve("mcp"),
                        dir.resolve("mcp.sock"),
                        dir.resolve("daemon.sock"),
                        "t0k3n");
        plumbing =
                new CredentialWiring.CredentialPlumbing(
                        dir.resolve("vault.sock"), "api.example", Map.of(), false, false);

        final BrokerWired wired = wired(run(Map.of()));

        assertThat(seen).containsSubsequence("open mcp", "keep mcp key", "start vault");
        assertThat(routeGiven).isNotNull();
        assertThat(wired.mcp()).isSameAs(mcp);
        assertThat(wired.plumbing()).isSameAs(plumbing);
    }

    @Test
    void anEndpointWhoseKeyCannotBeKeptRefusesBeforeTheBrokerStartsAndItsSocketIsTakenBack()
            throws IOException {
        world = new StepWorld(dir);
        final Path socket = McpWiring.socket(world.context, StepWorld.CONTAINER);
        Files.createDirectories(socket.getParent());
        Files.createFile(socket);
        mcp =
                new McpWiring.Endpoint(
                        StepWorld.CONTAINER,
                        dir.resolve("mcp"),
                        socket,
                        dir.resolve("daemon.sock"),
                        "t0k3n");
        unkept = "the vault is full";

        assertThatThrownBy(() -> run(Map.of()))
                .isInstanceOf(McpWiring.Refused.class)
                .hasMessage("the vault is full")
                .extracting(thrown -> ((McpWiring.Refused) thrown).refusal())
                .isEqualTo(McpWiring.Refusal.KEY_NOT_KEPT);
        assertThat(seen).doesNotContain("start vault");

        assertThat(socket).as("the endpoint is open before the clean-up").exists();

        world.takeBack();

        assertThat(world.podmanCommands()).as("no container was made to remove").isEmpty();
        assertThat(socket).as("the endpoint the step opened is ended").doesNotExist();
    }

    @Test
    void anEndpointWithNoGatewayRefusesSayingSo() {
        world = new StepWorld(dir);
        mcp =
                new McpWiring.Endpoint(
                        StepWorld.CONTAINER,
                        dir.resolve("mcp"),
                        dir.resolve("mcp.sock"),
                        dir.resolve("daemon.sock"),
                        "t0k3n");

        assertThatThrownBy(() -> run(Map.of()))
                .isInstanceOf(McpWiring.Refused.class)
                .hasMessage(
                        "the gateway did not come up, so this task's MCP endpoint is unreachable")
                .extracting(thrown -> ((McpWiring.Refused) thrown).refusal())
                .isEqualTo(McpWiring.Refusal.NO_GATEWAY);
        assertThat(seen).doesNotContain("write parameters");
    }

    @Test
    void aFailureAfterTheBrokerCameUpLeavesItsProcessForTheCleanUpToEnd() throws Exception {
        world = new StepWorld(dir);
        helper = new ProcessBuilder("sleep", "30").start();
        failsRecording = new IllegalStateException("the disk is full");
        try {
            assertThat(helper.isAlive()).as("the broker runs before the failure").isTrue();

            assertThatThrownBy(() -> run(Map.of()))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("the disk is full");

            world.takeBack();

            assertThat(helper.waitFor(10, TimeUnit.SECONDS))
                    .as("the broker the step started has ended")
                    .isTrue();
        } finally {
            helper.destroyForcibly();
        }
    }
}
