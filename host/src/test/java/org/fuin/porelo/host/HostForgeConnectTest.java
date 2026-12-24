package org.fuin.porelo.host;

import static org.assertj.core.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.fuin.porelo.build.api.BuildMain;
import org.fuin.porelo.build.api.DeployKey;
import org.fuin.porelo.build.api.ForgeAdminRefused;
import org.fuin.porelo.build.stub.StubReader;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.junit.jupiter.api.Test;

/** Exercises selection, handshake, and token lending through the installed forge adapter path. */
class HostForgeConnectTest {
    private static final String TOKEN = "central-test-token";
    private static final String ORIGIN = "https://forge.example.org";
    private static final ProjectAddress ADDRESS = ProjectAddress.parse(ProjectFixture.ADDRESS);

    /** A second valid key, the fixture's with its last character changed. */
    private static final String OTHER_KEY =
            ProjectFixture.KEY.substring(0, ProjectFixture.KEY.length() - 1)
                    + (ProjectFixture.KEY.endsWith("A") ? "B" : "A");

    /** The organization's settings on the host; none until a test writes some. */
    private @org.jspecify.annotations.Nullable String settings;

    @Test
    void connect_lends_the_token_only_in_parameters_to_the_build_stub() throws Exception {
        // Not a @TempDir: the adapter's socket path must stay short, under the sockaddr limit.
        final Path root = Files.createTempDirectory(Path.of("target").toAbsolutePath(), "connect-");
        final Path sockets =
                Path.of("target", "s-" + java.util.UUID.randomUUID().toString().substring(0, 6));
        try {
            connectAndCheck(root, sockets);
        } finally {
            delete(root);
            delete(sockets.toAbsolutePath());
        }
    }

    private static void delete(Path directory) throws IOException {
        if (!Files.exists(directory)) {
            return;
        }
        try (Stream<Path> tree = Files.walk(directory)) {
            for (final Path each : tree.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(each);
            }
        }
    }

    private void connectAndCheck(Path root, Path sockets) throws Exception {
        final Path directory = Files.createDirectories(root.resolve("adapters/stub-forge"));
        final Path answers =
                Files.writeString(
                        directory.resolve("answers.json"),
                        Json.write(
                                Map.of(
                                        "token",
                                        TOKEN,
                                        "deployKeys",
                                        Map.of(
                                                ORIGIN + "/acme/code",
                                                List.of(
                                                        Map.of(
                                                                "id",
                                                                "7",
                                                                "title",
                                                                "host",
                                                                "key",
                                                                ProjectFixture.KEY,
                                                                "readOnly",
                                                                true))))));
        final Path executable =
                Files.writeString(
                        directory.resolve("adapter"),
                        "#!/bin/sh\nexec '"
                                + Path.of(System.getProperty("java.home"), "bin/java")
                                + "' -Xmx256m -cp '"
                                + System.getProperty(
                                        "surefire.test.class.path",
                                        System.getProperty("java.class.path"))
                                + "' '"
                                + DescribedStub.class.getName()
                                + "' '"
                                + answers
                                + "' \"$@\"\n");
        Files.setAttribute(executable, "unix:mode", 0700);
        final HostForgeAdapters adapters =
                new HostForgeAdapters(
                        directory.getParent(),
                        sockets,
                        path -> new HostForgeAdapters.FileOwner(0, 0700),
                        LimitFactors.DEFAULT,
                        () -> settings);
        try (CentralForge forge = adapters.open(ORIGIN, TOKEN.toCharArray())) {
            assertThat(forge.list(ADDRESS))
                    .as("the selected adapter receives the token in its call parameters")
                    .containsExactly(new DeployKey("7", "host", ProjectFixture.KEY, true));
            final var added = forge.add(ADDRESS, "another read key", OTHER_KEY);
            assertThat(added.added()).as("a key the forge does not hold is created").isTrue();
            assertThat(forge.list(ADDRESS))
                    .as("the added key is listed beside the one the forge held")
                    .extracting(DeployKey::key)
                    .containsExactlyInAnyOrder(ProjectFixture.KEY, OTHER_KEY);
            forge.remove(ADDRESS, added.id());
            assertThat(forge.list(ADDRESS))
                    .as("the removed key is gone and the one the forge held stays")
                    .extracting(DeployKey::key)
                    .containsExactly(ProjectFixture.KEY);
        }
        try (CentralForge forge = adapters.open(ORIGIN, "wrong-marker".toCharArray())) {
            assertThatThrownBy(() -> forge.list(ADDRESS))
                    .as("the stub rejects a different parameter token")
                    .isInstanceOfSatisfying(
                            ForgeAdminRefused.class,
                            refused ->
                                    assertThat(refused.reason())
                                            .as("the real adapter enforces its parameter token")
                                            .isEqualTo(
                                                    ForgeAdminRefused.Reason.CREDENTIAL_REFUSED));
        }
        assertThat(Files.readAllLines(directory.resolve("transport.jsonl")))
                .as(
                        "describe and both serve processes checked their real arguments and environment")
                .contains("describe", "serve");
        assertThat(Files.readString(directory.resolve("deploy-key-writes.jsonl")))
                .as("the stub's actual write log contains no credential")
                .doesNotContain(TOKEN);
    }

    /**
     * The stub has no git addresses by default; this fixture describes one installable instance.
     */
    public static final class DescribedStub {
        /**
         * Runs the unmodified stub behind an instance description and observes its process inputs.
         */
        public static void main(String[] args) throws Exception {
            if (Arrays.stream(args).anyMatch(value -> value.contains(TOKEN))
                    || System.getenv().values().stream().anyMatch(value -> value.contains(TOKEN))) {
                throw new AssertionError("the token escaped its call parameters");
            }
            final Path answers = Path.of(args[0]);
            final String[] arguments = Arrays.copyOfRange(args, 1, args.length);
            final var leading = LimitFactors.leading(arguments);
            final String mode = arguments[leading.next()];
            Files.writeString(
                    answers.resolveSibling("transport.jsonl"),
                    mode + "\n",
                    java.nio.file.StandardOpenOption.CREATE,
                    java.nio.file.StandardOpenOption.APPEND);
            final StubReader stub = new StubReader(answers);
            if (mode.equals("describe")) {
                final var description = stub.describe();
                System.out.println(
                        Json.write(
                                new AdapterDescription(
                                                description.adapter(),
                                                description.services(),
                                                List.of(ORIGIN + "/"))
                                        .asMap()));
            } else {
                BuildMain.run(stub, arguments);
            }
        }
    }
}
