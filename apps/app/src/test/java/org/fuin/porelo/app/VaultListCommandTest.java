package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.ProviderCredentials;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/** Tests for listing what the vault holds, a provider's sign-in as its record among it. */
class VaultListCommandTest {

    private final StringWriter out = new StringWriter();

    private final StringWriter err = new StringWriter();

    @AfterEach
    void forgetThePassphrase() {
        PoreloContext.forgetAsked();
    }

    private int execute(final PoreloContext context, final String... args) {
        final CommandLine cmd = PoreloCli.commandLine(context);
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(err));
        return cmd.execute(args);
    }

    @Test
    void aProvidersSignInIsListedByItsRecordWithItsSettingsAndNeverItsRefreshToken(
            @TempDir final Path dir) throws Exception {
        final PoreloContext context = GrantedProvider.open(dir, "http://127.0.0.1:9", false);
        new ProviderCredentials(context)
                .store(
                        GrantedProvider.provider(context),
                        new ProviderCredentials.Signed(
                                ProviderCredentials.OAUTH,
                                "token-marker",
                                "refresh-marker",
                                null,
                                Map.of(
                                        ProviderCredentials.TOKEN_URL,
                                        "https://provider.example.org/token",
                                        ProviderCredentials.CLIENT_ID,
                                        "client-one"),
                                Map.of("account-id", "acct-marker"),
                                null,
                                Instant.parse("2031-01-01T00:00:00Z")));

        assertThat(execute(context, "vault", "list")).as(err.toString()).isZero();

        assertThat(out.toString())
                .contains("example-oauth")
                .contains("  Type:       oauth")
                .contains("  Expires:    2031-01-01")
                .contains("tokenUrl = https://provider.example.org/token")
                .contains("clientId = client-one")
                .doesNotContain("the vault is empty")
                .doesNotContain("refresh-marker")
                .doesNotContain("token-marker")
                .doesNotContain("acct-marker");
    }
}
