package org.fuin.porelo.core.project;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.StringReader;
import java.util.Map;
import org.fuin.porelo.core.project.file.ProjectFileReader;
import org.fuin.porelo.core.project.file.ProjectFileWriter;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.core.project.file.RepositoryFileReader;
import org.junit.jupiter.api.Test;

/**
 * The project file's {@code mcp_servers}. Harm: a file that starts a program on the host, or two
 * servers an agent or a task's variables take for one, so a token reaches the wrong one.
 */
class McpServersTest {

    private static final String HEAD =
            """
            project:
              name: shop
              security_class: guarded
            image:
              from: ubuntu:24.04
            """;

    private static Project read(final String text) {
        return ProjectReader.read(new StringReader(text), "project.yml");
    }

    @Test
    void namesEachServerWithItsDestinationInTheOrderWrittenAndSurvivesAnEdit() {
        final String text = HEAD + "mcp_servers:\n  search: brave\n  docs: vendor-docs\n";

        assertThat(read(text).mcpServers().keySet()).containsExactly("search", "docs");
        assertThat(
                        ProjectFileWriter.write(
                                ProjectFileReader.read(
                                        new StringReader(text), "project.yml", null)))
                .contains("mcp_servers", "vendor-docs");
        assertThat(read(HEAD).mcpServers()).isEqualTo(Map.of());
    }

    @Test
    void aCommandIsRefusedNamingTheKey() {
        for (final String command :
                java.util.List.of(
                        "npx some-server",
                        "/usr/bin/some-server",
                        "\"\"",
                        "{command: some-server}",
                        "[some-server, --stdio]")) {
            assertRefused("mcp_servers:\n  search: " + command + "\n", "mcp_servers.search");
        }
    }

    @Test
    void namesThatBecomeOneAreRefusedNamingBothAlsoAcrossCredentials() {
        assertRefused("mcp_servers: {a-b: x, a_b: y}\n", "'mcp_servers.a-b'", "'mcp_servers.a_b'");
        assertRefused(
                "credentials: {a-b: x}\nmcp_servers: {a_b: y}\n",
                "'credentials.a-b'",
                "'mcp_servers.a_b'");
        assertRefused(
                "credentials: {a: x}\nmcp_servers: {a: y}\n", "'mcp_servers.a'", "'credentials.a'");
        assertRefused("signed: [a]\nmcp_servers: {a: y}\n", "'mcp_servers.a'", "'signed'");
        assertRefused("mcp_servers: {a: x, a: y}\n", "a");
    }

    @Test
    void anOfflineProjectAndARepositorysOwnFileNameNone() {
        assertThatThrownBy(() -> read(HEAD.replace("guarded", "offline") + "mcp_servers: {a: x}\n"))
                .hasMessageContaining("mcp_servers")
                .hasMessageContaining("offline");
        assertThatThrownBy(
                        () ->
                                RepositoryFileReader.readBesideSettings(
                                        new StringReader("mcp_servers: {a: x}\n"),
                                        "porelo.yml",
                                        null))
                .hasMessageContaining("mcp_servers");
    }

    private static void assertRefused(final String section, final String... named) {
        assertThatThrownBy(() -> read(HEAD + section)).as(section).hasMessageContainingAll(named);
    }
}
