package org.fuin.porelo.app.vault;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.fuin.porelo.agent.api.AgentDefinitionReader;
import org.fuin.porelo.agent.api.Credential;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.runtime.container.RunAnswer;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.VaultFile;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LoginStoreTest {
    private static final char[] PASSPHRASE = "fake-passphrase".toCharArray();
    private static final Credential TOKEN = Credential.of("oauth", "fake-token");

    private PoreloContext context(Path dir) {
        return new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                        command -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                .withLimits(LimitFactors.parse("polling=0.1"));
    }

    private AgentLogin.Signing signing() {
        final var definition =
                AgentDefinitionReader.read(
                        new StringReader(
                                """
                                name: example
                                binary: echo
                                git_identity:
                                  name: Example
                                  email: noreply@example.com
                                headless:
                                  prompt_flag: '-p'
                                config_dir: ~/.example
                                login:
                                  arguments: [marker]
                                """),
                        "test.yaml");
        return new AgentLogin.Signing("example", definition, path -> Optional.of(TOKEN));
    }

    @Test
    void theWatchAndTheEndStoreOnceWithTheOriginalOpener(@TempDir Path dir) throws Exception {
        final var context = context(dir);
        context.vault().write(new LinkedHashMap<>(), PASSPHRASE.clone());
        final byte[] share = new byte[32];
        Arrays.fill(share, (byte) 7);
        final var passphrase = VaultFile.Opener.passphrase(PASSPHRASE.clone());
        final String slot =
                context.vault().enroll(passphrase, share.clone(), "device", "USER_SCOPED").id();
        final var opener = VaultFile.Opener.share(share.clone());
        final var found = new AtomicReference<Credential>();
        final var stored = new AtomicReference<AgentLogin.Result>();
        final var ending = new LoginStore.Ending();
        final Path copies = Files.createDirectory(dir.resolve("copies"));

        new LoginStore(context, AgentLogin.Parts.of(context))
                .watchFor(
                        context.runtime(),
                        signing(),
                        "porelo-login-1000000000001",
                        "~/.example",
                        copies,
                        found,
                        stored,
                        new AtomicBoolean(),
                        ending,
                        opener,
                        copies.resolve("exit"),
                        new AtomicReference<>());
        assertThat(stored.get().outcome()).isEqualTo(AgentLogin.Outcome.STORED);
        // A second store would now fail: the opener that the watch used no longer opens the vault.
        context.vault().revoke(passphrase, slot);
        final var result =
                new LoginStore(context, AgentLogin.Parts.of(context))
                        .collected(
                                context.runtime(),
                                signing(),
                                "porelo-login-1000000000001",
                                "~/.example",
                                opener,
                                null,
                                new PrintWriter(new StringWriter()),
                                copies,
                                found,
                                stored,
                                0,
                                LoginSweeps.Waited.ENDED);

        assertThat(result).isSameAs(stored.get());
        assertThat(context.vault().read(PASSPHRASE.clone()).keySet()).containsExactly("example");
        assertThat(context.vault().read(PASSPHRASE.clone()).get("example").value())
                .isEqualTo(TOKEN.secret());
        assertThat(
                        Arrays.stream(AgentLogin.Result.class.getRecordComponents())
                                .map(java.lang.reflect.RecordComponent::getName))
                .containsExactly("outcome", "name", "type", "length", "detail");
        assertThat(List.of(result.name(), result.type(), result.detail(), result.toString()))
                .allSatisfy(value -> assertThat(value).doesNotContain(TOKEN.secret()));
        assertThat(result.length()).isEqualTo(TOKEN.secret().length());
    }

    @Test
    void saysVaultLockedWhenTheOriginalOpenerStopsOpening(@TempDir Path dir) {
        final var context = context(dir);
        context.vault().write(new LinkedHashMap<>(), PASSPHRASE.clone());

        final var result =
                new LoginStore(context, AgentLogin.Parts.of(context))
                        .store(
                                signing(),
                                TOKEN,
                                VaultFile.Opener.passphrase("no-longer-opens".toCharArray()));

        assertThat(result.outcome()).isEqualTo(AgentLogin.Outcome.VAULT_LOCKED);
        assertThat(result.detail())
                .contains("the vault was locked during the sign-in")
                .doesNotContain(TOKEN.secret());
        assertThat(context.vault().read(PASSPHRASE.clone())).isEmpty();
    }

    @Test
    void detachAndCollectionKeepTheirSingleSynchronizedDecision() {
        final var ending = new LoginStore.Ending();
        assertThat(ending.detach(() -> RunAnswer.RUNS)).isEqualTo(LoginStore.Ending.Left.LEFT);
        ending.take(
                () -> {
                    throw new AssertionError("a detached sign-in must store nothing");
                });
        final var taken = new LoginStore.Ending();
        final var found = new AtomicBoolean();
        taken.take(() -> found.set(true));
        assertThat(taken.detach(() -> RunAnswer.RUNS)).isEqualTo(LoginStore.Ending.Left.STAYED);
        assertThat(found).isTrue();
    }

    @Test
    void aLoginTheRuntimeCannotSayStillRunsStoresNothingNewAndIsNoDetach() {
        // Harm: a credential stored from a login whose end nobody could see, or a failed question
        // said as the person's own leaving.
        final var ending = new LoginStore.Ending();

        assertThat(ending.detach(() -> RunAnswer.UNANSWERED))
                .isEqualTo(LoginStore.Ending.Left.UNASKED);
        ending.take(
                () -> {
                    throw new AssertionError("nothing found after the question is stored");
                });
        final var taken = new LoginStore.Ending();
        final var kept = new AtomicBoolean();
        taken.take(() -> kept.set(true));
        assertThat(taken.detach(() -> RunAnswer.UNANSWERED))
                .as("a credential taken before the question is kept")
                .isEqualTo(LoginStore.Ending.Left.STAYED);
        assertThat(kept).isTrue();
    }
}
