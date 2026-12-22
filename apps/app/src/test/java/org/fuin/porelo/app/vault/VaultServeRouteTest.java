package org.fuin.porelo.app.vault;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import org.fuin.porelo.supervisor.UnixUpstream;
import org.fuin.porelo.supervisor.VaultProxy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests for the routes {@code porelo vault serve} takes: where the gateway sends a credential. */
class VaultServeRouteTest {

    @Test
    void takesASocketInThePersonsRuntimeDirectory(@TempDir Path dir) {
        final Path runtime = dir.resolve("porelo");

        final VaultProxy.Route route =
                VaultServeCommand.route(
                        "mcp",
                        "unix:" + runtime + "/mcp/task-1.sock|Authorization|Bearer |",
                        runtime);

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
                                        runtime))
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
                                        "search", "http://api.example.com|X-Key||", dir))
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
            assertThatThrownBy(() -> VaultServeCommand.route("search", route, dir))
                    .as(route)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageNotContainingAny("walnut", "plum", "tree")
                    .hasNoCause();
        }
    }
}
