package org.fuin.porelo.acceptance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** porelo-mcp's pin, and where its install puts it. */
class McpServerTest {

    // Harm: a run on an ARM machine installs programs of another processor, and every scenario
    // fails.
    @ParameterizedTest
    @CsvSource({"x86_64, amd64", "aarch64, arm64"})
    void theKitNamesBothPackagesForTheMachinesOwnProcessor(
            final String processor, final String deb) {
        final java.util.Properties origin =
                MessageFilter.of(processor, MessageFilter.origin(McpServer.PORELO_MCP));

        assertThat(origin.getProperty("artifactory")).as("Artifactory").startsWith("https://");
        assertThat(origin.getProperty("deb.name"))
                .as("the .deb's name")
                .isEqualTo("porelo-mcp_{version}_" + deb + ".deb");
        assertThat(origin.getProperty("rpm.name"))
                .as("the .rpm's name")
                .isEqualTo("porelo-mcp-{version}-1." + processor + ".rpm");
    }

    @Test
    void aProcessorWithoutPackagesIsNamed() {
        assertThatThrownBy(
                        () ->
                                MessageFilter.of(
                                        "riscv64", MessageFilter.origin(McpServer.PORELO_MCP)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("riscv64");
    }

    @Test
    void itGoesBesideTheAccountsOwnPorelodFromWhereThePackagesHoldIt() {
        final String command =
                MessageFilter.command(
                        McpServer.PORELO_MCP,
                        new MessageFilter.Override("/opt/porelo-mcp", "0".repeat(64)));

        assertThat(command)
                .contains("dir=\"$HOME/.local/bin\"")
                .contains("target=\"$dir/porelo-mcp\"")
                .contains("fail() { printf '%s: %s\\n' 'porelo-mcp'");
        assertThat(
                        MessageFilter.command(
                                McpServer.PORELO_MCP,
                                new MessageFilter.Published(
                                        new MessageFilter.Package(
                                                "https://packages.invalid/porelo-mcp.deb",
                                                "0".repeat(64)),
                                        new MessageFilter.Package(
                                                "https://packages.invalid/porelo-mcp.rpm",
                                                "0".repeat(64)))))
                .contains("\"$work/root/usr/bin/porelo-mcp\"");
    }

    @Test
    void anOverrideNamesItsOwnVariables() {
        final Throwable refused =
                org.assertj.core.api.Assertions.catchThrowable(
                        () ->
                                MessageFilter.source(
                                        McpServer.PORELO_MCP,
                                        new java.util.Properties(),
                                        Map.of("PORELO_ACCEPTANCE_MCP", "relative"),
                                        url -> {
                                            throw new java.io.IOException("not asked: " + url);
                                        }));

        assertThat(refused)
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("The MCP server porelo-mcp cannot be installed")
                .hasMessageContaining("PORELO_ACCEPTANCE_MCP_SHA256");
    }
}
