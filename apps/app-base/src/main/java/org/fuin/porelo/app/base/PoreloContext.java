package org.fuin.porelo.app.base;

import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.agent.api.AgentDirectory;
import org.fuin.porelo.app.account.AccountConfig;
import org.fuin.porelo.app.account.CredentialSecrets;
import org.fuin.porelo.app.account.HostVaultAccess;
import org.fuin.porelo.app.account.HostVaultConnection;
import org.fuin.porelo.app.account.MachineName;
import org.fuin.porelo.app.account.StandardInput;
import org.fuin.porelo.app.account.VaultCache;
import org.fuin.porelo.app.account.VaultEntries;
import org.fuin.porelo.app.account.VaultNames;
import org.fuin.porelo.app.account.VaultPrompt;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.process.AdapterCalls;
import org.fuin.porelo.core.process.BoundedCommandRunner;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.runtime.HookInstaller;
import org.fuin.porelo.runtime.container.ExecWays;
import org.fuin.porelo.runtime.container.RuntimeFactory;
import org.jspecify.annotations.Nullable;

/**
 * Everything a command needs that touches the machine.
 *
 * <p>Exists so the commands can be tested. Without it a test of {@code porelo task run} builds an
 * image, starts a container and then replaces the test process with a shell - which is exactly what
 * happened before this was introduced.
 *
 * @param runner Runs external programs.
 * @param paths Where files go.
 * @param exec Runs a command on this process's terminal and waits for it.
 * @param environment Reads an environment variable, including the terminal and local SSH agent.
 * @param recognizesTasks Whether a container is a task only by the id Porelo recorded when it made
 *     it. Always so for {@link #real()}, which is how the command line and the daemon build the
 *     context they hand every command; a test that builds one itself says whether it wants it.
 * @param prompt Who is asked for the vault passphrase when the vault is shut: the terminal for
 *     {@link #real()}, nobody for a context a test builds unless it says otherwise.
 * @param input This process's standard input, for a command that reads bytes or text a program
 *     hands it: the real one for {@link #real()}, an empty one for a context a test builds unless
 *     it says otherwise.
 * @param hostVault The daemon owner of a share-only vault.
 * @param machineName The name this account goes by on a transport, throwing {@link
 *     IllegalArgumentException} when the host and account make none: {@code <host>-<account>} for
 *     {@link #real()}, {@link #TEST_MACHINE} for a context a test builds unless it says otherwise,
 *     so no test depends on the host it runs on.
 * @param accountSettings The account's settings, read when first asked.
 * @param vaultSession What this process knows about opening its vaults: made with the context,
 *     handed on by every copy of it, shared with no context built apart.
 * @param runtimes Builds the container runtime this context hands out: the program's composition
 *     for {@link #real(OpenedVault, RuntimeFactory, ProjectReader)}, {@link RuntimeFactory#NONE}
 *     for a context a test builds unless it hands one, so such a context refuses its first
 *     container act.
 * @param enforcements Builds the enforcement of the tasks' network blocks for this context: the
 *     nftables one for every context unless a test hands its own.
 * @param vaultEntries What this process holds of the vault decrypted: made with the context, handed
 *     on by every copy of it, shared with no context built apart.
 * @param projectReader Reads project files with this context's placement, kept by every copy.
 * @param execWays How a command is run in each task's container, asked once for each: made with the
 *     context, handed on by every copy of it.
 */
