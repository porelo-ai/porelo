package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.fuin.porelo.agent.api.AgentDefinition;
import org.fuin.porelo.agent.api.AgentDefinitionReader;
import org.fuin.porelo.agent.api.ProviderDefinition;
import org.fuin.porelo.agent.api.ProviderDirectory;
import org.fuin.porelo.app.agents.AgentSignIns;
import org.fuin.porelo.vault.VaultEntry;
import org.junit.jupiter.api.Test;

/**
 * Tests for {@link AgentSignIns}: a host's play stops for a sign-in exactly where this says one is
 * missing, so a wrong {@code signed_in} either starts a task with no credential or makes a person
 * sign in again for nothing.
 */
class AgentSignInsTest {

    private static final Path FIXTURES = Path.of("src", "test", "resources", "providers");

    private static final String SECRET = "not-a-real-key-0123456789";

    private static Map<String, ProviderDefinition> providers() {
        return new ProviderDirectory(List.of(FIXTURES)).all();
    }

    private static AgentSignIns.Found agent(String name, String providerBlock) {
        final AgentDefinition definition =
                AgentDefinitionReader.read(
                        new java.io.StringReader(
                                "name: "
                                        + name
                                        + """

                                binary: example-cli
                                git_identity:
                                  name: Example
                                  email: noreply@example.com
                                headless:
                                  prompt_flag: "-p"
                                """
                                        + providerBlock),
                        "test.yaml");
        return new AgentSignIns.Found(definition, Path.of("/usr/share/porelo/agents.d/" + name));
    }

    private static AgentSignIns.Found providerAAgent(String name) {
        return agent(
                name,
                """
                provider:
                  default: provider-a
                  dialect: dialect-a
                  endpoint: url
                """);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rows(Map<String, Object> report) {
        return (List<Map<String, Object>>) report.get("agents");
    }

    @Test
    void anOpenVaultSaysSignedInOnlyForTheAgentWhoseProviderEntryIsThere() {

        final Map<String, Object> report =
                AgentSignIns.report(
                        List.of(
                                providerAAgent("one"),
                                agent(
                                        "two",
                                        """
                                provider:
                                  default: provider-f
                                  dialect: dialect-b
                                  endpoint: url
                                """)),
                        providers(),
                        true,
                        Optional.of(Map.of("provider-a", VaultEntry.of(SECRET))));

        assertThat(report.get("vault")).as("the vault's state").isEqualTo("open");
        assertThat(rows(report))
                .as("each agent with the entry a login stores under")
                .extracting(row -> row.get("name"), row -> row.get("credential"))
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("one", "provider-a"),
                        org.assertj.core.groups.Tuple.tuple("two", "provider-f"));
        assertThat(rows(report))
                .as("signed in only where the vault holds that entry")
                .extracting(row -> row.get("signed_in"))
                .containsExactly(true, false);
    }

    @Test
    void anEntryUnderTheAgentsOwnNameIsNoSignInForItsProvider() {

        // A start does not look there, so a play that counted it would ask for no sign-in and the
        // start would be refused.
        final Map<String, Object> report =
                AgentSignIns.report(
                        List.of(providerAAgent("one")),
                        providers(),
                        true,
                        Optional.of(Map.of("one", VaultEntry.of(SECRET))));

        assertThat(rows(report).get(0))
                .as("the entry under the agent's name")
                .containsEntry("credential", "provider-a")
                .containsEntry("signed_in", false);
    }

    @Test
    void anAgentThatIsNotBrokeredSignsInUnderItsOwnName() {

        final Map<String, Object> report =
                AgentSignIns.report(
                        List.of(agent("direct", "")),
                        providers(),
                        true,
                        Optional.of(Map.of("direct", VaultEntry.of(SECRET))));

        assertThat(rows(report).get(0))
                .containsEntry("credential", "direct")
                .containsEntry("signed_in", true);
    }

    @Test
    void aShutVaultGivesNoAnswerRatherThanFalse() {

        // False would send a play to a sign-in the vault may already hold.
        final Map<String, Object> report =
                AgentSignIns.report(
                        List.of(providerAAgent("one")), providers(), true, Optional.empty());

        assertThat(report.get("vault")).as("the vault's state").isEqualTo("shut");
        assertThat(rows(report).get(0))
                .as("no signed_in while shut")
                .containsEntry("credential", "provider-a")
                .doesNotContainKey("signed_in");
    }

