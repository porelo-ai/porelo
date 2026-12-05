package org.fuin.porelo.build.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BuildServerTest {

    @TempDir Path directory;

    @Test
    void servesExactlyTheMethodsThePublishedInterfaceDeclares() {
        // A contract consumer must not call a described method the adapter does not serve.
        final Set<String> declared =
                Pattern.compile("(?m)^method (\\w+)\\(")
                        .matcher(BuildServer.idl(BuildProtocol.INTERFACE))
                        .results()
                        .map(match -> BuildProtocol.INTERFACE + "." + match.group(1))
                        .collect(Collectors.toSet());
        assertThat(declared)
                .as("the published contract declares its two operations and no Describe of its own")
                .containsExactlyInAnyOrder(BuildProtocol.HEAD, BuildProtocol.BUILD);
        try (BuildServer server = new BuildServer(new FakeReader(), directory.resolve("r.sock"))) {
            assertThat(
                            server.methodNames().stream()
                                    .filter(name -> name.startsWith(BuildProtocol.INTERFACE + ".")))
                    .as("registered build methods match the published contract")
                    .containsExactlyInAnyOrderElementsOf(declared);
        }
    }

    @Test
    void acceptsARequestForJobsWithoutLogs() throws IOException {
        // Refusing none would force a contract consumer to download unwanted logs.
        try (BuildServer server = new BuildServer(new FakeReader(), directory.resolve("r.sock"))) {
            Thread.ofPlatform().daemon().start(server::serve);
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                final Build answer =
                        Build.of(
                                client.call(
                                        BuildProtocol.BUILD,
                                        Map.of(
                                                "upstream", "git@forge.example:owner/name.git",
                                                "api", "",
                                                "token", "test-token",
                                                "commit", "f".repeat(40),
                                                "logs", "none")));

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
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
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
                                VarlinkException.class,
                                refused -> {
                                    assertThat(refused.getErrorName())
                                            .isEqualTo("org.fuin.porelo.Build3.NotSupported");
                                    assertThat(refused.getParameters())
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
