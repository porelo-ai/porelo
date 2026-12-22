package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.DaemonClient;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Prevents obsolete daemon methods from changing how a project reads comments. */
class GateForgeMethodsTest {
    @TempDir Path dir;

    @Test
    void forgeRegistryMethodsAreUnknownOnTheRealDaemon() throws Exception {
        final PoreloContext context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                                args -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        try (DaemonSocket server = PoreloDaemon.serving(context, dir.resolve("owner.sock"))) {
            Thread.ofVirtual().start(server);
            try (DaemonClient client = new DaemonClient(server.socket())) {
                for (String method : new String[] {"Forges", "ForgeSet"}) {
                    assertThatThrownBy(() -> client.call(method, Map.of()))
                            .as("the removed method cannot change policy")
                            .isInstanceOfSatisfying(
                                    ContractException.class,
                                    ex ->
                                            assertThat(ex.error())
                                                    .as("unknown method")
                                                    .isEqualTo("MethodNotFound"));
                }
            }
        }
    }
}
