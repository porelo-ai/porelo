package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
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
        try (VarlinkServer server = PoreloDaemon.serving(context, dir.resolve("owner.sock"))) {
            Thread.ofVirtual().start(server);
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                for (String method : new String[] {"Forges", "ForgeSet"}) {
                    assertThatThrownBy(
                                    () ->
                                            client.call(
                                                    PoreloDaemon.INTERFACE + "." + method,
                                                    Map.of()))
                            .as("the removed method cannot change policy")
                            .isInstanceOfSatisfying(
                                    VarlinkException.class,
                                    ex ->
                                            assertThat(ex.getErrorName())
                                                    .as("unknown method")
                                                    .isEqualTo(
                                                            "org.varlink.service.MethodNotFound"));
                }
            }
        }
    }
}