public record PoreloContext(
        CommandRunner runner,
        PoreloPaths paths,
        java.util.function.ToIntFunction<List<String>> exec,
        java.util.function.UnaryOperator<String> environment,
        boolean recognizesTasks,
        VaultPrompt prompt,
        StandardInput input,
        java.util.function.Supplier<String> machineName,
        HostVaultAccess hostVault,
        java.util.function.Supplier<AccountConfig> accountSettings,
        VaultSession vaultSession,
        RuntimeFactory runtimes,
        java.util.function.Function<PoreloContext, org.fuin.porelo.shield.EgressEnforcement>
                enforcements,
        VaultEntries vaultEntries,
        ProjectReader projectReader,
        ExecWays execWays) {

    /** Creates a context that knows of no task's container yet how a command is run in it. */
    public PoreloContext(
            CommandRunner runner,
            PoreloPaths paths,
            java.util.function.ToIntFunction<List<String>> exec,
            java.util.function.UnaryOperator<String> environment,
            boolean recognizesTasks,
            VaultPrompt prompt,
            StandardInput input,
            java.util.function.Supplier<String> machineName,
            HostVaultAccess hostVault,
            java.util.function.Supplier<AccountConfig> accountSettings,
            VaultSession vaultSession,
            RuntimeFactory runtimes,
            java.util.function.Function<PoreloContext, org.fuin.porelo.shield.EgressEnforcement>
                    enforcements,
            VaultEntries vaultEntries,
            ProjectReader projectReader) {
        this(
                runner,
                paths,
                exec,
                environment,
                recognizesTasks,
                prompt,
                input,
                machineName,
                hostVault,
                accountSettings,
                vaultSession,
                runtimes,
                enforcements,
                vaultEntries,
                projectReader,
                new ExecWays());
    }

    /** Creates a context that reads project files without placement. */
    public PoreloContext(
            CommandRunner runner,
            PoreloPaths paths,
            java.util.function.ToIntFunction<List<String>> exec,
            java.util.function.UnaryOperator<String> environment,
            boolean recognizesTasks,
            VaultPrompt prompt,
            StandardInput input,
            java.util.function.Supplier<String> machineName,
            HostVaultAccess hostVault,
            java.util.function.Supplier<AccountConfig> accountSettings,
            VaultSession vaultSession,
            RuntimeFactory runtimes,
            java.util.function.Function<PoreloContext, org.fuin.porelo.shield.EgressEnforcement>
                    enforcements,
            VaultEntries vaultEntries) {
        this(
                runner,
                paths,
                exec,
                environment,
                recognizesTasks,
                prompt,
                input,
                machineName,
                hostVault,
                accountSettings,
                vaultSession,
                runtimes,
                enforcements,
                vaultEntries,
                ProjectReader.plain());
    }

    /** Creates a context with a cache of decrypted entries of its own. */
    public PoreloContext(
            CommandRunner runner,
            PoreloPaths paths,
            java.util.function.ToIntFunction<List<String>> exec,
            java.util.function.UnaryOperator<String> environment,
            boolean recognizesTasks,
            VaultPrompt prompt,
            StandardInput input,
            java.util.function.Supplier<String> machineName,
            HostVaultAccess hostVault,
            java.util.function.Supplier<AccountConfig> accountSettings,
            VaultSession vaultSession,
            RuntimeFactory runtimes,
            java.util.function.Function<PoreloContext, org.fuin.porelo.shield.EgressEnforcement>
                    enforcements) {
        this(
                runner,
                paths,
                exec,
                environment,
                recognizesTasks,
                prompt,
                input,
                machineName,
                hostVault,
                accountSettings,
                vaultSession,
                runtimes,
                enforcements,
                new VaultCache());
    }

    /**
     * Hands out the process's shared cache of decrypted vault entries: one per root context, the
     * same for every copy of it. It holds entries read from the vault, never a typed passphrase.
     *
     * @return The cache.
     */
    @Override
    public VaultEntries vaultEntries() {
        return vaultEntries;
    }

    /** Creates a context whose tasks' network blocks are enforced by nftables. */
    public PoreloContext(
            CommandRunner runner,
            PoreloPaths paths,
            java.util.function.ToIntFunction<List<String>> exec,
            java.util.function.UnaryOperator<String> environment,
            boolean recognizesTasks,
            VaultPrompt prompt,
            StandardInput input,
            java.util.function.Supplier<String> machineName,
            HostVaultAccess hostVault,
            java.util.function.Supplier<AccountConfig> accountSettings,
            VaultSession vaultSession,
            RuntimeFactory runtimes) {
        this(
                runner,
                paths,
                exec,
                environment,
                recognizesTasks,
                prompt,
                input,
                machineName,
                hostVault,
                accountSettings,
                vaultSession,
                runtimes,
                PoreloContext::nftEnforcement);
    }

    /** Creates a context that was handed no container runtime. */
    public PoreloContext(
            CommandRunner runner,
            PoreloPaths paths,
            java.util.function.ToIntFunction<List<String>> exec,
            java.util.function.UnaryOperator<String> environment,
            boolean recognizesTasks,
            VaultPrompt prompt,
            StandardInput input,
            java.util.function.Supplier<String> machineName,
            HostVaultAccess hostVault,
            java.util.function.Supplier<AccountConfig> accountSettings,
            VaultSession vaultSession) {
        this(
                runner,
                paths,
                exec,
                environment,
                recognizesTasks,
                prompt,
                input,
                machineName,
                hostVault,
                accountSettings,
                vaultSession,
                RuntimeFactory.NONE);
    }

    /** Creates a context with a session of its own, which runs nothing at an opening. */
    public PoreloContext(
            CommandRunner runner,
            PoreloPaths paths,
            java.util.function.ToIntFunction<List<String>> exec,
            java.util.function.UnaryOperator<String> environment,
            boolean recognizesTasks,
            VaultPrompt prompt,
            StandardInput input,
            java.util.function.Supplier<String> machineName,
            HostVaultAccess hostVault,
            java.util.function.Supplier<AccountConfig> accountSettings) {
        this(
                runner,
                paths,
                exec,
                environment,
                recognizesTasks,
                prompt,
                input,
                machineName,
                hostVault,
                accountSettings,
                new VaultSession());
    }

    /** Creates a context whose host vault is owned by the daemon at its socket. */
    public PoreloContext(
            CommandRunner runner,
            PoreloPaths paths,
            java.util.function.ToIntFunction<List<String>> exec,
            java.util.function.UnaryOperator<String> environment,
            boolean recognizesTasks,
            VaultPrompt prompt,
            StandardInput input,
            java.util.function.Supplier<String> machineName) {
        this(
                runner,
                paths,
                exec,
                environment,
                recognizesTasks,
                prompt,
                input,
                machineName,
                new HostVaultConnection(paths.daemonSocket(), paths.vault().vaultFile()));
    }

    /**
     * Creates a context with every account setting at its default.
     *
     * @param runner Runs commands.
     * @param paths Where things are.
     * @param exec Runs a command in the terminal.
     * @param environment The environment.
     * @param recognizesTasks Whether a task is recognized only by its recorded id.
     * @param prompt Who is asked for the vault passphrase.
     * @param input Standard input.
     * @param machineName This machine's name.
     * @param hostVault The host vault's owner.
     */
    public PoreloContext(
            CommandRunner runner,
            PoreloPaths paths,
            java.util.function.ToIntFunction<List<String>> exec,
            java.util.function.UnaryOperator<String> environment,
            boolean recognizesTasks,
            VaultPrompt prompt,
            StandardInput input,
            java.util.function.Supplier<String> machineName,
            HostVaultAccess hostVault) {
        this(
                runner,
                paths,
                exec,
                environment,
                recognizesTasks,
                prompt,
                input,
                machineName,
                hostVault,
                () -> AccountConfig.DEFAULT);
    }

    /**
     * The account's settings from {@code config.yml}, read once on first use.
     *
     * @return The settings; every default for a context not reading the real account.
     * @throws IllegalArgumentException Naming the key, when the file holds an unknown key or a bad
     *     value.
     */
    public AccountConfig account() {
        return accountSettings.get();
    }

    /**
     * The four factors every time limit follows, from {@link #account()}.
     *
     * @return The factors.
     */
    public org.fuin.porelo.wire.LimitFactors limits() {
        // Under factors its starter handed on, the limits read no setting: a bad config.yml then
        // refuses only what asks for another one.
        return accountSettings instanceof Handed handed ? handed.factors() : account().limits();
    }

    /**
     * Returns this context with the given account settings.
     *
     * @param settings The settings.
     * @return The context.
     */
    public PoreloContext withAccount(final AccountConfig settings) {
        return copy(
                recognizesTasks,
                prompt,
                input,
                machineName,
                following(hostVault, settings::limits),
                () -> settings);
    }

    /**
     * Returns this context under the factors of the program that started it, every other setting
     * still the account's and still read only when first asked.
     *
     * @param factors The factors its starter handed on.
     * @return The context.
     */
    public PoreloContext withLimits(final org.fuin.porelo.wire.LimitFactors factors) {
        final java.util.function.Supplier<AccountConfig> own = accountSettings;
        return copy(
                recognizesTasks,
                prompt,
                input,
                machineName,
                following(hostVault, () -> factors),
                new Handed(factors, own));
    }

    /**
     * The account's settings under factors a starter handed on: the factors known without a read,
     * every other setting still the account's and read only when first asked.
     *
     * @param factors The factors handed on.
     * @param own The account's own settings.
     */
    private record Handed(
            org.fuin.porelo.wire.LimitFactors factors,
            java.util.function.Supplier<AccountConfig> own)
            implements java.util.function.Supplier<AccountConfig> {

        @Override
        public AccountConfig get() {
            final AccountConfig read = own.get();
            return new AccountConfig(
                    factors,
                    read.certificateDays(),
                    read.cardDays(),
                    read.renewNoticeDays(),
                    read.askedAboutDays(),
                    read.keptDays(),
                    read.signInClients(),
                    read.checkouts());
        }
    }

    /** Returns this context with the given parts, handing on its runner, paths and session. */
    private PoreloContext copy(
            final boolean recognizing,
            final VaultPrompt asking,
            final StandardInput reading,
            final java.util.function.Supplier<String> naming,
            final HostVaultAccess owner,
            final java.util.function.Supplier<AccountConfig> settings) {
        return new PoreloContext(
                runner,
                paths,
                exec,
                environment,
                recognizing,
                asking,
                reading,
                naming,
                owner,
                settings,
                vaultSession,
                runtimes,
                enforcements,
                vaultEntries,
                projectReader,
                execWays);
    }

    /**
     * Returns this context reading its environment from the given function: for a process that
     * outlives what it was started with.
     *
     * @param read Reads an environment variable.
     * @return The context.
     */
    public PoreloContext withEnvironment(final java.util.function.UnaryOperator<String> read) {
        return new PoreloContext(
                runner,
                paths,
                exec,
                read,
                recognizesTasks,
                prompt,
                input,
                machineName,
                hostVault,
                accountSettings,
                vaultSession,
                runtimes,
                enforcements,
                vaultEntries,
                projectReader,
                execWays);
    }

    /**
     * Returns this context handing out the runtime the given factory builds: for the programs'
     * composition, and for a test that reaches a container.
     *
     * @param factory Builds the runtime.
     * @return The context.
     */
    public PoreloContext withRuntimes(final RuntimeFactory factory) {
        return new PoreloContext(
                runner,
                paths,
                exec,
                environment,
                recognizesTasks,
                prompt,
                input,
                machineName,
                hostVault,
                accountSettings,
                vaultSession,
                factory,
                enforcements,
                vaultEntries,
                projectReader,
                execWays);
    }

    /**
     * Returns this context handing out the enforcement the given function builds for it: for a test
     * whose tasks' network blocks are answered by an enforcement of its own.
     *
     * @param building Builds the enforcement for the context it is asked by.
     * @return The context.
     */
    public PoreloContext withEnforcement(
            final java.util.function.Function<
                            PoreloContext, org.fuin.porelo.shield.EgressEnforcement>
                    building) {
        return new PoreloContext(
                runner,
                paths,
                exec,
                environment,
                recognizesTasks,
                prompt,
                input,
                machineName,
                hostVault,
                accountSettings,
                vaultSession,
                runtimes,
                building,
                vaultEntries,
                projectReader,
                execWays);
    }

    /**
     * Returns this context reading project files with the given reader.
     *
     * @param reader The reader, including its placement.
     * @return The context.
     */
    public PoreloContext withProjectReader(final ProjectReader reader) {
        return new PoreloContext(
                runner,
                paths,
                exec,
                environment,
                recognizesTasks,
                prompt,
                input,
                machineName,
                hostVault,
                accountSettings,
                vaultSession,
                runtimes,
                enforcements,
                vaultEntries,
                reader,
                execWays);
    }

    /** The host vault access following the account's factors when needed. */
    private static HostVaultAccess following(
            final HostVaultAccess owner,
            final java.util.function.Supplier<org.fuin.porelo.wire.LimitFactors> limits) {
        return owner.following(limits);
    }

    /** Returns this context using the given host vault owner. */
    public PoreloContext withHostVault(HostVaultAccess owner) {
        return copy(
                recognizesTasks,
                prompt,
                input,
                machineName,
                owner.boundTo(vault()),
                accountSettings);
    }

    /** Forgets the host share; an unreachable socket is empty only if this uid has no daemon. */
    public boolean forgetHostVault() {
        try {
            return hostVault.forget();
        } catch (HostVaultConnection.Unreachable ex) {
            final org.fuin.porelo.core.process.CommandResult processes;
            try {
                processes =
                        runner.run(
                                org.fuin.porelo.core.process.Command.of(
                                        "ps",
                                        "-u",
                                        Long.toString(
                                                org.fuin.porelo.core.process.SocketPeer.ownUid()),
                                        "-o",
                                        "comm=",
                                        "-o",
                                        "args="));
            } catch (RuntimeException failure) {
                throw new org.fuin.porelo.vault.VaultException(
                        "Cannot establish whether porelod is running for this uid; check "
                                + paths().daemonSocket(),
                        failure);
            }
            if (processes.exitCode() != 0
                    || processes
                            .standardOutput()
                            .lines()
                            .anyMatch(
                                    line -> {
                                        final String row = line.strip();
                                        return row.equals("porelod")
                                                || row.startsWith("porelod ")
                                                || (row.startsWith("java ")
                                                        && row.contains(
                                                                "org.fuin.porelo.daemon.PoreloDaemon"));
                                    })) throw ex;
            return false;
        }
    }

    /** The name a context a test builds goes by on a transport. */
    public static final String TEST_MACHINE = "test-host-account";

    /**
     * Constructor for a context that goes by {@link #TEST_MACHINE} on a transport.
     *
     * @param runner Runs commands.
     * @param paths Where files go.
     * @param exec Runs a command on this process's terminal.
     * @param environment Reads an environment variable.
     * @param recognizesTasks Whether a container is a task only by the id Porelo recorded.
     * @param prompt Who is asked for the vault passphrase.
     * @param input This process's standard input.
     */
    public PoreloContext(
            CommandRunner runner,
            PoreloPaths paths,
            java.util.function.ToIntFunction<List<String>> exec,
            java.util.function.UnaryOperator<String> environment,
            boolean recognizesTasks,
            VaultPrompt prompt,
            StandardInput input) {
        this(runner, paths, exec, environment, recognizesTasks, prompt, input, () -> TEST_MACHINE);
    }

    /**
     * Constructor for a context that reads nothing on standard input.
     *
     * @param runner Runs commands.
     * @param paths Where files go.
     * @param exec Runs a command on this process's terminal.
     * @param environment Reads an environment variable.
     * @param recognizesTasks Whether a container is a task only by the id Porelo recorded.
     * @param prompt Who is asked for the vault passphrase.
     */
    public PoreloContext(
            CommandRunner runner,
            PoreloPaths paths,
            java.util.function.ToIntFunction<List<String>> exec,
            java.util.function.UnaryOperator<String> environment,
            boolean recognizesTasks,
            VaultPrompt prompt) {
        this(runner, paths, exec, environment, recognizesTasks, prompt, StandardInput.none());
    }

    /**
     * Constructor for a context that asks nobody for the vault passphrase.
     *
     * @param runner Runs commands.
     * @param paths Where files go.
     * @param exec Runs a command on this process's terminal.
     * @param environment Reads an environment variable.
     * @param recognizesTasks Whether a container is a task only by the id Porelo recorded.
     */
    public PoreloContext(
            CommandRunner runner,
            PoreloPaths paths,
            java.util.function.ToIntFunction<List<String>> exec,
            java.util.function.UnaryOperator<String> environment,
            boolean recognizesTasks) {
        this(runner, paths, exec, environment, recognizesTasks, VaultPrompt.NOBODY);
    }

    /**
     * Constructor for a context built by a test, whose containers are what its fake runtime says
     * they are.
     *
     * @param runner Runs commands.
     * @param paths Where files go.
     * @param exec Runs a command on this process's terminal.
     * @param environment Reads an environment variable.
     */
    public PoreloContext(
            CommandRunner runner,
            PoreloPaths paths,
            java.util.function.ToIntFunction<List<String>> exec,
            java.util.function.UnaryOperator<String> environment) {
        this(runner, paths, exec, environment, false);
    }

    /**
     * Returns the id Porelo recorded when it created a task: from its saved record, which a reboot
     * does not touch, or from its runtime directory while the record is not saved yet.
     *
     * @param container The task's name.
     * @return The id, or {@code null} when Porelo recorded none.
     */
    public @org.jspecify.annotations.Nullable String recordedId(final String container) {
        final String saved =
                org.fuin.porelo.wire.Sidecar.recordedId(paths().tasks().taskRecord(container));
        return saved != null
                ? saved
                : org.fuin.porelo.wire.Sidecar.recordedId(
                        paths().tasks().containerState(container));
    }

    /**
     * Returns this context recognizing a task only by the id Porelo recorded for it, as {@link
     * #real()} always does.
     *
     * @return The context.
     */
    public PoreloContext recognizingTasks() {
        return copy(true, prompt, input, machineName, hostVault, accountSettings);
    }

    /**
     * Returns this context asking a person for the vault passphrase through the given prompt.
     *
     * @param asking Who is asked.
     * @return The context.
     */
    public PoreloContext asking(final VaultPrompt asking) {
        return copy(recognizesTasks, asking, input, machineName, hostVault, accountSettings);
    }

    /**
     * Returns this context reading the given standard input.
     *
     * @param reading What a command reads on standard input.
     * @return The context.
     */
    public PoreloContext reading(final StandardInput reading) {
        return copy(recognizesTasks, prompt, reading, machineName, hostVault, accountSettings);
    }

    /**
     * Returns this context going by the given name on a transport.
     *
     * @param naming The name, or what throws {@link IllegalArgumentException} for none.
     * @return The context.
     */
    public PoreloContext namedAs(final java.util.function.Supplier<String> naming) {
        return copy(recognizesTasks, prompt, input, naming, hostVault, accountSettings);
    }

    /**
     * Constructor for a context that reads no environment.
     *
     * <p><strong>Empty rather than this process's, and that is the point.</strong> The only thing
     * read from the environment is the operator's terminal, and a test that picked up the terminal
     * of whoever ran it would pass on a developer's machine and assert something else in CI - which
     * is the failure this very change was made to stop having. Production builds its context
     * through {@link #real()}, which passes the real one.
     *
     * @param runner Runs commands.
     * @param paths Where files go.
     * @param exec Runs a command on this process's terminal.
     */
    public PoreloContext(
            CommandRunner runner,
            PoreloPaths paths,
            java.util.function.ToIntFunction<List<String>> exec) {
        this(runner, paths, exec, name -> null);
    }

    /**
     * Runs a command with this process's terminal and returns its exit code.
     *
     * <p>Waits rather than replacing this process. Replacing it left nothing behind to remove the
     * container afterwards, so every interactive task leaked one while promising the opposite.
     *
     * @param arguments Command and arguments.
     * @return Exit code, or 130 when interrupted.
     */
    private static int runInTerminal(List<String> arguments) {
        try {
            return waitInTerminal(new ProcessBuilder(arguments).inheritIO().start());
        } catch (java.io.IOException ex) {
            throw new org.fuin.porelo.core.process.CommandException(
                    org.fuin.porelo.core.process.Command.of(arguments), ex);
        }
    }

    /**
     * Waits until a terminal's child has exited, terminating it on interruption so it cannot keep
     * reading or writing after its caller restores the terminal.
     *
     * @param process The child with inherited terminal I/O.
     * @return Its exit code, or 130 when interrupted.
     */
    public static int waitInTerminal(final Process process) {
        boolean interrupted = false;
        try {
            while (true) {
                try {
                    final int code = process.waitFor();
                    return interrupted ? 130 : code;
                } catch (InterruptedException ex) {
                    interrupted = true;
                    process.destroyForcibly();
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * Returns the context of the real machine with no container runtime: what a test's JVM gets
     * refused as.
     *
     * @return Context talking to the real machine, whose session runs nothing at an opening.
     */
    public static PoreloContext real() {
        return real(new VaultSession(), RuntimeFactory.NONE, paths -> ProjectReader.plain());
    }

    /**
     * Returns the context a program that opens vaults builds: the command line and the daemon.
     *
     * @param hook What runs when this context or a copy of it first opens a vault.
     * @param runtimes The program's composition, which builds the container runtime.
     * @param projectReader Makes the program's reader, with its placement, from this machine's
     *     paths.
     * @return Context talking to the real machine.
     */
    public static PoreloContext real(
            final OpenedVault hook,
            final RuntimeFactory runtimes,
            final java.util.function.Function<PoreloPaths, ProjectReader> projectReader) {
        return real(VaultSession.opening(hook), runtimes, projectReader);
    }

    /**
     * What runs the real machine's programs. The gathered push takes a runner of its own in place
     * of a {@link org.fuin.porelo.core.process.ProcessCommandRunner} only, so it stays one.
     */
    static org.fuin.porelo.core.process.ProcessCommandRunner programs() {
        return new BoundedCommandRunner();
    }

    private static PoreloContext real(
            final VaultSession session,
            final RuntimeFactory runtimes,
            final java.util.function.Function<PoreloPaths, ProjectReader> projectReader) {
        if (org.fuin.porelo.core.config.RealAccount.refused()) {
            return UNSET;
        }
        final PoreloPaths paths = PoreloPaths.current();
        return new PoreloContext(
                        programs(),
                        paths,
                        PoreloContext::runInTerminal,
                        System::getenv,
                        REAL_RECOGNIZES_TASKS,
                        VaultPrompt.terminal(),
                        StandardInput.real(),
                        MachineName::thisAccount,
                        new HostVaultConnection(paths.daemonSocket(), paths.vault().vaultFile()),
                        () -> AccountConfig.DEFAULT,
                        session,
                        runtimes)
                .withProjectReader(projectReader.apply(paths))
                .readingAccount();
    }

    // Read once, when first asked, so a command that needs no setting never fails on the file.
    /** Public for the tests that use it, which live in another package. */
    public PoreloContext readingAccount() {
        final Path file = paths.xdg().config().resolve(AccountConfig.FILE);
        final java.util.concurrent.atomic.AtomicReference<@Nullable AccountConfig> read =
                new java.util.concurrent.atomic.AtomicReference<>();
        final java.util.function.Supplier<AccountConfig> settings =
                () -> {
                    final AccountConfig known = read.get();
                    if (known != null) {
                        return known;
                    }
                    try {
                        read.compareAndSet(null, AccountConfig.read(file));
                    } catch (java.io.IOException ex) {
                        throw new java.io.UncheckedIOException("Cannot read " + file, ex);
                    }
                    return java.util.Objects.requireNonNull(read.get(), "set just above");
                };
        return copy(
                recognizesTasks,
                prompt,
                input,
                machineName,
                following(hostVault, () -> settings.get().limits()),
                settings);
    }

    /**
     * Every container a command or the daemon acts on as a task is one Porelo recorded, never one
     * named like it.
     */
    private static final boolean REAL_RECOGNIZES_TASKS = true;

    /**
     * The context a command holds until it is given one, and what {@link #real()} is in a test's
     * JVM: it refuses as soon as anything in it is used, so a command made without its context
     * fails loudly instead of reaching the real machine. Only the command line and the daemon build
     * the real context, and hand it on to every command they make.
     */
    public static final PoreloContext UNSET = RefusedContext.context(REAL_RECOGNIZES_TASKS);

    /**
     * Returns where files go.
     *
     * @return The paths.
     */
    @Override
    public PoreloPaths paths() {
        if (paths == RefusedContext.PATHS) {
            throw RefusedContext.refusal("its paths");
        }
        return paths;
    }

    /**
     * Returns the project reader this context was handed.
     *
     * @return The reader.
     */
    @Override
    public ProjectReader projectReader() {
        if (projectReader == RefusedContext.PROJECT_READER) {
            throw RefusedContext.refusal("its project reader");
        }
        return projectReader;
    }

    /**
     * Returns the hook installer for these paths().
     *
     * @return Installer.
     */
    public HookInstaller hooks() {
        return new HookInstaller(paths().hooksDirectory(), paths().binaryDirectory());
    }

    /**
     * Returns what this machine is configured to connect out with.
     *
     * <p>Read fresh each time: it is a small file, and a person who has just written one expects
     * the next command to use it.
     *
     * @return The registry, empty when there is no file or it cannot be read.
     */
    public org.fuin.porelo.core.credential.CredentialRegistry credentialRegistry() {
        // Each record is checked against its adapter where it is used, so one record of an adapter
        // that is gone or whose services changed never stops a read of the others.
        return org.fuin.porelo.core.credential.CredentialRegistry.read(
                paths().vault().credentialRegistry());
    }

    /**
     * Returns the vault file.
     *
     * @return The vault.
     */
    public org.fuin.porelo.vault.VaultFile vault() {
        return new org.fuin.porelo.vault.VaultFile(paths().vault().vaultFile());
    }

    /**
     * Refuses passphrase operations on a vault that has no passphrase slot.
     *
     * @throws org.fuin.porelo.vault.VaultException If only shares can open it.
     */
    public void requirePassphraseSlot() {
        new VaultOpening(this).requirePassphraseSlot();
    }

    /**
     * Returns a kept opener, then tries configured passphrase sources and the terminal.
     *
     * @param sources Additional sources, before the terminal.
     * @return What opens the vault.
     * @throws org.fuin.porelo.vault.VaultException If no opener is available.
     */
    public org.fuin.porelo.vault.VaultFile.Opener requireOpener(
            final org.fuin.porelo.vault.PassphraseSource... sources) {
        return new VaultOpening(this).requireOpener(sources);
    }

    /**
     * Returns whatever can open this vault without asking anybody.
     *
     * <p>A share-only vault asks the daemon's owner. Other vaults try the passphrase first, then a
     * device's share held in the keyring. A caller needs neither the share nor its storage policy.
     *
     * @return An opener, or empty when the vault is shut.
     */
    public java.util.Optional<org.fuin.porelo.vault.VaultFile.Opener> opener() {
        return new VaultOpening(this).opener();
    }

    /**
     * Returns whatever opens this vault as {@link #opener()} does, without running what an opening
     * runs: for a dry run, which changes nothing.
     *
     * @return An opener, or empty when the vault is shut.
     */
    public java.util.Optional<org.fuin.porelo.vault.VaultFile.Opener> openerWithoutMoving() {
        return new VaultOpening(this).openerWithoutMoving();
    }

    /**
     * What runs when a process first opens a vault, before anything is answered from it.
     *
     * <p>It moves what an older Porelo kept in the vault. It is given to the session of the
     * programs that open vaults, never to a context a test builds unless it says so.
     */
    @FunctionalInterface
    public interface OpenedVault {

        /**
         * Handles the vault's opening, once for as long as the vault stays open in this session.
         *
         * @param context The machine.
         * @param opener What opens the vault.
         * @return Whether it is done, so that this session does not look again while the vault
         *     stays open; {@code false} after a failure, which is looked at again at a later
         *     opening call, at most once per the session's retry period.
         */
        boolean opened(PoreloContext context, org.fuin.porelo.vault.VaultFile.Opener opener);
    }

    /**
     * Returns whatever opens this vault, asking a person for the passphrase when it is shut and
     * there is one to ask.
     *
     * <p>Without a terminal it asks nobody and returns what {@link #opener()} does, so a script,
     * the daemon and the watchers refuse as before. A wrong passphrase is asked again, three times
     * in all, whatever the retries factor.
     *
     * @param unlock Whether the answer unlocks the vault as {@code porelo vault unlock} does, for
     *     the same time, because a task needs it after this command: a task's start, run and
     *     resume. Otherwise it opens the vault for this command only.
     * @param err Where a wrong passphrase is said.
     * @return An opener, or empty when the vault is shut and stays shut.
     */
    public java.util.Optional<org.fuin.porelo.vault.VaultFile.Opener> openerAsking(
            final boolean unlock, final java.io.PrintWriter err) {
        return new VaultOpening(this).openerAsking(unlock, err);
    }

    /**
     * Opens a shut vault at a terminal, where the command needs it: the one line a command that
     * refused on a shut vault puts before its first read. Without a terminal, or when it is open or
     * not needed, nothing happens, and the command's own refusal stays as it was.
     *
     * @param needed Whether this command reads the vault at all.
     * @param unlock Whether a task needs it after this command, as {@link #openerAsking(boolean,
     *     java.io.PrintWriter)}.
     * @param err Where a wrong passphrase is said.
     */
    public void openIfShut(
            final boolean needed, final boolean unlock, final java.io.PrintWriter err) {
        new VaultOpening(this).openIfShut(needed, unlock, err);
    }

    /** Forgets the passphrase typed in this session for this vault, once it no longer opens it. */
    public void forgetTyped() {
        new VaultOpening(this).forgetTyped();
    }

    /**
     * Returns the credentials the vault holds, keyed by agent name.
     *
     * <p>Empty when there is no vault or it cannot be unlocked without asking. A task that needs no
     * credential must not be blocked by one that is merely absent.
     *
     * @return Credentials, possibly empty.
     */
    public java.util.Map<String, org.fuin.porelo.vault.VaultEntry> credentials() {
        return readableCredentials().orElseGet(java.util.Map::of);
    }

    /**
     * Returns what a project's {@code credentials:} may name for a task: the credentials the vault
     * holds as {@link #readableCredentials()} answers, and beside them each record of the {@code
     * chat} service - a conversation's access token - under its id, with its secret as the record's
     * binding allows. A plain entry of the same name wins, and no other record is named this way.
     *
     * @return The entries, or empty when the vault is locked or unreadable.
     */
    public java.util.Optional<java.util.Map<String, org.fuin.porelo.vault.VaultEntry>>
            namedCredentials() {
        final var plain = readableCredentials();
        final var opener = opener();
        if (plain.isEmpty() || opener.isEmpty() || !vault().exists()) {
            return plain;
        }
        final java.util.Map<String, org.fuin.porelo.vault.VaultEntry> named =
                new java.util.LinkedHashMap<>(plain.get());
        try {
            final var everything = vault().read(opener.get());
            for (final org.fuin.porelo.core.credential.Credential record :
                    credentialRegistry().all()) {
                if (record.exception() != null
                        && CredentialAdapters.CHAT.equals(record.exception().service())
                        && !named.containsKey(record.id())) {
                    try {
                        CredentialSecrets.secret(everything, record)
                                .ifPresent(entry -> named.put(record.id(), entry));
                    } catch (org.fuin.porelo.core.credential.CredentialRefusal ex) {
                        // Its fields changed since its secret was stored: it is named by nothing.
                    }
                }
            }
        } catch (org.fuin.porelo.vault.VaultException
                | org.fuin.porelo.core.credential.CredentialException ex) {
            return plain;
        }
        return java.util.Optional.of(named);
    }

    /**
     * Returns the credentials the vault holds, or nothing when they cannot be read.
     *
     * <p>The distinction {@link #credentials()} cannot make. An empty map there means "there is no
     * vault", "it is locked" and "it cannot be decrypted" as well as "it is empty", and anything
     * reporting the store's state has to tell the last from the others: "we cannot tell you until
     * you unlock it" and "it is not there" are different sentences, and only one of them is
     * somebody's problem to fix before starting a task.
     *
     * <p>A vault that does not exist reads as an empty set rather than as unreadable. There is
     * nothing to unlock, and telling somebody to unlock it is the one instruction that cannot help
     * them.
     *
     * @return The entries, possibly empty, or empty when the vault is locked or unreadable.
     */
    public java.util.Optional<java.util.Map<String, org.fuin.porelo.vault.VaultEntry>>
            readableCredentials() {
        final org.fuin.porelo.vault.VaultFile vault = vault();
        if (!vault.exists()) {
            return java.util.Optional.of(java.util.Map.of());
        }
        final java.util.Optional<org.fuin.porelo.vault.VaultFile.Opener> opener = opener();
        if (opener.isEmpty()) {
            return java.util.Optional.empty();
        }
        try {
            // A task's own tokens are not credentials: no listing and no choice may see them.
            return java.util.Optional.of(CredentialSecrets.readable(vault.read(opener.get())));
        } catch (org.fuin.porelo.vault.VaultException ex) {
            // A wrong passphrase or a damaged file. Unreadable rather than empty: the operator has
            // something to fix either way, and reporting it as empty hides it.
            return java.util.Optional.empty();
        }
    }

    /**
     * Returns the grants people have given, keyed by the entry they were given for, without their
     * value ever leaving this process: who granted each and when is what callers read.
     *
     * <p>Hidden from {@link #readableCredentials()}, as a task's own tokens are; this is the one
     * view of them.
     *
     * @return The grants, or empty when the vault is locked or unreadable.
     */
    public java.util.Optional<java.util.Map<String, org.fuin.porelo.vault.VaultEntry>>
            readableGrants() {
        final org.fuin.porelo.vault.VaultFile vault = vault();
        if (!vault.exists()) {
            return java.util.Optional.of(java.util.Map.of());
        }
        final java.util.Optional<org.fuin.porelo.vault.VaultFile.Opener> opener = opener();
        if (opener.isEmpty()) {
            return java.util.Optional.empty();
        }
        try {
            final java.util.Map<String, org.fuin.porelo.vault.VaultEntry> grants =
                    new java.util.LinkedHashMap<>();
            vault.read(opener.get())
                    .forEach(
                            (name, entry) -> {
                                if (name.startsWith(VaultNames.GRANT_PREFIX)) {
                                    grants.put(
                                            name.substring(VaultNames.GRANT_PREFIX.length()),
                                            entry);
                                }
                            });
            return java.util.Optional.of(grants);
        } catch (org.fuin.porelo.vault.VaultException ex) {
            return java.util.Optional.empty();
        }
    }

    /**
     * Returns the agents installed on this machine, started and handshaken.
     *
     * <p>The caller closes it: each agent is a process, and leaving them running would leak one per
     * task.
     *
     * @return Installed agents.
     */
    public org.fuin.porelo.agent.api.InstalledAgents agents() {
        return org.fuin.porelo.agent.api.InstalledAgents.traced(
                new AgentDirectory(paths().adapterRoots()),
                paths().xdg().runtime(),
                limits(),
                AdapterCalls::to);
    }

    /**
     * Returns the providers declared on this machine.
     *
     * <p>Read every time rather than cached: a provider is a file an operator can drop in, and
     * nothing should have to be restarted for it to be seen.
     *
     * @return Providers by name.
     */
    public java.util.Map<String, org.fuin.porelo.agent.api.ProviderDefinition> providers() {
        return declaredProviders().providers();
    }

    /**
     * Returns the providers declared on this machine and the declarations refused for the user
     * information in their address: what answers whether a name is a provider's.
     *
     * @return What one reading found.
     */
    public org.fuin.porelo.agent.api.ProviderDirectory.Found declaredProviders() {
        return paths().agents().providerDirectory().found();
    }

    /**
     * Returns the container runtime this context was handed, built with its settings: its runner,
     * the network configuration, its environment, the AppArmor task profile its agents' starts go
     * into, the account's factors and, where it recognizes tasks, the ids Porelo recorded, so a
     * container named like a task is not one.
     *
     * @return The runtime.
     * @throws IllegalStateException When this context was handed none.
     */
    public org.fuin.porelo.runtime.container.ContainerRuntime runtime() {
        return runtimes.runtime(
                new org.fuin.porelo.runtime.container.RuntimeSettings(
                        runner,
                        paths().egress().networkConfiguration(),
                        environment,
                        org.fuin.porelo.wire.AppArmorProfile.real().taskProfile(),
                        this::limits,
                        recognizesTasks ? this::recordedId : null,
                        execWays));
    }

    /**
     * Returns the task containers on this machine, from {@link #runtime()}.
     *
     * @return The task containers.
     */
    public org.fuin.porelo.runtime.container.TaskContainers containers() {
        return runtime().containers();
    }

    /**
     * Returns the restarts of a task's stopped container, from {@link #runtime()}, where the
     * runtime has them.
     *
     * @return The restarts, or empty when a stopped container never starts again.
     */
    public java.util.Optional<org.fuin.porelo.runtime.container.TaskRestarts> restarts() {
        return runtime().restarts();
    }

    /**
     * Returns the commands run in a task's container, from {@link #runtime()}.
     *
     * @return The commands.
     */
    public org.fuin.porelo.runtime.container.TaskCommands commands() {
        return runtime().commands();
    }

    /**
     * Returns the files of a task's container, from {@link #runtime()}.
     *
     * @return The files.
     */
    public org.fuin.porelo.runtime.container.TaskFiles files() {
        return runtime().files();
    }

    /**
     * Returns the agent's sessions in the tasks, from {@link #runtime()}.
     *
     * @return The sessions.
     */
    public org.fuin.porelo.runtime.container.TaskSessions sessions() {
        return runtime().sessions();
    }

    /**
     * Returns the role that serves the containers a task's builds start, from {@link #runtime()}.
     *
     * @return The role, or empty when the runtime runs none beside a task.
     */
    public java.util.Optional<org.fuin.porelo.runtime.container.BuildContainers> buildContainers() {
        return runtime().buildContainers();
    }

    /**
     * Returns the tasks' images, from {@link #runtime()}, where the runtime builds and holds them.
     *
     * @return The images, or empty when the runtime has no images of its own.
     */
    public java.util.Optional<org.fuin.porelo.runtime.container.TaskImages> images() {
        return runtime().images();
    }

    /**
     * Returns what the container runtime is and gives, from {@link #runtime()}.
     *
     * @return The facts.
     */
    public org.fuin.porelo.runtime.container.RuntimeFacts facts() {
        return runtime().facts();
    }

    /**
     * Returns the tasks' processes as the host sees them, from {@link #runtime()}, where its tasks
     * run as processes of this machine.
     *
     * @return The processes, or empty when no process of the runtime's tasks is one of this
     *     machine's.
     */
    public java.util.Optional<org.fuin.porelo.runtime.container.TaskProcesses> processes() {
        return runtime().processes();
    }

    /**
     * Returns what the runtime needs of this machine and tells about it, from {@link #runtime()},
     * where the runtime has a host of its own here.
     *
     * @return The host, or empty when the runtime has none.
     */
    public java.util.Optional<org.fuin.porelo.runtime.container.RuntimeHost> host() {
        return runtime().host();
    }

    /**
     * Returns the enforcement of the tasks' network blocks, acting through {@link #runtime()}.
     *
     * @return The enforcement.
     */
    public org.fuin.porelo.shield.EgressEnforcement enforcement() {
        return enforcements.apply(this);
    }

    /** The enforcement every context has unless a test hands its own: nftables in the task. */
    private static org.fuin.porelo.shield.EgressEnforcement nftEnforcement(
            final PoreloContext context) {
        return new org.fuin.porelo.shield.NftEgressEnforcement(
                context.runner(), context::runtime, context.paths().tasks()::containerState);
    }
}
