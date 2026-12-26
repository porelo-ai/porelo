package org.fuin.porelo.app.vault;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.UncheckedIOException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.account.ForgeToken;
import org.fuin.porelo.app.account.HostForgeSettings;
import org.fuin.porelo.app.account.NeedCredentials;
import org.fuin.porelo.app.account.Offer;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.model.CredentialDeclarations;
import org.fuin.porelo.app.model.HostCentral;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialNeed;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.core.credential.NoCredential;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.vault.VaultException;
import org.fuin.porelo.vault.VaultFile;
import org.fuin.porelo.wire.RootOwnedFile;
import org.fuin.porelo.wire.SystemProgram;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/**
 * Mints a fresh forge token for this person on a host through {@code sudo -n /usr/sbin/porelo-host
 * forge issue-token} and stores it in this account's vault as a credential held by the person at
 * the host's forge instance.
 *
 * <p><strong>The token never touches a command line, log or exception message.</strong> It is read
 * from the child process's standard output as one bounded line and written straight into the vault,
 * opening the vault with a passphrase prompt only when it is shut and a terminal is present.
 */
@Command(
        name = "forge-token",
        mixinStandardHelpOptions = true,
        exitCodeOnInvalidInput = 64,
        description =
                "Mints this person's forge token on the host and stores it in the vault as a"
                        + " credential held by the person at the host's forge.")
