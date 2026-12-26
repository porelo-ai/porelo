package org.fuin.porelo.client;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.app.account.AccountConfig;
import org.fuin.porelo.app.account.HostVaultConnection;
import org.fuin.porelo.app.account.StandardInput;
import org.fuin.porelo.app.account.VaultMemory;
import org.fuin.porelo.app.account.VaultPrompt;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.wire.HostSystem;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** How the program's commands open the account's vault. */
class ClientContextTest {

    private static final String TYPED = "correct horse";

    @TempDir Path directory;

    private final StringWriter said = new StringWriter();

    static ClientContext context(final Path directory, final VaultPrompt prompt) {
        return context(
                directory,
                prompt,
                command -> {
                    throw new AssertionError("no command runs here");
                });
    }

    static ClientContext context(
            final Path directory, final VaultPrompt prompt, final CommandRunner runner) {
        final ClientPaths paths =
                new ClientPaths(
                        XdgPaths.of(name -> null, directory),
                        directory.resolve("adapters"),
                        directory.resolve("porelo-host"),
                        directory.resolve("host"));
        return new ClientContext(
                runner,
                paths,
                arguments -> 0,
                name -> null,
                StandardInput.real(),
                prompt,
                new HostVaultConnection(paths.daemonSocket(), paths.vault().vaultFile()),
                AccountConfig.once(paths.xdg().config().resolve(AccountConfig.FILE)),
                new VaultMemory());
    }

    @Test
    void aTypedPassphraseIsAskedForOnceAndOpensTheVaultAfterwards() {
        final AtomicInteger asked = new AtomicInteger();
        final ClientContext context =
                context(
                        directory,
                        shown -> {
                            asked.incrementAndGet();
                            return TYPED.toCharArray();
                        });
        context.vault().write(Map.of("a", VaultEntry.of("one")), TYPED.toCharArray());

        context.openIfShut(true, false, new PrintWriter(said, true));
        context.openIfShut(true, false, new PrintWriter(said, true));

        assertThat(context.vault().read(context.opener().orElseThrow())).containsOnlyKeys("a");
        assertThat(asked).hasValue(1);
        assertThat(said.toString()).isEmpty();
    }

    @Test
    void windowsOwnAgentIsAskedWhereTheEnvironmentNamesNone() {
        final Map<String, String> none = Map.of("SSH_AUTH_SOCK", " ", "HOME", "x");

        final var windows = ClientContext.withAgent(HostSystem.WINDOWS, none::get);

        assertThat(windows.apply("SSH_AUTH_SOCK")).isEqualTo("\\\\.\\pipe\\openssh-ssh-agent");
        assertThat(windows.apply("HOME")).isEqualTo("x");
        assertThat(windows.apply("OTHER")).isNull();
        assertThat(
                        ClientContext.withAgent(HostSystem.WINDOWS, name -> "\\\\.\\pipe\\mine")
                                .apply("SSH_AUTH_SOCK"))
                .isEqualTo("\\\\.\\pipe\\mine");
        assertThat(ClientContext.withAgent(HostSystem.MACOS, name -> null).apply("SSH_AUTH_SOCK"))
                .isNull();
    }

    @Test
    void theVaultStaysShutWhenNobodyCanBeAsked() {
        final ClientContext context = context(directory, VaultPrompt.NOBODY);
        context.vault().write(Map.of("a", VaultEntry.of("one")), TYPED.toCharArray());

        context.openIfShut(true, false, new PrintWriter(said, true));

        assertThat(context.opener()).isEmpty();
    }
}
