package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.VaultEntry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Which tasks hold a forge token of the host's forge, as the daemon reads it to hold the forge.
 * Harm guarded: a shut vault read as "no task holds one", so the daemon lets the forge go under a
 * running task that still pushes to it.
 */
class TaskSecretsForgeTokensTest {

    private static final char[] PASSPHRASE = "correct horse battery staple".toCharArray();

    @TempDir Path dir;

    private PoreloContext context() {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        return new PoreloContext(
                new FakeCommandRunner(), new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0);
    }

    private static void write(final PoreloContext context) throws Exception {
        Files.createDirectories(context.vault().path().getParent());
        context.vault()
                .write(
                        Map.of(
                                TaskSecrets.PREFIX + "porelo-p-a/forge-token",
                                VaultEntry.of("token-a"),
                                TaskSecrets.PREFIX + "porelo-p-b/forge-token",
                                VaultEntry.of("token-b"),
                                TaskSecrets.PREFIX + "porelo-p-c/signing-key",
                                VaultEntry.of("seed")),
                        PASSPHRASE.clone());
    }

    @Test
    void anOpenVaultNamesEveryTaskThatHoldsAForgeToken() throws Exception {
        final PoreloContext context = context().asking(prompt -> PASSPHRASE.clone());
        write(context);
        assertThat(context.openerAsking(false, new PrintWriter(new StringWriter()))).isPresent();
        try {
            assertThat(new TaskSecrets(context).withForgeToken())
                    .hasValueSatisfying(
                            found ->
                                    assertThat(found)
                                            .containsExactlyInAnyOrder("porelo-p-a", "porelo-p-b"));
        } finally {
            context.forgetTyped();
        }
    }

    @Test
    void aShutVaultSaysNothingAndNoVaultHoldsNone() throws Exception {
        final PoreloContext none = context();
        assertThat(new TaskSecrets(none).withForgeToken()).hasValue(java.util.Set.of());

        write(none);
        assertThat(new TaskSecrets(none).withForgeToken())
                .as("shut: nothing can be said of the tokens")
                .isEmpty();
    }
}
