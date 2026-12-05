package org.fuin.porelo.packagecheck;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class AgentLayoutTest {

    private final Reports out = new Reports();

    @Test
    void passesAnAgentPackagedAsAnAdapter() {
        AgentLayout.check(
                "the agent deb",
                List.of(
                        "/usr/libexec/porelo/adapters/x/adapter",
                        "/usr/share/porelo/sbom/porelo-agent-x.cdx.json"),
                out.report);

        assertThat(out.report.failures()).as(out.text()).isZero();
        assertThat(out.text()).contains("/usr/libexec/porelo/adapters/x/adapter");
    }

    @Test
    void failsAPackageWithoutAnAdapter() {
        AgentLayout.check("the agent rpm", List.of("/usr/lib/porelo-agent-x/x"), out.report);

        assertThat(out.text())
                .contains(
                        "FAIL  the agent rpm installs 0 adapters under /usr/libexec/porelo/adapters/");
    }

    @Test
    void failsAPackageThatStillInstallsInAnOldDirectory() {
        AgentLayout.check(
                "the agent deb",
                List.of(
                        "/usr/libexec/porelo/agents/porelo-agent-x",
                        "/usr/libexec/porelo/adapters/x/adapter"),
                out.report);

        assertThat(out.text())
                .contains("FAIL  the agent deb installs /usr/libexec/porelo/agents/porelo-agent-x");
    }

    @Test
    void failsAPackageThatStillCarriesAnAgentDescription() {
        AgentLayout.check(
                "the agent deb",
                List.of(
                        "/usr/share/porelo/agents.d/x.yaml",
                        "/usr/libexec/porelo/adapters/x/adapter"),
                out.report);

        assertThat(out.text())
                .contains("FAIL  the agent deb installs /usr/share/porelo/agents.d/x.yaml");
    }
}
