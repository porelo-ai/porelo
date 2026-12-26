package org.fuin.porelo.app.vault;

import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.account.Offer;
import org.fuin.porelo.app.account.PoreloBinary;
import org.fuin.porelo.app.account.TerminalQuestions;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.vault.CommandPassphrase;
import org.fuin.porelo.vault.ConsolePassphrase;
import org.fuin.porelo.vault.KernelKeyring;
import org.fuin.porelo.vault.PassphraseSource;
import org.fuin.porelo.vault.PassphraseTiers;
import org.fuin.porelo.vault.StdinPassphrase;
import org.fuin.porelo.vault.SystemdCredential;
import org.fuin.porelo.vault.VaultException;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/**
 * Caches the vault passphrase in the kernel keyring for the rest of the session.
 *
 * <p>Without this an operator answers a passphrase prompt on every command. With it they answer
 * once per login, and the answer lives in the kernel rather than in any file - so it is gone at
 * logout and never survives a reboot.
 */
@Command(
        name = "unlock",
        mixinStandardHelpOptions = true,
        description =
                "Caches the vault passphrase in this account's kernel keyring, where the"
                        + " daemon and later sessions find it.")
public class VaultUnlockCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    @Option(
            names = "--forget",
            description = "Removes the cached passphrase instead. The same as 'vault lock'.")
    private boolean forget;

    @Option(
            names = "--passphrase-command",
            paramLabel = "<command>",
            description = "Command whose first output line is the passphrase.")
    private @Nullable String passphraseCommand;

    @Option(
            names = "--passphrase-stdin",
            description =
                    "Reads the passphrase as one line of standard input, for a program that hands it"
                            + " over, as over an ssh channel. Not at a terminal.")
    private boolean passphraseStdin;

    @Option(
            names = "--share-stdin",
            description = "Reads exactly 32 binary bytes then end of input. Not at a terminal.")
    private boolean shareStdin;

    @Option(names = "--json", description = "Prints a share unlock outcome as a JSON object.")
    private boolean json;

    @Option(
            names = "--systemd-credential",
            paramLabel = "<file>",
            description = "systemd-creds encrypted file holding the passphrase.")
    private @Nullable String systemdCredential;

    @Option(
            names = "--for",
            paramLabel = "<duration>",
            description =
                    "How long to keep it: 45s, 30m, 8h. Without this it is kept until"
                            + " 'vault lock' or until your last session ends.")
    private @Nullable String keepFor;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.UNSET;

    @Override
    public void setContext(PoreloContext context) {
        this.context = context;
    }

    /**
     * Reads a duration written the way somebody types it.
     *
     * <p>Not ISO-8601: an operator bounding an unlock writes {@code 30m}, not {@code PT30M}, and a
     * flag nobody can use without reading the help is a flag nobody uses.
     *
     * @param text Value of {@code --for}, or {@code null}.
     * @return The duration, or {@code null} when none was given.
     * @throws IllegalArgumentException If it cannot be read, saying what was expected.
     */
    static java.time.@org.jspecify.annotations.Nullable Duration duration(
            @org.jspecify.annotations.Nullable String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        final String said = text.strip().toLowerCase(java.util.Locale.ROOT);
        final java.util.regex.Matcher matcher =
                java.util.regex.Pattern.compile("^(\\d+)([smh])$").matcher(said);
        if (!matcher.matches()) {
            throw new IllegalArgumentException(
                    "cannot read '" + text + "' as a duration;" + " write it as 45s, 30m or 8h");
        }
        final long amount = Long.parseLong(matcher.group(1));
        if (amount == 0) {
            // Zero would be a key the kernel discards at once, which reads as "unlock did nothing"
            // - and somebody who means that has 'vault lock'.
            throw new IllegalArgumentException(
                    "'--for 0"
                            + matcher.group(2)
                            + "' would discard it immediately; use 'porelo vault lock' to not cache one");
        }
        return switch (matcher.group(2)) {
            case "s" -> java.time.Duration.ofSeconds(amount);
            case "m" -> java.time.Duration.ofMinutes(amount);
            default -> java.time.Duration.ofHours(amount);
        };
    }

    @Override
    public Integer call() {

        final PrintWriter out = spec.commandLine().getOut();
        final PrintWriter err = spec.commandLine().getErr();

        if (forget) {
            // One implementation, under both names: an operator who locks through the older flag
            // must be told the same thing about the tasks that are still running.
            return VaultLockCommand.lock(context, out);
        }

        if (!context.vault().exists()
                && !shareStdin
                && asker != Offer.Asker.NOBODY
                && new Offer(asker, false, false, err)
                        .resolve(
                                new Offer.Remedy(
                                        "there is no vault at "
                                                + context.vault().path()
                                                + " to unlock",
                                        "Make one now, as 'porelo vault init' does - it asks the passphrase twice and keeps it?",
                                        "porelo vault init",
                                        "",
                                        false,
                                        () ->
                                                context.exec()
                                                                .applyAsInt(
                                                                        List.of(
                                                                                PoreloBinary.path(),
                                                                                "vault",
                                                                                "init"))
                                                        == 0,
                                        () -> context.vault().exists()))) {
            out.println("vault     made, and unlocked by 'porelo vault init'");
            out.flush();
            return 0;
        }
        if (!context.vault().exists() && !shareStdin) {
            // Refused before anything is asked: a passphrase cached for a vault that does not exist
            // opens nothing, and the first 'vault put' then made the vault with it - typed once, so
            // a typo became the passphrase with nothing to compare it against. 'vault init' asks
            // twice.
            err.println(
                    "porelo: there is no vault at "
                            + context.vault().path()
                            + " to unlock -"
                            + " create it with 'porelo vault init', which sets the passphrase and caches it;"
                            + " nothing was cached");
            err.flush();
            return 1;
        }

        // A command given wrongly is said so first, as 'vault init' does: in a container whose
        // keyring is refused, the 69 below hid the 64 of a passphrase typed at a terminal.
        final String refused =
                VaultStdin.shareRefusal(
                        context, shareStdin, passphraseStdin, passphraseCommand, systemdCredential);
        if (refused != null) {
            err.println("porelo: " + refused);
            err.flush();
            return 64;
        }

        if (shareStdin) {
            return fromShare(out, err);
        }

        try {
            context.requirePassphraseSlot();
        } catch (final VaultException ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return 70;
        }

        if (!KernelKeyring.available()) {
            err.println(
                    "porelo: "
                            + KernelKeyring.unavailable()
                            + ", so the passphrase cannot be cached");
            err.flush();
            return 69;
        }
        final var runner = context.runner();
        final List<PassphraseSource> sources =
                new ArrayList<>(
                        List.of(
                                new SystemdCredential(runner, systemdCredential),
                                new CommandPassphrase(runner, passphraseCommand)));
        if (context.input().canPrompt()
                && System.console() != null
                && System.console().isTerminal()) {
            sources.add(new ConsolePassphrase("Vault passphrase: "));
        }
        final PassphraseTiers tiers = new PassphraseTiers(sources);

        final java.util.Optional<char[]> supplied;
        try {
            // Standard input is the only source when given: its caller has no terminal to fall
            // back to, and a prompt it cannot answer would hang it.
            supplied =
                    passphraseStdin
                            ? new StdinPassphrase(context.input().stream()).passphrase()
                            : tiers.passphrase();
        } catch (VaultException ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return 70;
        }
        if (supplied.isEmpty()) {
            if (context.input().terminal()) {
                err.println(
                        "porelo: No passphrase available, tried: "
                                + String.join(", ", tiers.names())
                                + "; pipe a passphrase on standard input with --passphrase-stdin, or use --passphrase-command");
                err.flush();
                return 70;
            }
            err.println(
                    passphraseStdin
                            ? "porelo: standard input gave no passphrase; supply one line with --passphrase-stdin - nothing was cached"
                            : "porelo: no passphrase is available and there is no terminal to ask; use --passphrase-command or --passphrase-stdin - nothing was cached");
            err.flush();
            return 70;
        }
        final char[] passphrase = supplied.get();
        try {
            // Caching an unverified passphrase moves the failure to the next command, where it
            // reads as a possibly corrupt vault.
            final var vault = context.vault();
            if (!vault.accepts(passphrase)) {
                err.println(
                        "porelo: that passphrase does not open "
                                + vault.path()
                                + " - nothing was cached; check --passphrase-command or --passphrase-stdin");
                err.flush();
                return 70;
            }
            final java.time.Duration bound;
            try {
                bound = duration(keepFor);
            } catch (IllegalArgumentException ex) {
                err.println("porelo: " + ex.getMessage());
                err.flush();
                return 2;
            }
            new KernelKeyring(context.paths().vault().vaultKeyringKey()).store(passphrase, bound);
            out.println(
                    bound == null
                            ? "cached in this account's kernel keyring - the daemon and later sessions"
                                    + " find it, and it is gone at reboot"
                            : "cached in the kernel keyring; the kernel discards it in " + keepFor);
            out.flush();
            return 0;
        } catch (VaultException ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return 70;
        } finally {
            java.util.Arrays.fill(passphrase, '\0');
        }
    }

    private int fromShare(final PrintWriter out, final PrintWriter err) {
        byte[] share = null;
        try {
            share = VaultStdin.share(context);
            if (!context.vault().exists()) {
                if (json)
                    out.println(
                            org.fuin.porelo.contracts.base.Json.write(
                                    java.util.Map.of("vault", "absent")));
                else
                    err.println("porelo: there is no vault; run 'porelo vault init --share-stdin'");
                out.flush();
                err.flush();
                return 66;
            }
            final java.time.Duration bound = duration(keepFor);
            if (!context.vault().isHostVault()) {
                throw new org.fuin.porelo.vault.NotAHostVaultException();
            }
            if (bound != null) {
                throw new IllegalArgumentException(
                        "A host share is held until lock, clear or reboot; omit --for");
            }
            context.hostVault().keep(share);
            HostVaultSharing.warnWhenARestartShuts(context, err);
            out.println(
                    json
                            ? org.fuin.porelo.contracts.base.Json.write(
                                    java.util.Map.of("vault", "open"))
                            : "unlocked  held by this account's vault owner");
            out.flush();
            return 0;
        } catch (final org.fuin.porelo.vault.NotAHostVaultException ex) {
            if (json) {
                out.println(
                        org.fuin.porelo.contracts.base.Json.write(
                                java.util.Map.of("vault", "not-a-host-vault")));
                out.flush();
            }
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return 65;
        } catch (final org.fuin.porelo.vault.OtherVaultKeyException ex) {
            if (json) {
                out.println(
                        org.fuin.porelo.contracts.base.Json.write(
                                java.util.Map.of("vault", "other-key")));
                out.flush();
            } else {
                err.println("porelo: " + ex.getMessage() + " Nothing was changed or cleared.");
                err.flush();
            }
            return 77;
        } catch (final IllegalArgumentException ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return 64;
        } catch (final VaultException ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return 70;
        } finally {
            if (share != null) {
                java.util.Arrays.fill(share, (byte) 0);
            }
        }
    }

    /**
     * Who is asked, where a refusal would name the command: this process's terminal, or nobody
     * without one.
     */
    Offer.Asker asker = Offer.atTerminal() ? TerminalQuestions.asker() : Offer.Asker.NOBODY;
}