public class HostForgeTokenCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    /** The root-owned host program, invoked by this absolute path only. */
    public static final Path HOST_PROGRAM = Path.of("/usr/sbin/porelo-host");

    /** Where the host's forge settings are published by root. */
    public static final Path FORGE_CONF = HostForgeSettings.FILE;

    /** The command's own check of the host program, one instance, so a test can see it is used. */
    private static final UnaryOperator<Path> TAKEN = SystemProgram::at;

    /** The command's own finder of checked system programs. */
    private static final Function<String, Path> FOUND = SystemProgram::find;

    /** The command's own question whether a terminal is present. */
    private static final BooleanSupplier AT_TERMINAL = Offer::atTerminal;

    /** The command's own declaring of the credential. */
    private static final Function<PoreloContext, CredentialDeclarations> DECLARING =
            HostForgeTokenCommand::declaring;

    /** A shut vault's exit, as the organization's commands answer it, apart from other refusals. */
    static final int VAULT_SHUT = 77;

    private static final Pattern TOKEN_LINE = Pattern.compile("^[0-9a-f]{40}$");
    private static final int TOKEN_LENGTH = 40;

    @Option(names = "--if-forge", description = "Does nothing when this host runs no local forge.")
    private boolean ifForge;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.UNSET;

    /** Where the host's forge settings are; another path only in a test. */
    Path forgeConf = FORGE_CONF;

    /** Reads file ownership and mode for {@link #forgeConf}; another reader only in a test. */
    RootOwnedFile.Attributes attributes = HostCentral.ATTRIBUTES;

    /** The host program path; another path only in a test. */
    Path hostProgram = HOST_PROGRAM;

    /** Checks the host program before it runs; another check only in a test. */
    UnaryOperator<Path> taken = TAKEN;

    /** Finds a checked system program; another finder only in a test. */
    Function<String, Path> found = FOUND;

    /** Whether a terminal is present to ask a passphrase on; another check only in a test. */
    BooleanSupplier terminal = AT_TERMINAL;

    /**
     * Declares the credential and stores its value; asked nothing of the forge, as the token was
     * minted a moment ago. Another only in a test.
     */
    Function<PoreloContext, CredentialDeclarations> declarations = DECLARING;

    /** Takes the token once it is read; only a gathered transfer's issuer keeps it. */
    java.util.function.Consumer<String> received = secret -> {};

    /** The token this issuer's run read, kept for a gathered transfer until it is taken. */
    private char[] issued = new char[0];

    /**
     * Makes the issuer a gathered transfer runs: the command as it stands, with its own reading of
     * the host's forge settings and programs, none supplied by the caller, and a passphrase asked
     * only when the transfer may ask and a terminal is present.
     *
     * @param context The context the gathering runs in.
     * @param asking Whether the transfer may ask the person at a terminal.
     * @return The issuer; after its run, {@link #issued()} gives the token it read.
     */
    public static HostForgeTokenCommand forGathering(
            final PoreloContext context, final boolean asking) {
        final HostForgeTokenCommand issuer = new HostForgeTokenCommand();
        issuer.setContext(context);
        final BooleanSupplier terminal = issuer.terminal;
        issuer.terminal = () -> asking && terminal.getAsBoolean();
        issuer.keeping();
        return issuer;
    }

    /**
     * Makes a gathered transfer's issuer with other readings of the host's files and programs, for
     * a test of the transfer.
     *
     * @param context The context the gathering runs in.
     * @param forgeConf Where the host's forge settings are.
     * @param attributes Reads file ownership and mode of the settings.
     * @param taken Checks the host program before it runs.
     * @param found Finds a checked system program.
     * @param declarations Declares the credential and stores its value.
     * @param terminal Whether a terminal is present to ask a passphrase on.
     * @return The issuer; after its run, {@link #issued()} gives the token it read.
     */
    static HostForgeTokenCommand gathering(
            final PoreloContext context,
            final Path forgeConf,
            final RootOwnedFile.Attributes attributes,
            final UnaryOperator<Path> taken,
            final Function<String, Path> found,
            final Function<PoreloContext, CredentialDeclarations> declarations,
            final BooleanSupplier terminal) {
        final HostForgeTokenCommand issuer = new HostForgeTokenCommand();
        issuer.setContext(context);
        issuer.forgeConf = forgeConf;
        issuer.attributes = attributes;
        issuer.taken = taken;
        issuer.found = found;
        issuer.declarations = declarations;
        issuer.terminal = terminal;
        issuer.keeping();
        return issuer;
    }

    /**
     * Keeps the token this issuer reads, which a gathered transfer uses even when the vault's
     * update fails.
     */
    private void keeping() {
        received =
                secret -> {
                    java.util.Arrays.fill(issued, '\0');
                    issued = secret.toCharArray();
                };
    }

    /**
     * Returns the token this gathered transfer's issuer read, and forgets it here; empty when it
     * read none. The caller wipes it.
     *
     * @return The token, or an empty array.
     */
    public char[] issued() {
        final char[] token = issued;
        issued = new char[0];
        return token;
    }

    @Override
    public void setContext(final PoreloContext context) {
        this.context = context;
    }

    @Override
    public Integer call() {
        final PrintWriter err = spec.commandLine().getErr();
        if (ifForge && missingPlain(forgeConf)) {
            return 0;
        }
        final HostForgeSettings read = HostForgeSettings.read(forgeConf, attributes);
        if (read != null && ifForge && read.accounts() <= 1 && read.account().isEmpty()) {
            return 0;
        }
        // The token is declared at the forge's instance on this host, so its port is needed.
        final String refused = HostForgeSettings.refusal(read, forgeConf, true);
        if (refused != null) {
            err.println("porelo: " + refused);
            err.flush();
            return 69;
        }
        final HostForgeSettings settings =
                Objects.requireNonNull(read, "absent forge settings are refused");

        try {
            taken.apply(hostProgram);
        } catch (final UncheckedIOException | IllegalArgumentException ex) {
            err.println("porelo: " + hostProgram + " is not a program root alone can change");
            err.flush();
            return 69;
        }

        final Path sudo;
        try {
            sudo = found.apply("sudo");
        } catch (final UncheckedIOException | IllegalArgumentException ex) {
            err.println(
                    "porelo: sudo is not a program root alone can change; install or repair the"
                            + " system sudo package");
            err.flush();
            return 69;
        }

        Optional<VaultFile.Opener> opener;
        try {
            if (!context.vault().exists()) {
                err.println("porelo: there is no vault; run 'porelo vault init' first");
                err.flush();
                return 69;
            }
            opener = context.opener();
            if (opener.isEmpty()) {
                if (context.vault().isHostVault()) {
                    err.println(
                            "porelo: the host vault is shut; run 'porelo host unlock <host>' from"
                                    + " your own computer first");
                    err.flush();
                    return VAULT_SHUT;
                }
                if (!terminal.getAsBoolean()) {
                    err.println("porelo: the vault is shut; run 'porelo vault unlock' first");
                    err.flush();
                    return VAULT_SHUT;
                }
                context.openIfShut(true, true, err);
                opener = context.opener();
                if (opener.isEmpty()) {
                    err.println("porelo: the vault is shut; run 'porelo vault unlock' first");
                    err.flush();
                    return VAULT_SHUT;
                }
            }
            // Issuing a token revokes the previous one even if storing its replacement fails.
            context.vault().read(opener.get());
        } catch (final VaultException ex) {
            err.println("porelo: the vault refused the person's forge token; unlock it and retry");
            err.flush();
            return 65;
        }

        final Optional<VaultFile.Opener> openerForIssue = opener;
        try {
            return FileLocks.holding(
                    lock(context), () -> issue(settings, sudo, openerForIssue, err));
        } catch (IOException ex) {
            err.println("porelo: the forge token issuance lock could not be held");
            err.flush();
            return 69;
        }
    }

    private int issue(
            HostForgeSettings settings,
            Path sudo,
            Optional<VaultFile.Opener> opener,
            PrintWriter err) {
        // Before the token is minted: without the name it is sent with, the helper's words could
        // not be cleared of it.
        final String user;
        try {
            user = HostForgeSettings.tokenUser(context, forgeConf);
        } catch (final CredentialRefusal ex) {
            err.println("porelo: " + ex.getMessage() + "; nothing was rotated");
            err.flush();
            return 69;
        }
        // Before the token is minted, which revokes the one in use: a record that cannot be kept
        // (two credentials answering, the vault shut) refuses here and rotates nothing.
        try {
            declarations
                    .apply(context)
                    .store(personRecord(settings), "0".repeat(TOKEN_LENGTH), true);
        } catch (final VaultException | IOException ex) {
            err.println("porelo: the vault refused the person's forge token; unlock it and retry");
            err.flush();
            return 65;
        } catch (final CredentialRefusal ex) {
            err.println(
                    "porelo: the person's forge token would be refused as a credential: "
                            + ex.getMessage()
                            + "; nothing was rotated");
            err.flush();
            return 65;
        }
        final CommandResult issued;
        try {
            issued =
                    HostGatherRunner.system(
                            context,
                            org.fuin.porelo.core.process.Command.of(
                                            sudo.toString(),
                                            "-n",
                                            hostProgram.toString(),
                                            "forge",
                                            "issue-token")
                                    .in(Path.of("/"))
                                    .withChosenEnvironment(
                                            java.util.Map.of(
                                                    "PATH", "/usr/sbin:/usr/bin", "LC_ALL", "C")));
        } catch (final CommandException | HostGatherRefusal ex) {
            err.println(
                    "porelo: sudo -n "
                            + HOST_PROGRAM
                            + " forge issue-token could not run; check the sudo rule for this"
                            + " account");
            err.flush();
            return 69;
        }

        if (!issued.successful()) {
            final String stderr = issued.standardError().strip();
            if (sudoRefused(stderr)) {
                err.println(
                        "porelo: sudo -n "
                                + HOST_PROGRAM
                                + " forge issue-token was refused; check the sudo rule for this"
                                + " account");
                err.flush();
                return 69;
            }
            if (!stderr.isEmpty()) {
                err.println(safeWords(user, stderr, issued.standardOutput()));
                err.flush();
            }
            // The helper's own 77 is no shut vault; only this command's shut vault answers 77.
            return issued.exitCode() == VAULT_SHUT ? 69 : issued.exitCode();
        }

        final String secret = readTokenLine(issued.standardOutput());
        if (secret == null) {
            err.println("porelo: the host answered no valid forge token");
            err.flush();
            return 69;
        }
        received.accept(secret);
        try {
            final CredentialDeclarations.Stored stored =
                    declarations.apply(context).store(personRecord(settings), secret, false);
            if (!"READY".equals(stored.outcome())) {
                err.println(
                        "porelo: the person's forge token was not stored ("
                                + stored.detail()
                                + "); fix that and retry");
                err.flush();
                return 65;
            }
        } catch (final VaultException | IOException ex) {
            err.println("porelo: the vault refused the person's forge token; unlock it and retry");
            err.flush();
            return 65;
        } catch (final CredentialRefusal ex) {
            err.println(
                    "porelo: the person's forge token was refused as a credential: "
                            + ex.getMessage());
            err.flush();
            return 65;
        }
        return 0;
    }

    /**
     * The record the person's token at the host's forge is kept as: the one that already answers
     * what the person's use of the forge needs, else a new one for the whole instance, held by the
     * person. Replacing a record keeps its id, so nothing that names it changes.
     */
    private Credential personRecord(final HostForgeSettings settings) {
        final Credential.Account account =
                settings.account().isBlank()
                        ? null
                        : new Credential.Account(null, settings.account());
        final CredentialNeed need = settings.personNeed("review", "read");
        try {
            final Credential held =
                    new NeedCredentials(context).answerKinds(need, java.util.Set.of("token"));
            if (held.exception() == null && held.source() == Credential.Source.VAULT) {
                return held.account() == null && account != null
                        ? held.withAccount(account, false)
                        : held;
            }
        } catch (final NoCredential none) {
            // None yet: one is declared below.
        }
        return new Credential(
                settings.personId(),
                settings.instance(),
                null,
                NeedCredentials.PERSON,
                account,
                "token",
                java.util.Map.of(),
                java.util.Map.of(),
                Credential.Source.VAULT,
                null,
                null,
                false);
    }

    /** The lock a token's issue and a gathered transfer hold one at a time. */
    public static Path lock(final PoreloContext context) {
        return context.paths().xdg().state().resolve("host-forge-token.lock");
    }

    /** Public for {@code app.project}, which uses it from its own package. */
    public static CredentialDeclarations declaring(final PoreloContext context) {
        return new CredentialDeclarations(context, (record, value) -> null);
    }

    private boolean missingPlain(final Path file) {
        try {
            attributes.read(file);
            return false;
        } catch (final NoSuchFileException ex) {
            return true;
        } catch (final IOException ex) {
            return false;
        }
    }

    private static boolean sudoRefused(final String stderr) {
        final String lower = stderr.toLowerCase(Locale.ROOT);
        return lower.startsWith("sudo:")
                || lower.contains("a password is required")
                || lower.contains("a terminal is required")
                || lower.contains("no tty present")
                || lower.contains("sudoers")
                || lower.contains("not allowed to execute");
    }

    private static String safeWords(final String user, final String stderr, final String stdout) {
        String words = stderr;
        // Stdout belongs to the secret channel even when minting fails.
        for (final String line : stdout.lines().toList()) {
            if (!line.isEmpty()) {
                words = new ForgeToken(user, line).takenOutOf(words, "[redacted]");
            }
        }
        return words.replaceAll("[0-9a-f]{40}", "[redacted]")
                .replaceAll("[\\p{Cntrl}&&[^\n]]", "?");
    }

    private static @Nullable String readTokenLine(final String stdout) {
        String text = stdout;
        if (text.endsWith("\n")) {
            text = text.substring(0, text.length() - 1);
        }
        if (text.endsWith("\r")) {
            text = text.substring(0, text.length() - 1);
        }
        if (!TOKEN_LINE.matcher(text).matches()) {
            return null;
        }
        return text;
    }
}
