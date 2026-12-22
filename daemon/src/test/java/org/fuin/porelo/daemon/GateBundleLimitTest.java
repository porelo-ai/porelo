package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import org.fuin.porelo.app.gate.PendingBundling;
import org.fuin.porelo.contracts.daemon.gate.GateRoutes;
import org.fuin.porelo.contracts.daemon.gate.GateServer;
import org.fuin.porelo.contracts.daemon.gate.Operation;
import org.fuin.porelo.contracts.http.Allowed;
import org.fuin.porelo.gate.GitGate;
import org.fuin.porelo.testing.DaemonClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The largest bundle the gate hands out reaches a client over the daemon's socket. */
class GateBundleLimitTest {

    // Harm: work the gate says it can hand out never arrives, as its answer is larger than one may
    // be, and the person who merges it elsewhere is told nothing they can act on.
    @Test
    void aBundleAtTheLimitArrivesWhole(@TempDir final Path dir) throws Exception {
        final byte[] bundle = new byte[Math.toIntExact(GitGate.BUNDLE_LIMIT)];
        new java.util.Random(7).nextBytes(bundle);
        final GateServer gate =
                (GateServer)
                        Proxy.newProxyInstance(
                                GateServer.class.getClassLoader(),
                                new Class<?>[] {GateServer.class},
                                (proxy, method, args) ->
                                        GateMethods.pendingBundle(
                                                request ->
                                                        new PendingBundling.Result(
                                                                bundle, bundle.length),
                                                "shop-2"));
        try (TestServer server =
                TestServer.of(
                        dir.resolve("b.sock"),
                        contracts ->
                                contracts.<Operation>add(
                                        guard ->
                                                GateRoutes.of(
                                                        gate,
                                                        operation -> Allowed.OWNER,
                                                        guard)))) {
            Thread.ofVirtual().start(server);
            try (DaemonClient client = new DaemonClient(server.socket())) {
                final Map<String, Object> answer =
                        client.call(
                                "PendingBundle",
                                Map.of("project", "uc", "name", "shop-2"),
                                Duration.ofMinutes(1));

                assertThat(((Number) answer.get("bytes")).longValue()).isEqualTo(bundle.length);
                assertThat(Base64.getDecoder().decode((String) answer.get("bundle")))
                        .isEqualTo(bundle);
            }
        }
    }
}
