package org.fuin.porelo.app.vault;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import org.fuin.porelo.core.project.ToolRelease;
import org.fuin.porelo.supervisor.McpGrantJudge;
import org.fuin.porelo.supervisor.UnixUpstream;
import org.fuin.porelo.supervisor.VaultProxy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests for the routes {@code porelo vault serve} takes: where the gateway sends a credential. */
class VaultServeRouteTest {

    private static final McpGrantJudge NOTHING =
            new McpGrantJudge(ToolRelease.NOTHING, () -> ToolRelease.NOTHING);

    @Test
    void takesASocketInThePersonsRuntimeDirectory(@TempDir Path dir) {
        final Path runtime = dir.resolve("porelo");

        final VaultProxy.Route route =
                VaultServeCommand.route(
                        "mcp",
                        "unix:" + runtime + "/mcp/task-1.sock|Authorization|Bearer |",
                        runtime,
                        null);

        assertThat(route.upstream()).isEqualTo("unix:" + runtime + "/mcp/task-1.sock");
        assertThat(route.authHeader()).isEqualTo("Authorization");
        assertThat(route.authPrefix()).isEqualTo("Bearer ");
    }

    @Test
    void refusesASocketAnywhereElse(@TempDir Path dir) {
        final Path runtime = dir.resolve("porelo");

        assertThatThrownBy(
                        () ->
                                VaultServeCommand.route(
                                        "mcp",
                                        "unix:" + dir + "/other/task-1.sock|Authorization|Bearer |",
                                        runtime,
                                        null))
                .isInstanceOfSatisfying(
                        UnixUpstream.Refused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .isEqualTo(UnixUpstream.Refusal.OUTSIDE));
    }

    @Test
    void anAddressIsStillHttpsAlone(@TempDir Path dir) {
        assertThatThrownBy(
                        () ->
                                VaultServeCommand.route(
                                        "search", "http://api.example.com|X-Key||", dir, null))
                .hasMessageContaining("must be https");
    }

    @Test
    void onlyAnMcpServerMayTakeNoKeyAndItIsReachedOverHttpsAlone(@TempDir Path dir) {
        final VaultProxy.Route open =
                VaultServeCommand.route("docs", "https://mcp.example.com/mcp/|||", dir, NOTHING);

        assertThat(open.kind()).isEqualTo(VaultProxy.Route.Kind.MCP);
        assertThat(open.name()).isEqualTo("docs");
        assertThat(open.upstream()).as("as declared").isEqualTo("https://mcp.example.com/mcp/");
        assertThatThrownBy(
                        () ->
                                VaultServeCommand.route(
                                        "docs", "https://mcp.example.com/mcp|||", dir, null))
                .hasMessageContaining("four fields");
        assertThatThrownBy(
                        () ->
                                VaultServeCommand.route(
                                        "docs", "unix:" + dir + "/mcp/a.sock|||", dir, NOTHING))
                .hasMessageContaining("must be https");
    }

    /** Harm: the password is written into the task's {@code vault.log}. */
    @Test
    void refusesAnAddressWithoutRepeatingAnyPartOfTheRoute(@TempDir Path dir) {
        for (final String route :
                java.util.List.of(
                        "https://walnut:plumtree@api.example.com|X-Key||",
                        "https://walnut@api.example.com|X-Key||",
                        "https://walnut:plum|tree@api.example.com|X-Key||",
                        "http://plumtree.example.com|X-Key||",
                        "unix:walnut:plumtree@host|X-Key||")) {
            assertThatThrownBy(() -> VaultServeCommand.route("search", route, dir, null))
                    .as(route)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageNotContainingAny("walnut", "plum", "tree")
                    .hasNoCause();
        }
    }
}
