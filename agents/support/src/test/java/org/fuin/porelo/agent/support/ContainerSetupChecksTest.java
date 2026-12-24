package org.fuin.porelo.agent.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.fuin.porelo.agent.api.AgentException;
import org.fuin.porelo.agent.api.McpServer;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;

/** Tests for {@link ContainerSetupChecks}, with the cases the adapters' container setups held. */
class ContainerSetupChecksTest {

    private static final String NAME = "Some Agent CLI";

    private final ContainerSetupChecks checks = new ContainerSetupChecks(NAME);

    @Test
    void theHookTimeoutFollowsTheMachinesFactorRoundedUp() {

        // On a slow machine a hook cut off before it answers must not let a subagent through.
        assertThat(ContainerSetupChecks.hookTimeoutSeconds(LimitFactors.DEFAULT))
                .as("all four factors 1.0")
                .isEqualTo(10L);
        assertThat(ContainerSetupChecks.hookTimeoutSeconds(LimitFactors.parse("machines=2.5")))
                .as("ten seconds times 2.5")
                .isEqualTo(25L);
        assertThat(ContainerSetupChecks.hookTimeoutSeconds(LimitFactors.parse("machines=0.15")))
                .as("1.5 seconds, rounded up to whole seconds as a hook file takes them")
                .isEqualTo(2L);
        assertThat(
                        ContainerSetupChecks.hookTimeoutSeconds(
                                LimitFactors.parse("services=9,polling=9")))
                .as("only the machines factor applies")
                .isEqualTo(10L);
    }

    @Test
    void aBearerTokenPasses() {
        assertThat(checks.token("porelo_pt_token-1.2~3+4/5=="))
                .isEqualTo("porelo_pt_token-1.2~3+4/5==");
    }

    @Test
    void unsafeTokensCannotInjectConfigurationOrAppearInDiagnostics() {
        for (final String token :
                List.of(
                        "",
                        "secret-marker\n",
                        "secret-marker\r",
                        "secret-marker\"",
                        "secret-marker\\",
                        "secret-marker ",
                        "secret-marker\t",
                        "=secret-marker")) {
            assertThatThrownBy(() -> checks.token(token))
                    .as("a task token cannot escape its value or leak on refusal: %s", token)
                    .isInstanceOf(AgentException.class)
                    .hasMessage(NAME + " needs a nonempty task token without unsafe characters")
                    .hasNoCause();
        }
    }

    @Test
    void aNormalizedWorkspacePassesUnchanged() {
        assertThat(checks.trustedWorkspace("/work/task")).isEqualTo("/work/task");
    }

    @Test
    void aValidWorkspaceWithAQuoteOrBackslashComesBackUnchanged() {

        // Prevents an escape here from doubling the one the caller's writer makes.
        assertThat(checks.trustedWorkspace("/work/quoted\"\\name"))
                .as("the caller's writer escapes it, once")
                .isEqualTo("/work/quoted\"\\name");
    }

    @Test
    void invalidWorkspacesCannotBroadenTrust() {
        for (final String workspace :
                List.of(
                        "",
                        "/",
                        "relative",
                        "/work/../",
                        "/work/./task",
                        "/work//task",
                        "/work/task/",
                        "/work/..",
                        "/work/secret-marker\n")) {
            assertThatThrownBy(() -> checks.trustedWorkspace(workspace))
                    .as("trust must not expand to an ambiguous or broader path: %s", workspace)
                    .isInstanceOf(AgentException.class)
                    .hasMessage(NAME + " needs an absolute, normalized, non-root task workspace")
                    .hasNoCause();
        }
    }

    @Test
    void aWorkspaceWithAnUnpairedSurrogateIsRefused() {

        // Prevents a path no file system names from reaching a file the agent reads.
        for (final String workspace :
                List.of("/work/a\uD800b", "/work/\uDC00", "/work/a\uDE00\uD83D")) {
            assertThatThrownBy(() -> checks.trustedWorkspace(workspace))
                    .isInstanceOf(AgentException.class)
                    .hasMessage(NAME + " needs an absolute, normalized, non-root task workspace");
        }
        assertThat(checks.trustedWorkspace("/work/\uD83D\uDE00"))
                .as("a pair is one character")
                .isEqualTo("/work/\uD83D\uDE00");
    }

