package org.fuin.porelo.build.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.contracts.adapter.adapter.AdapterContract;
import org.fuin.porelo.contracts.adapter.adapter.Operation;
import org.fuin.porelo.contracts.http.HttpClient;
import org.fuin.porelo.contracts.http.standin.HttpStandIn;
import org.fuin.porelo.contracts.http.standin.Script;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.AdapterHttp;
import org.fuin.porelo.wire.adapter.AdapterRefused;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** What Porelo makes of a started adapter's answer to its first question. */
class AdapterHandshakeTest {

    private static final Path EXECUTABLE = Path.of("/adapters/fake/adapter");

    @TempDir Path directory;

    // Harm: an adapter newer than Porelo is used and answers what Porelo cannot read.
    @Test
    void anAdapterWithANewerMinorThanPorelosIsRefusedAsTooNewNamingBoth() throws Exception {
        final Map<String, Object> newer =
                AdapterDescription.of(
                                "fake",
                                List.of(),
                                new AdapterDescription.Service(
                                        "build",
                                        "Build",
                                        ForgeContracts.BUILD.major(),
                                        ForgeContracts.BUILD.minor() + 1,
                                        List.of("read-status"),
                                        List.of("token")))
                        .asMap();

        assertThatThrownBy(() -> asked((received, answering) -> answering.document(newer)))
                .isInstanceOf(BuildReaderException.class)
                .hasMessageContaining("Build " + ForgeContracts.BUILD.major() + ".")
                .hasMessageContaining("this Porelo serves")
                .hasMessageContaining(EXECUTABLE.toString())
                .cause()
                .isInstanceOfSatisfying(
                        AdapterRefused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .isEqualTo(AdapterRefused.Reason.TOO_NEW));
    }

    // Harm: an adapter of another generation fails with a wire error nobody can act on.
    @Test
    void anAdapterThatServesNoDescribeIsToldToBeInstalledInTheMatchingVersion() {
        assertThatThrownBy(
                        () ->
                                asked(
                                        (received, answering) ->
                                                answering.error(
                                                        "MethodNotFound",
                                                        404,
                                                        Map.of("method", "Describe"))))
                .isInstanceOf(BuildReaderException.class)
                .hasMessage(
                        EXECUTABLE
                                + " does not serve Adapter "
                                + AdapterContract.CONTRACT.version()
                                + ". Install the adapter's version that goes with this Porelo.");
    }

    // Harm: an adapter that does not answer is reported as one whose answer is broken.
    @Test
    void anAdapterThatDescribesItselfTooLateGaveNoAnswer() {
        assertThatThrownBy(
                        () ->
                                asked(
                                        (received, answering) ->
                                                java.util.concurrent.locks.LockSupport.parkNanos(
                                                        Duration.ofSeconds(3).toNanos()),
                                        Duration.ofMillis(300)))
                .hasMessageContaining("did not answer within")
                .isInstanceOfSatisfying(
                        BuildReaderException.class,
                        ex -> assertThat(ex.unanswered()).as("no answer came").isTrue());
    }

    private void asked(final Script describe) throws Exception {
        asked(describe, Duration.ofSeconds(5));
    }

    private void asked(final Script describe, final Duration readyLimit) throws Exception {
        try (HttpStandIn adapter =
                        HttpStandIn.at(directory.resolve("a.sock"))
                                .on(Operation.DESCRIBE, describe);
                HttpClient client = AdapterHttp.client(adapter.socket(), Duration.ofSeconds(5))) {
            AdapterHandshake.named(
                    client, EXECUTABLE, "fake", "build", readyLimit, ForgeContracts.KNOWN);
        }
    }
}