    @Test
    void noVaultIsSaidAsSuchAndGivesNoAnswer() {

        final Map<String, Object> report =
                AgentSignIns.report(
                        List.of(providerAAgent("one")), providers(), false, Optional.of(Map.of()));

        assertThat(report.get("vault")).as("the vault's state").isEqualTo("none");
        assertThat(rows(report).get(0))
                .as("no signed_in without a vault")
                .doesNotContainKey("signed_in");
    }

    @Test
    void anAgentWithNoDefaultProviderNamesNoEntry() {

        final Map<String, Object> report =
                AgentSignIns.report(
                        List.of(
                                agent(
                                        "open-ended",
                                        """
                                provider:
                                  dialect: dialect-b
                                  endpoint: url
                                """)),
                        providers(),
                        true,
                        Optional.of(Map.of()));

        assertThat(rows(report).get(0))
                .as("a start would have to choose a provider first")
                .containsOnlyKeys("name", "found_by", "flow");
    }

    @Test
    void aSignInLackingWhatItsProviderSendsBesideTheTokenIsNotSignedIn() {

        // A start refuses it and asks for a sign-in; a play told "signed in" would skip that and
        // start a task that is refused.
        final AgentSignIns.Found agent =
                agent(
                        "agent-a",
                        """
                provider:
                  default: provider-c
                  dialect: dialect-b
                  endpoint: url
                """);

        final Map<String, Object> without =
                AgentSignIns.report(
                        List.of(agent),
                        providers(),
                        true,
                        Optional.of(
                                Map.of("provider-c", new VaultEntry(SECRET, "oauth", Map.of()))));
        final Map<String, Object> with =
                AgentSignIns.report(
                        List.of(agent),
                        providers(),
                        true,
                        Optional.of(
                                Map.of(
                                        "provider-c",
                                        new VaultEntry(
                                                SECRET, "oauth", Map.of("account_id", "acct-1")))));

        assertThat(rows(without).get(0)).as("no account kept").containsEntry("signed_in", false);
        assertThat(rows(with).get(0)).as("the account kept").containsEntry("signed_in", true);
    }

    @Test
    void anAgentWhoseProviderCannotBeUsedNamesNoEntry() {

        // Its start is refused whatever the vault holds, so a play asking for a sign-in would ask
        // a person for nothing.
        final Map<String, Object> report =
                AgentSignIns.report(
                        List.of(
                                agent(
                                        "nowhere",
                                        """
                                provider:
                                  default: nowhere
                                  dialect: dialect-b
                                  endpoint: url
                                """)),
                        providers(),
                        true,
                        Optional.of(Map.of()));

        assertThat(rows(report).get(0)).containsOnlyKeys("name", "found_by", "flow");
    }

    @Test
    void everyAgentReportsItsFlowEvenWhenItsProviderCannotBeUsed() {
        final List<AgentSignIns.Found> agents =
                List.of(
                        agent("paste", "login:\n  flow: paste-code\n"),
                        agent("device", "login:\n  flow: device-code\n"),
                        agent("redirect", "login:\n  flow: loopback\n"),
                        agent("older", ""),
                        agent(
                                "unusable",
                                "login:\n  flow: loopback\nprovider:\n  dialect: dialect-b\n  endpoint: url\n"));

        for (final boolean vaultExists : List.of(false, true)) {
            final Map<String, Object> report =
                    AgentSignIns.report(agents, providers(), vaultExists, Optional.empty());

            assertThat(rows(report))
                    .as("the interface can choose a hint before the vault is open")
                    .extracting(row -> row.get("flow"))
                    .containsExactly("paste-code", "device-code", "loopback", "", "loopback");
        }
    }

    @Test
    void theReportCarriesNoCredentialValue() {

        final String json =
                org.fuin.porelo.wire.Json.write(
                        AgentSignIns.report(
                                List.of(providerAAgent("one")),
                                providers(),
                                true,
                                Optional.of(Map.of("provider-a", VaultEntry.of(SECRET)))));

        assertThat(json)
                .as("the printed report")
                .contains("\"signed_in\":true")
                .doesNotContain(SECRET);
    }
}
