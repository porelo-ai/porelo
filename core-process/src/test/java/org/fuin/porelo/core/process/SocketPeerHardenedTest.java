package org.fuin.porelo.core.process;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Path;
import java.util.Map;
import org.fuin.porelo.core.hardening.ProcessHardening;
import org.fuin.porelo.wire.varlink.Allowed;
import org.fuin.porelo.wire.varlink.Caller;
import org.fuin.porelo.wire.varlink.PeerCallerSource;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * A server hardened as the daemon is, not dumpable, still answers its owner: the kernel then hands
 * {@code /proc/self/status} to root, and a check that read the owner from there would refuse
 * everybody but root.
 */
@Timeout(20)
class SocketPeerHardenedTest {

    @TempDir Path dir;

    @AfterEach
    void dumpableAgain() {
        ProcessHardening.setDumpable(1);
    }

    @Test
    void aNonDumpableServerOfAnAccountOtherThanRootAnswersItsOwner() throws Exception {
        assumeTrue(SocketPeer.ownUid() != 0, "the owner path of an account other than root");
        ProcessHardening.disableDumping();
        assertThat(ProcessHardening.dumpable()).isZero();

        try (VarlinkServer named =
                        new VarlinkServer(
                                dir.resolve("named.sock"),
                                "org.example.Hardened",
                                new PeerCallerSource(
                                        SocketPeer::read, new Caller.Owner("someone")));
                VarlinkServer legacy =
                        new VarlinkServer(
                                dir.resolve("legacy.sock"),
                                "org.example.Hardened",
                                SocketPeer::read)) {
            for (final VarlinkServer server : java.util.List.of(named, legacy)) {
                server.method(
                        "Read",
                        Allowed.OWNER,
                        (caller, parameters, replies) -> replies.last(Map.of("read", true)));
                Thread.ofPlatform().daemon().start(server);
                try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                    assertThat(client.call("org.example.Hardened.Read", Map.of()))
                            .as("%s answers its owner while not dumpable", server.socketPath())
                            .containsEntry("read", true);
                }
            }
        }
    }
}
