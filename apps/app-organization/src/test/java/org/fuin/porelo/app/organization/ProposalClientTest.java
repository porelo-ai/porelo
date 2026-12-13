package org.fuin.porelo.app.organization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.wire.varlink.Allowed;
import org.fuin.porelo.wire.varlink.TasksContract;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A proposal's stream that ends without a proposal is a broken answer: the client says so rather
 * than handing on a proposal that was never sent.
 */
class ProposalClientTest {

    @Test
    void aStreamEndingWithoutAProposalIsNoProposal(@TempDir final Path dir) throws Exception {
        try (VarlinkServer daemon =
                new VarlinkServer(dir.resolve("porelod.sock"), TasksContract.INTERFACE)) {
            daemon.method(
                    "ProposeProject",
                    Allowed.OWNER,
                    (caller, parameters, replies) -> {
                        replies.more(Map.of("adapter", Map.of("name", "maven")));
                        replies.last(Map.of());
                    });
            Thread.ofVirtual().start(daemon);
            try (VarlinkClient client = new VarlinkClient(daemon.socketPath())) {
                final List<Map<String, Object>> adapters = new ArrayList<>();

                assertThatThrownBy(
                                () ->
                                        ProposalClient.propose(
                                                client, "default", "shop", adapters::add))
                        .isInstanceOf(ProposalClient.NoProposal.class)
                        .hasMessage("the proposal's stream ended without a proposal");
                assertThat(adapters)
                        .as("each adapter's answer is handed over before the stream ends")
                        .containsExactly(Map.of("name", "maven"));
            }
        }
    }
}
