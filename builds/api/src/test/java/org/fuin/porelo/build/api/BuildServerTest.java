package org.fuin.porelo.build.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.contracts.adapter.build.BuildAnswer;
import org.fuin.porelo.contracts.http.ContractException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BuildServerTest {

    @TempDir Path directory;

    @Test
    void servesExactlyTheMethodsThePublishedInterfaceDeclares() {
        // A contract consumer must not call a described method the adapter does not serve.
        final Set<String> declared = ServedCalls.declared(ForgeContracts.BUILD);
        assertThat(declared)
                .as("the published contract declares its two operations and no Describe of its own")
                .containsExactlyInAnyOrder(BuildProtocol.HEAD, BuildProtocol.BUILD);
        assertThat(ServedCalls.of(new FakeReader(), ForgeContracts.BUILD))
                .as("registered build methods match the published contract")
                .containsExactlyInAnyOrderElementsOf(declared);
    }

    @Test
    void acceptsARequestForJobsWithoutLogs() throws IOException {
        // Refusing none would force a contract consumer to download unwanted logs.
        try (BuildServer server = new BuildServer(new FakeReader(), directory.resolve("r.sock"))) {
            Thread.ofPlatform().daemon().start(server::serve);
            try (SocketClient client = new SocketClient(server.socketPath())) {
                final Build answer =
                        ForgeMapper.build(
                                BuildAnswer.read(
                                                client.call(
                                                        BuildProtocol.BUILD,
                                                        Map.of(
                                                                "upstream",
                                                                        "git@forge.example:owner/name.git",
                                                                "api", "",
                                                                "token", "test-token",
                                                                "commit", "f".repeat(40),
                                                                "logs", "none")))
                                        .orThrow());

                assertThat(answer)
                        .as("none reaches the adapter and preserves jobs without logs")
                        .isEqualTo(
                                new Build(
                                        Build.FAILURE,
                                        List.of(new Build.Job("Build / unit tests", "failure")),
                                        ""));
            }
        }
    }

    @Test
    void aLogIsNotServedByAnAdapterThatLeavesReadLogOutAndNoBuildIsRead() throws IOException {
        try (BuildServer server =
                new BuildServer(
                        new InstalledBuildReaderTest.StatusOnly(), directory.resolve("r.sock"))) {
            Thread.ofPlatform().daemon().start(server::serve);
            try (SocketClient client = new SocketClient(server.socketPath())) {
                assertThatThrownBy(
                                () ->
                                        client.call(
                                                BuildProtocol.BUILD,
                                                Map.of(
                                                        "upstream", "git@forge.example:o/n.git",
                                                        "api", "",
                                                        "token", "test-token",
                                                        "commit", "f".repeat(40),
                                                        "logs", "failure")))
                        .isInstanceOfSatisfying(
                                ContractException.class,
                                refused -> {
                                    assertThat(refused.error()).isEqualTo("NotSupported");
                                    assertThat(refused.parameters())
                                            .containsEntry("function", "read-log");
                                });
                assertThat(
                                client.call(
                                        BuildProtocol.BUILD,
                                        Map.of(
                                                "upstream", "git@forge.example:o/n.git",
                                                "api", "",
                                                "token", "test-token",
                                                "commit", "f".repeat(40),
                                                "logs", "none")))
                        .as("logs none is the status alone, served")
                        .containsEntry("verdict", "failure");
            }
        }
    }
}
