package org.fuin.porelo.app.base;

import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.runtime.HookInstaller;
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
 *     it. Always so for {@link #real()}, which is how every command and the daemon build their
 *     context; a test that builds one itself says whether it wants it.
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
        java.util.function.Supplier<AccountConfig> accountSettings) {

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
        return new PoreloContext(
                runner,
                paths,
                exec,
                environment,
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
        return new PoreloContext(
                runner,
                paths,
                exec,
                environment,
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
                    read.signInClients());
        }
    }

    /** The daemon's connection waiting as the account's factors say; any other owner as it is. */
    private static HostVaultAccess following(
            final HostVaultAccess owner,
            final java.util.function.Supplier<org.fuin.porelo.wire.LimitFactors> limits) {
        return owner instanceof HostVaultConnection connection
                ? connection.following(limits)
                : owner;
    }

    /** Returns this context using the given host vault owner. */
    public PoreloContext withHostVault(HostVaultAccess owner) {
        if (owner instanceof HostVaultOwner local) {
            local.bind(vault());
        }
        return new PoreloContext(
                runner,
                paths,
                exec,
                environment,
                recognizesTasks,
                prompt,
                input,
                machineName,
                owner,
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
     * How often a wrong passphrase is asked again before the command refuses as it would without a
     * terminal. A bound on a person's guesses, so it follows no factor.
     */
    private static final int TRIES = 3;

    /**
     * What a person typed in this process, by vault file: one command asks once, and everything it
     * reads after that opens the vault with it. A command is one process; the daemon has no
     * terminal and never asks.
     */
    private static final java.util.Map<java.nio.file.Path, char[]> ASKED =
            new java.util.concurrent.ConcurrentHashMap<>();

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
        return new PoreloContext(
                runner,
                paths,
                exec,
                environment,
                true,
                prompt,
                input,
                machineName,
                hostVault,
                accountSettings);
    }

    /**
     * Returns this context asking a person for the vault passphrase through the given prompt.
     *
     * @param asking Who is asked.
     * @return The context.
     */
    public PoreloContext asking(final VaultPrompt asking) {
        return new PoreloContext(
                runner,
                paths,
                exec,
                environment,
                recognizesTasks,
                asking,
                input,
                machineName,
                hostVault,
                accountSettings);
    }

    /**
     * Returns this context reading the given standard input.
     *
     * @param reading What a command reads on standard input.
     * @return The context.
     */
    public PoreloContext reading(final StandardInput reading) {
        return new PoreloContext(
                runner,
                paths,
                exec,
                environment,
                recognizesTasks,
                prompt,
                reading,
                machineName,
                hostVault,
                accountSettings);
    }

    /**
     * Returns this context going by the given name on a transport.
     *
     * @param naming The name, or what throws {@link IllegalArgumentException} for none.
     * @return The context.
     */
    public PoreloContext namedAs(final java.util.function.Supplier<String> naming) {
        return new PoreloContext(
                runner,
                paths,
                exec,
                environment,
                recognizesTasks,
                prompt,
                input,
                naming,
                hostVault,
                accountSettings);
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
     * Returns the context used by the shipped binary.
     *
     * @return Context talking to the real machine.
     */
    public static PoreloContext real() {
        if (org.fuin.porelo.core.config.RealAccount.refused()) {
            return refused();
        }
        return new PoreloContext(
                        new ProcessCommandRunner(),
                        PoreloPaths.current(),
                        PoreloContext::runInTerminal,
                        System::getenv,
                        REAL_RECOGNIZES_TASKS,
                        VaultPrompt.terminal(),
                        StandardInput.real(),
                        MachineName::thisAccount)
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
        return new PoreloContext(
                runner,
                paths,
                exec,
                environment,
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
     * What stands for the paths in {@link #refused()}: no path of anybody's, so a slip past {@link
     * #paths()} finds nothing real either.
     */
    private static final PoreloPaths REFUSED_PATHS = refusedPaths();

    private static PoreloPaths refusedPaths() {
        final java.nio.file.Path nowhere = java.nio.file.Path.of("/nonexistent/porelo-refused");
        return new PoreloPaths(
                new org.fuin.porelo.core.config.XdgPaths(
                        nowhere, nowhere, nowhere, nowhere, nowhere),
                nowhere,
                nowhere,
                nowhere);
    }

    /**
     * Returns what {@link #real()} is in a test's JVM: built as every command's default is, before
     * a factory replaces it, and refusing as soon as anything in it is used.
     */
    private static PoreloContext refused() {
        return new PoreloContext(
                command -> {
                    throw refusal("its runner, for " + command.arguments().getFirst());
                },
                REFUSED_PATHS,
                arguments -> {
                    throw refusal("its terminal");
                },
                name -> {
                    throw refusal("its environment, for " + name);
                },
                REAL_RECOGNIZES_TASKS,
                prompt -> {
                    throw refusal("its passphrase prompt");
                },
                new StandardInput(
                        new java.io.InputStream() {
                            @Override
                            public int read() {
                                throw refusal("its standard input");
                            }
                        },
                        false),
                () -> {
                    throw refusal("its machine name");
                },
                new HostVaultAccess() {
                    @Override
                    public void keep(final byte[] share) {
                        throw refusal("its host vault");
                    }

                    @Override
                    public boolean isOpen() {
                        throw refusal("its host vault");
                    }

                    @Override
                    public byte[] share() {
                        throw refusal("its host vault");
                    }

                    @Override
                    public boolean forget() {
                        throw refusal("its host vault");
                    }
                });
    }

    private static Error refusal(final String what) {
        return org.fuin.porelo.core.config.RealAccount.refusal("PoreloContext.real(): " + what);
    }

    /**
     * Returns where files go.
     *
     * @return The paths.
     */
    @Override
    public PoreloPaths paths() {
        if (paths == REFUSED_PATHS) {
            throw refusal("its paths");
        }
        return paths;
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
     * Returns the vault file for these paths, whether or not it exists yet.
     *
     * @return The vault.
     */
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
        if (vault().exists() && !vault().hasPassphrase()) {
            throw new org.fuin.porelo.vault.VaultException(
                    vault().isHostVault()
                            ? "This vault has no passphrase slot; use 'porelo host unlock <host>'"
                            : "This vault has no passphrase slot; unlock it with an enrolled device");
        }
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
        return checked(
                        opening(
                                () -> {
                                    final java.util.List<org.fuin.porelo.vault.PassphraseSource>
                                            tiers =
                                                    new java.util.ArrayList<>(
                                                            java.util.Arrays.asList(sources));
                                    tiers.add(
                                            () ->
                                                    java.util.Optional.ofNullable(
                                                            prompt.ask("Vault passphrase: ")));
                                    final char[] answer =
                                            new org.fuin.porelo.vault.PassphraseTiers(tiers)
                                                    .require();
                                    final var opened =
                                            org.fuin.porelo.vault.VaultFile.Opener.passphrase(
                                                    answer);
                                    if (vault().exists()) {
                                        vault().read(opened);
                                        ASKED.put(
                                                paths().vault().vaultFile().toAbsolutePath(),
                                                answer.clone());
                                    }
                                    return java.util.Optional.of(opened);
                                }))
                .orElseThrow(
                        () ->
                                new org.fuin.porelo.vault.VaultException(
                                        "No vault opener is available"));
    }

    private java.util.Optional<org.fuin.porelo.vault.VaultFile.Opener> opening(
            final java.util.function.Supplier<
                            java.util.Optional<org.fuin.porelo.vault.VaultFile.Opener>>
                    ask) {
        final var held = opener();
        if (held.isPresent()) {
            return held;
        }
        requirePassphraseSlot();
        return ask.get();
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
        return checked(whatOpens());
    }

    /**
     * Returns whatever opens this vault as {@link #opener()} does, without running what an opening
     * runs: for a dry run, which changes nothing.
     *
     * @return An opener, or empty when the vault is shut.
     */
    public java.util.Optional<org.fuin.porelo.vault.VaultFile.Opener> openerWithoutMoving() {
        return whatOpens();
    }

    /**
     * What runs when a process first opens a vault, before anything is answered from it.
     *
     * <p>It moves what an older Porelo kept in the vault. It is installed by the programs that open
     * vaults, never by a context a test builds.
     */
    @FunctionalInterface
    public interface OpenedVault {

        /**
         * Handles the vault's opening, once for as long as the vault stays open in this process.
         *
         * @param context The machine.
         * @param opener What opens the vault.
         * @return Whether it is done, so that this process does not look again while the vault
         *     stays open; {@code false} after a failure, which is looked at again at a later
         *     opening call, at most once a minute.
         */
        boolean opened(PoreloContext context, org.fuin.porelo.vault.VaultFile.Opener opener);
    }

    private static final java.util.concurrent.atomic.AtomicReference<@Nullable OpenedVault>
            ON_OPENING = new java.util.concurrent.atomic.AtomicReference<>();

    private static final java.util.Set<Path> OPENED =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    private static final java.util.concurrent.ConcurrentHashMap<
                    Path, java.util.concurrent.locks.ReentrantLock>
            OPENING_LOCKS = new java.util.concurrent.ConcurrentHashMap<>();

    private static final java.util.concurrent.ConcurrentHashMap<Path, Long> TRIED =
            new java.util.concurrent.ConcurrentHashMap<>();

    private static volatile java.time.Duration retryEvery = java.time.Duration.ofMinutes(1);

    /**
     * Sets how long a failed hook waits before it is run again by this process; another time only
     * in a test.
     *
     * @param every The wait.
     */
    public static void retryEvery(final java.time.Duration every) {
        retryEvery = every;
    }

    /**
     * Sets what runs when a vault is opened in this process, and forgets which vaults it already
     * ran for.
     *
     * @param hook What to run, or {@code null} for nothing.
     */
    public static void onOpening(final @Nullable OpenedVault hook) {
        ON_OPENING.set(hook);
        OPENED.clear();
        TRIED.clear();
    }

    private java.util.Optional<org.fuin.porelo.vault.VaultFile.Opener> checked(
            final java.util.Optional<org.fuin.porelo.vault.VaultFile.Opener> opener) {
        final OpenedVault hook = ON_OPENING.get();
        if (hook == null) {
            return opener;
        }
        final Path file = paths().vault().vaultFile().toAbsolutePath();
        if (opener.isEmpty()) {
            // Shut again: its next opening is looked at anew.
            OPENED.remove(file);
            return opener;
        }
        if (OPENED.contains(file)) {
            return opener;
        }
        final java.util.concurrent.locks.ReentrantLock lock =
                OPENING_LOCKS.computeIfAbsent(
                        file, key -> new java.util.concurrent.locks.ReentrantLock());
        if (lock.isHeldByCurrentThread()) {
            // What the hook itself asks of this context.
            return opener;
        }
        // One thread moves, and the others wait: nothing is answered from the old names meanwhile.
        lock.lock();
        try {
            if (OPENED.contains(file) || !vault().exists()) {
                return opener;
            }
            final Long before = TRIED.get(file);
            if (before != null && System.nanoTime() - before < retryEvery.toNanos()) {
                return opener;
            }
            boolean done = false;
            try {
                done = hook.opened(this, opener.get());
            } catch (RuntimeException ex) {
                System.err.println(
                        "porelo: the old forge entries in the vault were not moved ("
                                + ex.getClass().getSimpleName()
                                + "); they are looked at again at a later opening");
                System.err.flush();
            }
            if (done) {
                OPENED.add(file);
                TRIED.remove(file);
            } else {
                TRIED.put(file, System.nanoTime());
            }
        } finally {
            lock.unlock();
        }
        return opener;
    }

    private java.util.Optional<org.fuin.porelo.vault.VaultFile.Opener> whatOpens() {
        if (vault().isHostVault()) {
            return hostVault.isOpen()
                    ? java.util.Optional.of(
                            org.fuin.porelo.vault.VaultFile.Opener.keptShare(hostVault::share))
                    : java.util.Optional.empty();
        }
        final char[] asked = ASKED.get(paths().vault().vaultFile().toAbsolutePath());
        if (asked != null && (!vault().exists() || vault().hasPassphrase())) {
            return java.util.Optional.of(
                    org.fuin.porelo.vault.VaultFile.Opener.passphrase(asked.clone()));
        }
        final java.util.Optional<char[]> passphrase =
                new org.fuin.porelo.vault.PassphraseTiers(
                                org.fuin.porelo.vault.KernelKeyring.source(
                                        paths().vault().vaultKeyringKey()))
                        .passphrase();
        if (passphrase.isPresent() && (!vault().exists() || vault().hasPassphrase())) {
            return java.util.Optional.of(
                    org.fuin.porelo.vault.VaultFile.Opener.passphrase(passphrase.get()));
        }
        return VaultShare.held(paths()).map(org.fuin.porelo.vault.VaultFile.Opener::share);
    }

    /**
     * Returns whatever opens this vault, asking a person for the passphrase when it is shut and
     * there is one to ask.
     *
     * <p>Without a terminal it asks nobody and returns what {@link #opener()} does, so a script,
     * the daemon and the watchers refuse as before. A wrong passphrase is asked again, {@value
     * #TRIES} times in all, whatever the retries factor.
     *
     * @param unlock Whether the answer unlocks the vault as {@code porelo vault unlock} does, for
     *     the same time, because a task needs it after this command: a task's start, run and
     *     resume. Otherwise it opens the vault for this command only.
     * @param err Where a wrong passphrase is said.
     * @return An opener, or empty when the vault is shut and stays shut.
     */
    public java.util.Optional<org.fuin.porelo.vault.VaultFile.Opener> openerAsking(
            final boolean unlock, final java.io.PrintWriter err) {
        try {
            return checked(
                    opening(
                            () ->
                                    vault().exists()
                                            ? askOpener(unlock, err)
                                            : java.util.Optional.empty()));
        } catch (final org.fuin.porelo.vault.VaultException ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return java.util.Optional.empty();
        }
    }

    private java.util.Optional<org.fuin.porelo.vault.VaultFile.Opener> askOpener(
            final boolean unlock, final java.io.PrintWriter err) {
        final String shown =
                unlock
                        ? "Vault passphrase (unlocks it as 'porelo vault unlock' does): "
                        : "Vault passphrase (for this command only): ";
        for (int tried = 0; tried < TRIES; tried++) {
            final char[] answer = prompt.ask(shown);
            if (answer == null) {
                return java.util.Optional.empty();
            }
            final boolean opens;
            try {
                opens = vault().accepts(answer);
            } catch (final org.fuin.porelo.vault.VaultException ex) {
                err.println("porelo: " + ex.getMessage());
                err.flush();
                return java.util.Optional.empty();
            }
            if (opens) {
                if (unlock && org.fuin.porelo.vault.KernelKeyring.available()) {
                    try {
                        // Until reboot, as 'vault unlock' without --for: the broker spends the
                        // tokens for the task's life, and the daemon and later sessions find it
                        // there.
                        new org.fuin.porelo.vault.KernelKeyring(paths().vault().vaultKeyringKey())
                                .store(answer, null);
                    } catch (final org.fuin.porelo.vault.VaultException ex) {
                        err.println(
                                "porelo: the vault opens, but the passphrase could not be kept: "
                                        + ex.getMessage());
                        err.flush();
                    }
                }
                ASKED.put(paths().vault().vaultFile().toAbsolutePath(), answer.clone());
                return java.util.Optional.of(
                        org.fuin.porelo.vault.VaultFile.Opener.passphrase(answer));
            }
            err.println("porelo: that passphrase does not open " + vault().path());
            err.flush();
        }
        return java.util.Optional.empty();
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
        if (!needed || !vault().exists()) {
            return;
        }
        // A kept passphrase that no longer opens the vault - changed elsewhere, or a vault replaced
        // - is dropped and
        // asked again, rather than every command failing in words that read like a damaged vault.
        // At a terminal only: checking costs one key derivation, and only a person there can be
        // asked again.
        if (Offer.atTerminal()
                && !ASKED.containsKey(paths().vault().vaultFile().toAbsolutePath())
                && org.fuin.porelo.vault.KernelKeyring.available()
                && stale(
                        new org.fuin.porelo.vault.PassphraseTiers(
                                        org.fuin.porelo.vault.KernelKeyring.source(
                                                paths().vault().vaultKeyringKey()))
                                .passphrase(),
                        typed -> vault().accepts(typed))) {
            new org.fuin.porelo.vault.KernelKeyring(paths().vault().vaultKeyringKey()).forget();
            err.println(
                    "porelo: the passphrase kept in this account's keyring no longer opens "
                            + vault().path()
                            + "; it was dropped");
            err.flush();
        }
        if (opener().isEmpty()) {
            openerAsking(unlock, err);
        }
    }

    /**
     * Says whether a kept passphrase no longer opens the vault.
     *
     * @param kept The passphrase kept, if any.
     * @param accepts Whether the vault takes a passphrase.
     * @return {@code true} when one is kept and the vault refuses it.
     */
    static boolean stale(
            final java.util.Optional<char[]> kept,
            final java.util.function.Predicate<char[]> accepts) {
        if (kept.isEmpty()) {
            return false;
        }
        try {
            return !accepts.test(kept.get());
        } catch (final RuntimeException ex) {
            return false;
        } finally {
            java.util.Arrays.fill(kept.get(), '\0');
        }
    }

    /** Forgets the passphrase typed in this process for this vault, once it no longer opens it. */
    public void forgetTyped() {
        final char[] asked = ASKED.remove(paths().vault().vaultFile().toAbsolutePath());
        if (asked != null) {
            java.util.Arrays.fill(asked, '\0');
        }
    }

    /**
     * Forgets every passphrase typed in this process, as a test that asked must before the next.
     */
    public static void forgetAsked() {
        ASKED.values().forEach(answer -> java.util.Arrays.fill(answer, '\0'));
        ASKED.clear();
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
        return new org.fuin.porelo.agent.api.InstalledAgents(
                paths().agents().agentDirectory(), paths().xdg().runtime(), limits());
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
        return paths().agents().providerDirectory().all();
    }

    /**
     * Returns a handle on the container runtime.
     *
     * @return Podman.
     */
    public org.fuin.porelo.runtime.Podman podman() {
        // Only the tasks Porelo recorded, each by the id it recorded: a container named like a task
        // is not one.
        // The agent's starts go into the AppArmor task profile where it holds.
        final org.fuin.porelo.runtime.Podman podman =
                new org.fuin.porelo.runtime.Podman(
                                runner,
                                "podman",
                                paths().egress().networkConfiguration(),
                                environment)
                        .confining(org.fuin.porelo.wire.AppArmorProfile.real().taskProfile())
                        .limitedBy(this::limits);
        return recognizesTasks ? podman.recognizing(this::recordedId) : podman;
    }

    /**
     * Returns the task containers on this machine, as the runtime {@link #podman()} gives lists
     * them: recognized by the ids Porelo recorded where this context recognizes tasks.
     *
     * @return The task containers.
     */
    public org.fuin.porelo.runtime.container.TaskContainers containers() {
        return podman().containers();
    }

    /**
     * Returns the commands run in a task's container, from the runtime {@link #podman()} gives.
     *
     * @return The commands.
     */
    public org.fuin.porelo.runtime.container.TaskCommands commands() {
        return podman().commands();
    }

    /**
     * Returns the files of a task's container, from the runtime {@link #podman()} gives.
     *
     * @return The files.
     */
    public org.fuin.porelo.runtime.container.TaskFiles files() {
        return podman().files();
    }

    /**
     * Returns the agent's sessions in the tasks, from the runtime {@link #podman()} gives.
     *
     * @return The sessions.
     */
    public org.fuin.porelo.runtime.container.TaskSessions sessions() {
        return podman().sessions();
    }

    /**
     * Returns the tasks' images, from the runtime {@link #podman()} gives.
     *
     * @return The images.
     */
    public org.fuin.porelo.runtime.container.TaskImages images() {
        return podman().images();
    }

    /**
     * Returns what the container runtime is and gives, from the runtime {@link #podman()} gives.
     *
     * @return The facts.
     */
    public org.fuin.porelo.runtime.container.RuntimeFacts facts() {
        return podman().facts();
    }

    /**
     * Returns podman's own process ids of the tasks, for a caller that must enter a task's
     * namespace.
     *
     * @return The process ids.
     */
    public org.fuin.porelo.runtime.PodmanProcesses processes() {
        return podman();
    }

    /**
     * Returns the task runner.
     *
     * @return Runner.
     */
    public TaskRunner tasks() {
        return new TaskRunner(runner, paths(), environment, this::limits);
    }
}
