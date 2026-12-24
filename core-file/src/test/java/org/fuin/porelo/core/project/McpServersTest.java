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
    void aServersToolsAreReleasedByNameAndPatternUnderTheNameItHasThere() {
        final String servers = "mcp_servers: {my_search: brave, docs: vendor-docs}\n";
        final String tools =
                "tools:\n  my_search:\n    tools: [read_a]\n    patterns: [\"list_.*\"]\n"
                        + "    resources: {names: [\"doc://a\"]}\n    sampling: true\n";
        final ToolReleases released = releases(HEAD + servers + tools);

        assertThat(released.names()).containsExactlyInAnyOrder("my_search", "docs");
        assertThat(released.releases()).containsOnlyKeys("my_search");
        final ToolRelease search = released.releases().get("my_search");
        assertThat(search.allows(ToolRelease.Kind.TOOL, "read_a", null)).isTrue();
        assertThat(search.allows(ToolRelease.Kind.TOOL, "list_x", null)).isTrue();
        assertThat(search.allows(ToolRelease.Kind.TOOL, "write_a", null)).isFalse();
        assertThat(search.sampling()).isTrue();
        assertThat(ProjectReader.endpoint(new StringReader(HEAD + servers + tools), "project.yml"))
                .as("no endpoint of the task's own comes with it")
                .isEmpty();
        assertThat(
                        ProjectReader.endpoint(
                                        new StringReader(
                                                HEAD + "signed: [svc-a]\n" + servers + tools),
                                        "project.yml")
                                .orElseThrow()
                                .releases())
                .as("what a task's own start is held to")
                .containsOnlyKeys("my_search");
        assertThat(releases(HEAD + "signed: [svc-a]\n" + servers).names())
                .containsExactlyInAnyOrder("svc-a", "my_search", "docs");
    }

    @Test
    void accessUnderAServersNameIsRefusedNamingTheKey() {
        final String servers = "signed: [svc-a]\nmcp_servers: {search: brave}\ntools:\n";
        assertRefused(
                servers + "  search: {access: read}\n", "'tools.search.access'", "'mcp_servers'");
        assertRefused(servers + "  search: {tools: [a], access: write}\n", "'tools.search.access'");
        assertRefused(servers + "  other: {tools: [a]}\n", "'tools.other'", "'mcp_servers'");
        assertThat(read(HEAD + servers + "  svc-a: {access: read}\n"))
                .as("a service of Porelo's own")
                .isNotNull();
    }

    private static ToolReleases releases(final String text) {
        return ProjectReader.releases(new StringReader(text), "project.yml");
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
