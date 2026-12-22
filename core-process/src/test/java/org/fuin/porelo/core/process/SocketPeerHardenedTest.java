package org.fuin.porelo.core.process;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.fuin.porelo.contracts.http.Caller;
import org.fuin.porelo.contracts.http.HttpClient;
import org.fuin.porelo.contracts.http.HttpServer;
import org.fuin.porelo.contracts.http.Limits;
import org.fuin.porelo.contracts.http.PeerCallerSource;
import org.fuin.porelo.core.hardening.ProcessHardening;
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

        final HttpServer.Settings usual =
                HttpServer.Settings.of(dir.resolve("hardened.sock"), List.of());
        try (HttpServer server =
                        HttpServer.bind(
                                new HttpServer.Settings(
                                        usual.socket(),
                                        usual.routes(),
                                        new PeerCallerSource(
                                                SocketPeer::read, new Caller.Owner("someone")),
                                        usual.opener(),
                                        usual.description(),
                                        usual.largestRequest(),
                                        usual.largestAnswer(),
                                        usual.log()));
                HttpClient client =
                        HttpClient.of(
                                new HttpClient.Settings(
                                        server.socket(), Duration.ofSeconds(10), null))) {
            Thread.ofPlatform().daemon().start(server);
            // One it does not take for its owner is answered nothing at all.
            assertThat(
                            client.plain(
                                            new HttpClient.PlainRequest(
                                                    "POST",
                                                    "/Any/Call",
                                                    List.of(
                                                            new HttpClient.Header(
                                                                    "Content-Type",
                                                                    "application/json")),
                                                    "{}".getBytes(StandardCharsets.UTF_8)),
                                            Limits.within(Duration.ofSeconds(10)))
                                    .status())
                    .as("it answers its owner while not dumpable")
                    .isEqualTo(404);
        }
    }
}
