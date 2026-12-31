package org.fuin.porelo.app.vault;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import org.fuin.porelo.agent.api.ProviderDefinition;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.ProviderCredentials;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.VaultFile;
import org.fuin.porelo.vault.oauth.TokenPurchase;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A credential nothing here renews, for a broker that runs on. Harm: a running task fails on a
 * sign-in that has ended although the person made a new one, or loses one that is still good.
 */
class RecordAsStoredTest {

    private static final char[] PASSPHRASE = "correct horse battery staple".toCharArray();

    private Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);

    /** What happens right after the broker read the time. */
    private Runnable afterRead = () -> {};

    @TempDir Path dir;

    private PoreloContext context;

    private ProviderDefinition provider;

    @BeforeEach
    void start() throws IOException {
        context = machine().asking(prompt -> PASSPHRASE.clone());
        final Path providers =
                Files.createDirectories(context.paths().xdg().data().resolve("providers"));
        Files.writeString(
                providers.resolve("example.yaml"),
                """
                name: example
                upstream: https://provider.example.org
                dialects: {dialect-a: ""}
                token_env: {_default: EXAMPLE_API_KEY}
                """);
        context.vault().write(Map.of(), PASSPHRASE);
        context.openerAsking(false, new PrintWriter(Writer.nullWriter()));
        provider = context.providers().get("example");
    }

    private PoreloContext machine() {
        return new PoreloContext(
                new FakeCommandRunner(),
                new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                arguments -> 0);
    }

    private void stored(final String token, final Instant ends) throws IOException {
        stored(ProviderCredentials.OAUTH, token, null, ends);
    }

    private ProviderCredentials.Held stored(
            final String kind,
            final String token,
            final Credential.Account account,
            final Instant ends)
            throws IOException {
        final ProviderCredentials credentials = new ProviderCredentials(context);
        final Credential record =
                credentials
                        .store(
                                provider,
                                new ProviderCredentials.Signed(
                                        kind, token, null, null, Map.of(), Map.of(), account, ends))
                        .record();
        return credentials.standing(record, VaultFile.Opener.passphrase(PASSPHRASE.clone()));
    }

    private RecordAsStored broker(final PoreloContext on, final ProviderCredentials.Held held) {
        return new RecordAsStored(
                on,
                held,
                RecordsState.of(on),
                on.vault().unlockCommand(),
                new Clock() {
                    @Override
                    public java.time.ZoneId getZone() {
                        return ZoneOffset.UTC;
                    }

                    @Override
                    public Clock withZone(final java.time.ZoneId zone) {
                        return this;
                    }

                    @Override
                    public Instant instant() {
                        final Instant read = now;
                        afterRead.run();
                        return read;
                    }
                },
                LimitFactors.DEFAULT);
    }

    @Test
    void aSignInIsUsedToItsEndAndANewOneTakesItsPlaceAtTheNextRequest() throws Exception {
        final RecordAsStored broker =
                broker(
                        context,
                        stored(ProviderCredentials.OAUTH, "marker-1", null, now.plusSeconds(30)));
        now = now.plusSeconds(29);
        assertThat(broker.current()).as("a second before its end").isEqualTo("marker-1");

        now = now.plusSeconds(1);
        assertThatThrownBy(broker::current)
                .isInstanceOf(TokenPurchase.Refused.class)
                .as("an Ended would ask people for an authorization")
                .isNotInstanceOf(TokenPurchase.Ended.class)
                .hasMessageContaining("'example' has ended")
                .as("a sign-in with its own renewal is one this broker does not take")
                .hasMessageContaining("porelo vault put example --type oauth")
                .hasMessageNotContaining("vault login")
                .hasMessageNotContaining("marker-1");
        // No time passes: the refusal just remembered must not hide it.
        stored("marker-2", now.plusSeconds(3600));

        assertThat(broker.current()).isEqualTo("marker-2");
    }

    /** Harm: a token goes out after its end, since the look for a new one took its time. */
    @Test
    void aSignInThatEndsWhileTheRecordsAreReadIsNotSent() throws Exception {
        final RecordAsStored broker =
                broker(
                        context,
                        stored(ProviderCredentials.OAUTH, "marker-1", null, now.plusSeconds(30)));
        stored("marker-2", now.plusSeconds(30));
        afterRead =
                () -> {
                    afterRead = () -> {};
                    now = now.plusSeconds(31);
                };

        assertThatThrownBy(broker::current)
                .isInstanceOf(TokenPurchase.Refused.class)
                .hasMessageContaining("'example' has ended")
                .hasMessageNotContaining("marker");
    }

    @Test
    void aNewSignInWithoutAnEndIsTakenAsItIs() throws Exception {
        final RecordAsStored broker =
                broker(
                        context,
                        stored(ProviderCredentials.OAUTH, "marker-1", null, now.plusSeconds(30)));
        now = now.plusSeconds(31);
        stored("marker-2", null);

        assertThat(broker.current()).isEqualTo("marker-2");
        now = now.plus(400, ChronoUnit.DAYS);
        assertThat(broker.current()).as("it never ends").isEqualTo("marker-2");
    }

    /** Harm: a key removed for being stolen is sent on after the person stored another. */
    @Test
    void aKeyWithoutAnEndIsReplacedByTheOneStoredAfterItWasRemoved() throws Exception {
        final RecordAsStored broker =
                broker(context, stored(ProviderCredentials.API_KEY, "marker-1", null, null));
        new ProviderCredentials(context)
                .forget(provider, VaultFile.Opener.passphrase(PASSPHRASE.clone()));
        assertThat(broker.current()).as("a running task keeps what it holds").isEqualTo("marker-1");

        stored(ProviderCredentials.API_KEY, "marker-2", null, null);

        assertThat(broker.current()).isEqualTo("marker-2");
    }

    @Test
    void aSignInOfAnotherAccountIsNotTakenAndTheRefusalNamesStoppingAndStarting() throws Exception {
        final RecordAsStored broker =
                broker(
                        context,
                        stored(
                                ProviderCredentials.OAUTH,
                                "marker-1",
                                new Credential.Account("1", "one"),
                                now.plusSeconds(30)));
        stored(
                ProviderCredentials.OAUTH,
                "marker-2",
                new Credential.Account("2", "two"),
                now.plusSeconds(3600));
        assertThat(broker.current()).as("the one it holds is still good").isEqualTo("marker-1");

        now = now.plusSeconds(31);

        assertThatThrownBy(broker::current)
                .isInstanceOf(TokenPurchase.Refused.class)
                .hasMessageContaining("porelo task stop")
                .hasMessageContaining("porelo task start")
                .hasMessageNotContaining("marker");
    }

    @Test
    void aLockedVaultTakesNothingThatIsStillGoodAndIsNamedOnceItEnded() throws Exception {
        final ProviderCredentials.Held held =
                stored(ProviderCredentials.OAUTH, "marker-1", null, now.plusSeconds(30));
        final PoreloContext locked = machine();
        final RecordAsStored broker = broker(locked, held);
        stored("marker-2", now.plusSeconds(3600));
        assertThat(broker.current()).isEqualTo("marker-1");

        now = now.plusSeconds(31);

        assertThatThrownBy(broker::current)
                .isInstanceOf(TokenPurchase.Refused.class)
                .hasMessageContaining("the vault is locked")
                .hasMessageContaining("porelo vault unlock");
    }
}
