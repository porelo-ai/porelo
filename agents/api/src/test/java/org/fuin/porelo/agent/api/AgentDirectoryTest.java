package org.fuin.porelo.agent.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.contracts.base.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests for {@link AgentDirectory}, and in particular for which copy of an agent runs. */
class AgentDirectoryTest {

    @TempDir private Path own;

    @TempDir private Path packaged;

    private static Map<String, Object> service(final String name) {
        return Map.of(
                "name",
                name,
                "contract",
                "agent".equals(name) ? "Agent" : "Other",
                "version",
                "agent".equals(name) ? AgentProtocol.VERSION + ".0" : "1.0",
                "functions",
                List.of("definition", "build-command"),
                "credentialKinds",
                List.of("api-key"));
    }

    /** Writes an executable adapter whose describe names the given services. */
    private static Path adapter(final Path root, final String name, final String... services)
            throws IOException {
        final Path directory = Files.createDirectories(root.resolve(name));
        Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------"));
        final Path file = directory.resolve("adapter");
        final String describe =
                Json.write(
                        Map.of(
                                "adapter",
                                name,
                                "services",
                                java.util.Arrays.stream(services)
                                        .map(AgentDirectoryTest::service)
                                        .toList()));
        Files.writeString(file, "#!/bin/sh\ncat <<'EOF'\n" + describe + "\nEOF\n");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
        return file;
    }

    @Test
    void findsAnAgentInEitherLocation() throws IOException {
        final Path mine = adapter(own, "alpha", "agent");
        final Path theirs = adapter(packaged, "beta", "agent");

        assertThat(new AgentDirectory(List.of(own, packaged)).executables())
                .containsExactly(mine, theirs);
    }

    @Test
    void findsAnAdapterOfTwoServicesAsAnAgent() throws IOException {
        final Path both = adapter(own, "alpha", "other", "agent");

        assertThat(new AgentDirectory(List.of(own)).executables()).containsExactly(both);
    }

    @Test
    void doesNotTakeAnAdapterThatOffersNoAgent() throws IOException {
        adapter(own, "alpha", "other");

        assertThat(new AgentDirectory(List.of(own)).executables()).isEmpty();
    }

    @Test
    void prefersTheOperatorsOwnCopy() throws IOException {
        final Path mine = adapter(own, "alpha", "agent");
        adapter(packaged, "alpha", "agent");

        assertThat(new AgentDirectory(List.of(own, packaged)).executables()).containsExactly(mine);
    }

    @Test
    void namesWhatRunsInsteadOfTheCopyItHides() throws IOException {
        final Path mine = adapter(own, "alpha", "agent");
        final Path theirs = adapter(packaged, "alpha", "agent");

        assertThat(new AgentDirectory(List.of(own, packaged)).shadowedBy())
                .containsExactly(Map.entry(theirs, mine));
    }

    @Test
    void pairsNothingWhenNothingIsShadowed() throws IOException {
        adapter(own, "alpha", "agent");
        adapter(packaged, "beta", "agent");

        assertThat(new AgentDirectory(List.of(own, packaged)).shadowedBy()).isEmpty();
    }

    @Test
    void listsAnAdapterWhoseDescribeFailsWithItsRefusal() throws IOException {
        final Path broken = Files.createDirectories(own.resolve("broken")).resolve("adapter");
        Files.writeString(broken, "#!/bin/sh\necho nonsense\n");
        Files.setPosixFilePermissions(broken, PosixFilePermissions.fromString("rwx------"));

        final var found = new AgentDirectory(List.of(own)).found();

        assertThat(found).singleElement().satisfies(each -> assertThat(each.usable()).isFalse());
        assertThat(new AgentDirectory(List.of(own)).executables()).isEmpty();
    }

    @Test
    void doesNotFindAProgramLeftInAnOldDirectory() throws IOException {
        final Path old = Files.createDirectories(own.resolve("agents")).resolve("porelo-agent-x");
        Files.writeString(old, "#!/bin/sh\n");
        Files.setPosixFilePermissions(old, PosixFilePermissions.fromString("rwx------"));

        assertThat(new AgentDirectory(List.of(own)).executables()).isEmpty();
        assertThat(new AgentDirectory(List.of(own.resolve("agents"))).executables()).isEmpty();
    }

    @Test
    void survivesALocationThatDoesNotExist() throws IOException {
        final Path mine = adapter(own, "alpha", "agent");

        assertThat(new AgentDirectory(List.of(own.resolve("absent"), own)).executables())
                .containsExactly(mine);
    }
}
