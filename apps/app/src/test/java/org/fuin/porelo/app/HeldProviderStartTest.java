package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.task.StartCheck;
import org.fuin.porelo.vault.KernelKeyring;
import org.fuin.porelo.vault.VaultEntry;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests which provider's credential a start uses, by what the vault holds and what was named. */
class HeldProviderStartTest {

    private static StartCheck.Result start(
            final Path dir,
            final List<String> held,
            final @Nullable String agent,
            final @Nullable String provider)
            throws Exception {
        final Map<String, VaultEntry> entries = new HashMap<>();
        held.forEach(name -> entries.put(name, VaultEntry.of("made-up-value")));
        return start(dir, entries, agent, provider);
    }

    private static StartCheck.Result start(
            final Path dir,
            final Map<String, VaultEntry> entries,
            final @Nullable String agent,
            final @Nullable String provider)
            throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(
                KernelKeyring.available(), "no kernel keyring here");
        final PoreloContext context = SignInOrderTest.context(dir);
        AgentChoiceTest.provider(context, "alpha", "spoken");
        java.nio.file.Files.writeString(
                context.paths().xdg().data().resolve("providers/alpha.yaml"),
                "unbrokerable: { oauth: \"alpha takes a key\" }\n",
                java.nio.file.StandardOpenOption.APPEND);
        AgentChoiceTest.provider(context, "beta", "spoken");
        AgentChoiceTest.installed(context, "only", AgentChoiceTest.NOT_SIGNED_IN);
        final KernelKeyring keyring = AgentChoiceTest.openVault(context, entries);
        try {
            return SignInOrderTest.start(context, dir, agent, provider);
        } finally {
            keyring.forget();
        }
    }

    /** Harm: the window names the agent, and one signed in elsewhere never starts from there. */
    @Test
    void aNamedAgentStartsWithTheOtherProviderTheVaultHolds(@TempDir final Path dir)
            throws Exception {
        final StartCheck.Result result = start(dir, List.of("beta"), "only", null);

        assertThat(result.outcome()).as(result.detail()).isEqualTo(StartCheck.Outcome.READY);
        assertThat(result.provider()).isEqualTo("beta");
    }

    @Test
    void theDefaultProviderIsUsedWhereTheVaultHoldsBoth(@TempDir final Path dir) throws Exception {
        final StartCheck.Result result = start(dir, List.of("alpha", "beta"), "only", null);

        assertThat(result.outcome()).as(result.detail()).isEqualTo(StartCheck.Outcome.READY);
        assertThat(result.provider()).isEqualTo("alpha");
    }

    /** Harm: a run is paid for by an account its caller did not name. */
    @Test
    void aNamedProviderIsNeverReplacedByOneTheVaultHolds(@TempDir final Path dir) throws Exception {
        for (final String agent : new String[] {"only", null}) {
            final StartCheck.Result result =
                    start(
                            java.nio.file.Files.createDirectories(dir.resolve("for-" + agent)),
                            List.of("beta"),
                            agent,
                            "alpha");

            assertThat(result.outcome())
                    .as("agent named: " + agent)
                    .isEqualTo(StartCheck.Outcome.CREDENTIAL_MISSING);
            assertThat(result.provider()).isEqualTo("alpha");
            assertThat(result.detail()).contains("no credential for 'alpha'");
        }
    }

    /** Harm: a sign-in no start can use hides the key beside it that works. */
    @Test
    void aCredentialTheBrokerCannotCarryIsPassedOverForOneItCan(@TempDir final Path dir)
            throws Exception {
        for (final String agent : new String[] {"only", null}) {
            final Path here = java.nio.file.Files.createDirectories(dir.resolve("for-" + agent));
            final StartCheck.Result result =
                    start(
                            here,
                            Map.of("alpha", signIn(), "beta", VaultEntry.of("made-up-value")),
                            agent,
                            null);

            assertThat(result.outcome())
                    .as("agent named: " + agent + ", " + result.detail())
                    .isEqualTo(StartCheck.Outcome.READY);
            assertThat(result.provider()).isEqualTo("beta");
        }
    }

    @Test
    void aCredentialTheBrokerCannotCarryIsStillWhatTheRefusalNamesWhereItIsAlone(
            @TempDir final Path dir) throws Exception {
        final StartCheck.Result result = start(dir, Map.of("alpha", signIn()), "only", null);

        assertThat(result.outcome()).isEqualTo(StartCheck.Outcome.CREDENTIAL_UNUSABLE);
        assertThat(result.provider()).isEqualTo("alpha");
    }

    private static VaultEntry signIn() {
        return new VaultEntry("made-up-value", "oauth", Map.of());
    }

    @Test
    void withNoneHeldTheRefusalNamesTheDefaultProvider(@TempDir final Path dir) throws Exception {
        final StartCheck.Result result = start(dir, List.of("unrelated"), "only", null);

        assertThat(result.outcome()).isEqualTo(StartCheck.Outcome.CREDENTIAL_MISSING);
        assertThat(result.provider()).isEqualTo("alpha");
        assertThat(result.detail()).contains("no credential for 'alpha'");
    }
}
