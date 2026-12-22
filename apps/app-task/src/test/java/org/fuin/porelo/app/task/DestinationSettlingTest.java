package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.agent.api.InstalledAgent;
import org.fuin.porelo.agent.api.InstalledAgents;
import org.fuin.porelo.app.base.Destination;
import org.fuin.porelo.wire.TaskMode;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests {@link DestinationSettling} alone, over fake ports and an agent that only describes itself.
 */
class DestinationSettlingTest {

    private static final Destination FORGE_A =
            new Destination(
                    "forge-a", "Forge A", "https://forge-a.example", "Authorization", "", null);

    @TempDir Path dir;

    private final List<String> seen = new ArrayList<>();

    private final Map<String, Destination> declared = new LinkedHashMap<>();

    private boolean unavailable;

    private StartResult.@Nullable Refused credential;

    private boolean reviewer;

    private @Nullable String refusal;

    private StepOutcome<DestinationsSettled> run(
            final InstalledAgents installed, final Map<String, String> declaredOrAdded) {
        final LaunchRequest request = AgentSideFixture.request(TaskMode.AGENT, Map.of(), false);
        return new DestinationSettling(
                        AgentSideFixture.selection(installed, request, false),
                        new DestinationSettling.Ports() {
                            @Override
                            public void atCredentials() {
                                seen.add("credentials");
                            }

                            @Override
                            public boolean credentialUnavailable(
                                    final @Nullable InstalledAgent agent) {
                                return unavailable;
                            }

                            @Override
                            public void openIfShut(final boolean needed) {
                                seen.add("open " + needed);
                            }

                            @Override
                            public StartResult.@Nullable Refused credentialRefusal(
                                    final @Nullable InstalledAgent agent) {
                                seen.add("refusal");
                                return credential;
                            }

                            @Override
                            public @Nullable String kindOf(final String name) {
                                return "api-key";
                            }

                            @Override
                            public @Nullable Destination resolve(
                                    final String name, final @Nullable String kind) {
                                seen.add("resolve " + name + " " + kind);
                                return declared.get(name);
                            }

                            @Override
                            public @Nullable String refusal(final String name) {
                                return refusal;
                            }

                            @Override
                            public Path destinationsFile() {
                                return dir.resolve("destinations");
                            }

                            @Override
                            public Map<String, Destination> given(
                                    final Map<String, Destination> resolved) {
                                return reviewer ? Map.of() : resolved;
                            }
                        })
                .run(new DestinationsAsked(installed, declaredOrAdded), new RecordedNotices());
    }

    @Test
    void aStartThatNamesNothingAndHasItsCredentialDoesNotOpenAShutVaultAndSettlesNothing() {
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            final StepOutcome<DestinationsSettled> outcome = run(installed, Map.of());

            assertThat(outcome)
                    .isEqualTo(new StepOutcome.GoOn<>(new DestinationsSettled(Map.of())));
        }
        assertThat(seen).containsExactly("credentials", "open false", "refusal");
    }

    @Test
    void anAgentCredentialThatIsNotPresentOpensAShutVault() {
        unavailable = true;
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            run(installed, Map.of());
        }
        assertThat(seen).startsWith("credentials", "open true");
    }

    @Test
    void aNamedCredentialIsResolvedByItsDestinationAndItsKind() {
        declared.put("forge-a", FORGE_A);
        final Map<String, String> named = new LinkedHashMap<>();
        named.put("forge", "forge-a");
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            final StepOutcome<DestinationsSettled> outcome = run(installed, named);

            assertThat(((StepOutcome.GoOn<DestinationsSettled>) outcome).value().extras())
                    .containsExactly(Map.entry("forge", FORGE_A));
        }
        assertThat(seen).contains("open true", "resolve forge-a api-key");
    }

    @Test
    void aReviewerIsGivenNoneOfThem() {
        declared.put("forge-a", FORGE_A);
        reviewer = true;
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            final StepOutcome<DestinationsSettled> outcome =
                    run(installed, Map.of("forge", "forge-a"));

            assertThat(((StepOutcome.GoOn<DestinationsSettled>) outcome).value().extras())
                    .isEmpty();
        }
    }

    @Test
    void aDestinationNobodyDeclaredRefusesNamingTheFileToDeclareItIn() {
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            final StartResult.Refused refused =
                    AgentSideFixture.refusal(run(installed, Map.of("forge", "forge-a")));

            assertThat(refused.reason()).isEqualTo(StartRefusal.CREDENTIAL_REFUSED);
            assertThat(refused.detail())
                    .containsExactly(
                            "the project names credential 'forge' for 'forge-a', and no destination"
                                    + " or provider of that name is declared here",
                            "nothing was created; declare it in "
                                    + dir.resolve("destinations")
                                    + ", or correct the project file");
            assertThat(refused.nothingCreated()).isFalse();
        }
    }

    @Test
    void aCredentialRefusedOnceTheVaultIsOpenIsTheRefusalAsItIsAndNothingIsResolved() {
        credential =
                new StartResult.Refused(
                        StartRefusal.CREDENTIAL_REFUSED, List.of("the key is refused"), true);
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            assertThat(AgentSideFixture.refusal(run(installed, Map.of("forge", "forge-a"))))
                    .isSameAs(credential);
        }
        assertThat(seen).noneMatch(line -> line.startsWith("resolve"));
    }

    /** Harm: the person declares a second file while the refused one keeps the password. */
    @Test
    void aDestinationWhoseFileIsRefusedIsSaidAsThatAndPointsToDoctor() {
        refusal = "its file is refused";
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            final StartResult.Refused refused =
                    AgentSideFixture.refusal(run(installed, Map.of("forge", "forge-a")));

            assertThat(refused.reason()).isEqualTo(StartRefusal.CREDENTIAL_REFUSED);
            assertThat(String.join("\n", refused.detail()))
                    .contains("'forge-a', and its file is refused", "porelo doctor")
                    .doesNotContain("is declared here", "declare it in");
        }
    }
}