    @Test
    void aWorkspaceIsAtMostTheLongestPathTheSystemTakes() {
        final String longest =
                "/" + "a".repeat(254) + ("/" + "a".repeat(254)).repeat(15) + "/" + "a".repeat(15);
        assertThat(longest).hasSize(4096);

        assertThat(checks.trustedWorkspace(longest)).isEqualTo(longest);
        assertThatThrownBy(() -> checks.trustedWorkspace(longest + "a"))
                .isInstanceOf(AgentException.class)
                .hasMessage(NAME + " needs an absolute, normalized, non-root task workspace");
        assertThatThrownBy(() -> checks.trustedWorkspace("/" + "\u00e9".repeat(2048)))
                .as("counted in UTF-8 bytes, as the system counts")
                .isInstanceOf(AgentException.class);
    }

    @Test
    void aPlainEndpointPasses() {
        for (final String endpoint :
                List.of(
                        "http://broker.example/v1",
                        "https://broker.example:8443/v1",
                        "HTTP://10.0.2.2:43123")) {
            assertThat(checks.endpoint(endpoint)).isEqualTo(endpoint);
        }
    }

    @Test
    void unsafeEndpointsAreRefusedWithoutEchoingTheirContents() {
        for (final String endpoint :
                List.of(
                        "",
                        "   ",
                        "file:///secret-marker",
                        "ftp://broker.example/secret-marker",
                        "http:///secret-marker",
                        "http://secret-marker@broker.example/v1",
                        "http://broker.example/v1?key=secret-marker",
                        "http://broker.example/v1#secret-marker",
                        "http://broker.example:0/secret-marker",
                        "http://broker.example:70000/secret-marker",
                        "http://broker.example/secret-marker\n\"",
                        "http://broker.example/secret-marker\\",
                        "http://broker.example/secret-markeré")) {
            assertThatThrownBy(() -> checks.endpoint(endpoint))
                    .as("endpoint input cannot inject configuration or leak: %s", endpoint)
                    .isInstanceOf(AgentException.class)
                    .hasMessage(NAME + " needs a plain HTTP or HTTPS broker endpoint")
                    .hasNoCause();
        }
    }

    @Test
    void everyMessageNamesTheAgentItWasMadeFor() {

        // The display name is the one difference between the adapters' messages.
        final ContainerSetupChecks other = new ContainerSetupChecks("Another CLI");

        assertThatThrownBy(() -> other.token("")).hasMessageStartingWith("Another CLI needs");
        assertThatThrownBy(() -> other.trustedWorkspace("/"))
                .hasMessageStartingWith("Another CLI needs");
        assertThatThrownBy(() -> other.endpoint("file:///x"))
                .hasMessageStartingWith("Another CLI needs");
    }

    @Test
    void aBlankDisplayNameIsRefused() {
        assertThatThrownBy(() -> new ContainerSetupChecks(" "))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void mcpServersPassUnchangedAndMayShareOneAddress() {
        final List<McpServer> servers =
                List.of(
                        new McpServer("tickets", "http://127.0.0.1:9419", "porelo_pt_a"),
                        new McpServer("a_b-2", "http://127.0.0.1:9419", "porelo_pt_b"));

        assertThat(checks.mcpServers(servers)).isSameAs(servers);
        assertThat(checks.mcpServers(List.of())).isEmpty();
    }

    @Test
    void anMcpServerCannotInjectConfigurationOrAppearInDiagnostics() {
        final String address = "http://127.0.0.1:9419";
        final McpServer good = new McpServer("tickets", address, "porelo_pt_a");
        for (final McpServer bad :
                List.of(
                        new McpServer("", address, "t"),
                        new McpServer("Secret-Marker", address, "t"),
                        new McpServer("secret-marker\"]", address, "t"),
                        new McpServer("secret-marker.x", address, "t"),
                        new McpServer("s" + "x".repeat(31), address, "t"),
                        new McpServer("tickets", "http://u:secret-marker@h", "t"),
                        new McpServer("tickets", "file:///secret-marker", "t"),
                        new McpServer("tickets", address, ""),
                        new McpServer("tickets", address, "secret-marker\n"))) {
            assertThatThrownBy(() -> checks.mcpServers(List.of(good, bad)))
                    .as("a server cannot escape its value or leak on refusal: %s", bad)
                    .isInstanceOf(AgentException.class)
                    .hasMessageStartingWith(NAME)
                    .hasMessageNotContainingAny("secret-marker", "Secret-Marker")
                    .hasNoCause();
        }
    }
}
