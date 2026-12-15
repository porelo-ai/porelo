package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.fuin.porelo.agent.api.Credential;
import org.fuin.porelo.app.kernel.CredentialHeaders;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.VaultFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests for {@link LoginCredentials}: an agent's own sign-in kept whole. */
class LoginRenewalTest {

    private static final char[] PASSPHRASE = "correct horse battery staple".toCharArray();

    private static final Instant NOW = Instant.parse("2026-10-01T12:00:00Z");

    private String tokenUrl() {
        return "https://auth.example.com/v1/oauth/token";
    }

    private Credential signIn(final Instant ends) {
        return new Credential(
                "oauth",
                "at-1",
                Map.of(
                        Credential.REFRESH_TOKEN,
                        "rt-1",
                        Credential.EXPIRES_AT,
                        String.valueOf(ends.toEpochMilli()),
                        Credential.TOKEN_URL,
                        tokenUrl(),
                        Credential.CLIENT_ID,
                        "the-agents-client"));
    }

    private VaultFile vault(final Path dir, final Credential credential, final boolean own) {
        final VaultFile vault = new VaultFile(dir.resolve("vault.bin"));
        final Map<String, VaultEntry> entries = new LinkedHashMap<>();
        LoginCredentials.put(entries, "provider-a", credential, own);
        vault.write(entries, PASSPHRASE);
        return vault;
    }

    @Test
    void keepsWhatASignInLeftWithTheRefreshTokenHiddenBesideIt(@TempDir Path dir) {

        // Kept whole: both used to keep the token and its type and drop the rest, so nothing could
        // renew it.
        final Map<String, VaultEntry> entries =
                vault(dir, signIn(NOW.plusSeconds(3600)), true).read(PASSPHRASE);

        assertThat(entries.get("provider-a").value()).isEqualTo("at-1");
        assertThat(entries.get("provider-a").settings())
                .containsEntry("expires_at", "2026-10-01T13:00:00Z")
                .containsEntry("token_url", tokenUrl())
                .containsEntry("client_id", "the-agents-client")
                .doesNotContainValue("rt-1");
        assertThat(entries.get(TaskSecrets.GRANT_PREFIX + "provider-a"))
                .isEqualTo(new VaultEntry("rt-1", "refresh-token", Map.of()));
    }

    @Test
    void keepsTheAttributesItsProviderSendsBesideTheTokenAndNoOther(@TempDir Path dir)
            throws Exception {

        // A provider that wants the account on every request refuses a request without it, and a
        // sign-in renewed once must still carry it; an attribute nobody named may be a secret.
        final Credential signIn = signIn(NOW.plusSeconds(30));
        final Map<String, String> attributes = new LinkedHashMap<>(signIn.attributes());
        attributes.put("account_id", "the-account");
        attributes.put("id_token", "a-token-nobody-asked-for");
        attributes.put("org_id", "x".repeat(300));
        final VaultFile vault = new VaultFile(dir.resolve("vault.bin"));
        final Map<String, VaultEntry> entries = new LinkedHashMap<>();
        LoginCredentials.put(
                entries,
                "provider-a",
                new Credential(signIn.type(), signIn.secret(), attributes),
                true,
                java.util.Set.of("account_id", "org_id"));
        vault.write(entries, PASSPHRASE);

        assertThat(vault.read(PASSPHRASE).get("provider-a").settings())
                .as("as stored")
                .containsEntry("account_id", "the-account")
                .doesNotContainValue("a-token-nobody-asked-for")
                .as("a value too long for a header is a token, never a printed setting")
                .doesNotContainKey("org_id");
    }

    @Test
    void aCredentialLackingWhatItsProviderSendsBesideTheTokenIsRefusedBeforeUse() {

        // Sent without it, the provider answers as for a wrong sign-in; a value with a line break
        // in it would write a header of its own into the request.
        final Map<String, String> headers = Map.of("ChatGPT-Account-Id", "account_id");

        assertThat(CredentialHeaders.lacking(null, headers))
                .as("nothing stored")
                .isEqualTo("account_id");
        assertThat(CredentialHeaders.lacking(new VaultEntry("at", "oauth", Map.of()), headers))
                .as("a sign-in kept before the setting was")
                .isEqualTo("account_id");
        assertThat(
                        CredentialHeaders.lacking(
                                new VaultEntry(
                                        "at", "oauth", Map.of("account_id", "a\r\nX-Other: b")),
                                headers))
                .as("a value that is no header value")
                .isEqualTo("account_id");
        assertThat(
                        CredentialHeaders.lacking(
                                new VaultEntry("at", "oauth", Map.of("account_id", "the-account")),
                                headers))
                .as("a sign-in that has it")
                .isNull();
        assertThat(CredentialHeaders.lacking(null, Map.of()))
                .as("a provider that wants nothing beside the token")
                .isNull();
    }

    @Test
    void keepsAnImportsEndButNeverWhatWouldRenewIt(@TempDir Path dir) {

        // An import copies what the agent on this machine keeps renewing; renewing the copy would
        // spend the refresh token the developer's own session renews with.
        final Map<String, VaultEntry> entries =
                vault(dir, signIn(NOW.plusSeconds(3600)), false).read(PASSPHRASE);

        assertThat(entries.get("provider-a").settings()).containsOnlyKeys("expires_at");
        assertThat(entries).doesNotContainKey(TaskSecrets.GRANT_PREFIX + "provider-a");
        assertThat(LoginCredentials.renewable(entries.get("provider-a"))).isFalse();
    }

    private static void assertNoSecretValues(final String... streams) {
        for (final String stream : streams) {
            for (final String secret :
                    new String[] {"at-1", "at-2", "rt-1", "rt-2", "client-secret-1"}) {
                assertThat(stream.contains(secret))
                        .as("no output exposes a sign-in secret")
                        .isFalse();
            }
        }
    }
}
