package org.fuin.porelo.app.account;

import java.io.PrintWriter;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.ToIntFunction;
import java.util.function.UnaryOperator;
import org.fuin.porelo.core.credential.CredentialRegistry;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.VaultException;
import org.fuin.porelo.vault.VaultFile;
import org.fuin.porelo.wire.LimitFactors;

/**
 * What an answer about the person or the organization needs of the machine: its account, its
 * programs and its vault. It names no container runtime, no agent and no gate, so that a program
 * for a machine without them hands out the same.
 */
public interface AccountContext {

    /** Returns what runs external programs. */
    CommandRunner runner();

    /** Returns where files lie. */
    AccountPaths paths();

    /** Returns what runs a command on this process's terminal and waits for it. */
    ToIntFunction<List<String>> exec();

    /** Returns what reads an environment variable. */
    UnaryOperator<String> environment();

    /** Returns this process's standard input. */
    StandardInput input();

    /** Returns what reads project files. */
    ProjectReader projectReader();

    /**
     * The account's settings from {@code config.yml}.
     *
     * @return The settings.
     * @throws IllegalArgumentException Naming the key, when the file holds an unknown key or a bad
     *     value.
     */
    AccountConfig account();

    /** Returns the four factors every time limit follows. */
    LimitFactors limits();

    /**
     * Returns whatever can open the vault without asking anybody.
     *
     * @return An opener, or empty when the vault is shut.
     */
    Optional<VaultFile.Opener> opener();

    /**
     * Returns what {@link #opener()} does, without what a first opening moves in the vault: for a
     * run that writes nothing.
     *
     * @return An opener, or empty when the vault is shut.
     */
    Optional<VaultFile.Opener> openerWithoutMoving();

    /**
     * Asks a person for the vault's passphrase when it is needed, shut and there is one to ask.
     *
     * @param needed Whether the caller needs the vault.
     * @param unlock Whether the passphrase is kept as {@code porelo vault unlock} keeps it.
     * @param err Where a wrong passphrase is said.
     */
    void openIfShut(boolean needed, boolean unlock, PrintWriter err);

    /**
     * Returns what this machine is configured to connect out with.
     *
     * <p>Read fresh each time: it is a small file, and a person who has just written one expects
     * the next command to use it.
     *
     * @return The registry, empty when there is no file or it cannot be read.
     */
    default CredentialRegistry credentialRegistry() {
        // Each record is checked against its adapter where it is used, so one record of an adapter
        // that is gone or whose services changed never stops a read of the others.
        return CredentialRegistry.read(paths().vault().credentialRegistry());
    }

    /**
     * Returns the vault file.
     *
     * @return The vault.
     */
    default VaultFile vault() {
        return new VaultFile(paths().vault().vaultFile());
    }

    /**
     * Says whether this account has a vault, open or shut.
     *
     * @return Whether it has.
     */
    default boolean hasVault() {
        return vault().exists();
    }

    /**
     * Returns the credentials the vault holds, or nothing when they cannot be read.
     *
     * <p>The distinction an empty map cannot make. One means "there is no vault", "it is locked"
     * and "it cannot be decrypted" as well as "it is empty", and anything reporting the store's
     * state has to tell the last from the others: "we cannot tell you until you unlock it" and "it
     * is not there" are different sentences, and only one of them is somebody's problem to fix
     * before starting a task.
     *
     * <p>A vault that does not exist reads as an empty set rather than as unreadable. There is
     * nothing to unlock, and telling somebody to unlock it is the one instruction that cannot help
     * them.
     *
     * @return The entries, possibly empty, or empty when the vault is locked or unreadable.
     */
    default Optional<Map<String, VaultEntry>> readableCredentials() {
        final VaultFile vault = vault();
        if (!vault.exists()) {
            return Optional.of(Map.of());
        }
        final Optional<VaultFile.Opener> opener = opener();
        if (opener.isEmpty()) {
            return Optional.empty();
        }
        try {
            // A task's own tokens are not credentials: no listing and no choice may see them.
            return Optional.of(CredentialSecrets.readable(vault.read(opener.get())));
        } catch (VaultException ex) {
            // A wrong passphrase or a damaged file. Unreadable rather than empty: the operator has
            // something to fix either way, and reporting it as empty hides it.
            return Optional.empty();
        }
    }

    /** A command that is handed the context before it runs. */
    interface Aware {

        /**
         * Hands the command its context.
         *
         * @param context The context.
         */
        void setContext(AccountContext context);
    }
}
