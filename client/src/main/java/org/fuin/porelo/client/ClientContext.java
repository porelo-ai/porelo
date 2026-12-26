package org.fuin.porelo.client;

import java.io.PrintWriter;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;
import java.util.function.UnaryOperator;
import org.fuin.porelo.app.account.AccountConfig;
import org.fuin.porelo.app.account.AccountContext;
import org.fuin.porelo.app.account.AccountPaths;
import org.fuin.porelo.app.account.HostVaultAccess;
import org.fuin.porelo.app.account.HostVaultConnection;
import org.fuin.porelo.app.account.StandardInput;
import org.fuin.porelo.app.account.TerminalPrograms;
import org.fuin.porelo.app.account.VaultMemory;
import org.fuin.porelo.app.account.VaultOpening;
import org.fuin.porelo.app.account.VaultPrompt;
import org.fuin.porelo.core.process.BoundedCommandRunner;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.vault.VaultFile;
import org.fuin.porelo.wire.HostSystem;
import org.fuin.porelo.wire.LimitFactors;

/**
 * The account as this program's commands see it. The vault is opened as {@code porelo} opens it,
 * with nothing that runs at an opening.
 *
 * @param runner Runs external programs.
 * @param paths Where files lie.
 * @param exec Runs a command on this process's terminal and waits for it.
 * @param environment Reads an environment variable.
 * @param input This process's standard input.
 * @param prompt Asks the person for the vault's passphrase.
 * @param hostVault Who holds a host vault's share.
 * @param settings The account's settings.
 * @param memory What this process remembers of opening the vault.
 */
record ClientContext(
        CommandRunner runner,
        AccountPaths paths,
        ToIntFunction<List<String>> exec,
        UnaryOperator<String> environment,
        StandardInput input,
        VaultPrompt prompt,
        HostVaultAccess hostVault,
        Supplier<AccountConfig> settings,
        VaultMemory memory)
        implements AccountContext {

    private static final String AGENT = "SSH_AUTH_SOCK";

    /** Where Windows' own agent listens; its ssh asks there when no variable names another. */
    private static final String WINDOWS_AGENT = "\\\\.\\pipe\\openssh-ssh-agent";

    /** Names Windows' own agent where the environment names none. */
    static UnaryOperator<String> withAgent(
            final HostSystem system, final UnaryOperator<String> environment) {
        if (system != HostSystem.WINDOWS) {
            return environment;
        }
        return name -> {
            final String value = environment.apply(name);
            return AGENT.equals(name) && (value == null || value.isBlank()) ? WINDOWS_AGENT : value;
        };
    }

    /** Returns the context of the account this program runs under. */
    static ClientContext current() {
        final ClientPaths paths = ClientPaths.current();
        final Supplier<AccountConfig> settings =
                AccountConfig.once(paths.xdg().config().resolve(AccountConfig.FILE));
        return new ClientContext(
                new BoundedCommandRunner(),
                paths,
                TerminalPrograms::run,
                withAgent(HostSystem.current(), System::getenv),
                StandardInput.real(),
                VaultPrompt.terminal(),
                new HostVaultConnection(paths.daemonSocket(), paths.vault().vaultFile())
                        .following(() -> settings.get().limits()),
                settings,
                new VaultMemory());
    }

    @Override
    public ProjectReader projectReader() {
        return ProjectReader.plain();
    }

    @Override
    public AccountConfig account() {
        return settings.get();
    }

    @Override
    public LimitFactors limits() {
        return account().limits();
    }

    @Override
    public Optional<VaultFile.Opener> opener() {
        return opening().opener();
    }

    @Override
    public Optional<VaultFile.Opener> openerWithoutMoving() {
        return opening().openerWithoutMoving();
    }

    @Override
    public void openIfShut(final boolean needed, final boolean unlock, final PrintWriter err) {
        opening().openIfShut(needed, unlock, err);
    }

    private VaultOpening opening() {
        return new VaultOpening(this, prompt, hostVault, memory, null);
    }
}
