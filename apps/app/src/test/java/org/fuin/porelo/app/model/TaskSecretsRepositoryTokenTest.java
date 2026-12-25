package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.VaultEntry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * That a task keeps the token of its package repositories for a reboot. Harm guarded: a task that
 * has nothing but a package repository is told it can come back, and cannot.
 */
class TaskSecretsRepositoryTokenTest {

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

    private static final String CONTAINER = "porelo-p-a";

    private static final TaskSecrets.Tokens ONLY_REPOSITORIES =
            new TaskSecrets.Tokens(null, null, Map.of(), "marker");

    @Test
    void theTokenOfATaskWithNothingButARepositoryIsKept() throws Exception {
        final PoreloContext context = context().asking(prompt -> PASSPHRASE.clone());
        Files.createDirectories(context.vault().path().getParent());
        context.vault().write(Map.of(), PASSPHRASE.clone());
        assertThat(context.openerAsking(false, new PrintWriter(new StringWriter()))).isPresent();
        try {
            final TaskSecrets secrets = new TaskSecrets(context);

            assertThat(secrets.keep(CONTAINER, ONLY_REPOSITORIES, Set.of(CONTAINER))).isEmpty();

            assertThat(context.vault().read(context.opener().orElseThrow()).values())
                    .extracting(VaultEntry::value)
                    .containsExactly("marker");
        } finally {
            context.forgetTyped();
        }
    }

    @Test
    void withoutAnOpenVaultItSaysTheTaskCannotComeBack() throws Exception {
        final PoreloContext context = context();
        final TaskSecrets secrets = new TaskSecrets(context);
        assertThat(secrets.keep(CONTAINER, ONLY_REPOSITORIES, Set.of(CONTAINER)))
                .contains("not there", "cannot come back");

        Files.createDirectories(context.vault().path().getParent());
        context.vault().write(Map.of(), PASSPHRASE.clone());
        assertThat(secrets.keep(CONTAINER, ONLY_REPOSITORIES, Set.of(CONTAINER)))
                .contains("locked", "cannot come back");
    }
}
