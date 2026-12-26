package org.fuin.porelo.app.vault;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.fuin.porelo.app.account.VaultNames;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.CredentialLifetime;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.vault.OpenSshPrivateKey;
import org.fuin.porelo.vault.StoredKey;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.VaultException;
import org.fuin.porelo.vault.VaultFile;
import org.jspecify.annotations.Nullable;

/** Prepares a credential, reads keys back and replaces an entry under the vault's lock. */
public final class VaultPutting {

    /** A put's input; the value and settings are never described by {@code toString}. */
    public record Request(
            String name,
            String value,
            @Nullable String type,
            Map<String, String> settings,
            @Nullable String fromFile) {
        public Request {
            settings =
                    java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(settings));
        }

        @Override
        public String toString() {
            return "Request[name=" + name + "]";
        }
    }

    /** The stored entry and whether it changed; never describes the value. */
    public record Result(VaultEntry entry, boolean written) {
        @Override
        public String toString() {
            return "Result[written=" + written + "]";
        }
    }

    /**
     * A key preparation event, independent of how it is displayed.
     *
     * @param algorithm The readable key's algorithm, empty for a conversion event.
     * @param converted Whether a copy was converted, before the key is read back.
     */
    public record Read(String algorithm, boolean converted) {}

    /** The kind of invalid input, independent of any interface's exit codes. */
    public enum Problem {
        /** A name reserved for Porelo's internal entries. */
        NAME,
        /** A public key file where the private half is required. */
        PUBLIC_KEY,
        /** No value was given. */
        EMPTY,
        /** Invalid settings. */
        SETTINGS
    }

    /** A refusal carrying an explanation, never the value. */
    public static final class Invalid extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final Problem problem;

        Invalid(final Problem problem, final String message) {
            super(message);
            this.problem = problem;
        }

        /**
         * @return The kind of invalid input.
         */
        public Problem problem() {
            return problem;
        }
    }

    private final VaultFile vault;
    private final Supplier<VaultFile.Opener> opener;
    private final CommandRunner runner;

    /**
     * Constructor.
     *
     * @param vault The vault.
     * @param opener Opens it only after the value has been checked.
     * @param runner Converts an unreadable key's copy when necessary.
     */
    public VaultPutting(
            final VaultFile vault,
            final Supplier<VaultFile.Opener> opener,
            final CommandRunner runner) {
        this.vault = vault;
        this.opener = opener;
        this.runner = runner;
    }

    /**
     * Checks and stores one credential.
     *
     * @param request What to store.
     * @param notice Receives key-read notices, never a key or value.
     * @return What was stored and whether it changed.
     * @throws Invalid If the name, the key file, the value or the settings are refused; nothing was
     *     stored.
     * @throws VaultException If a key cannot be converted or read, or the vault cannot be written.
     */
    public Result put(final Request request, final Consumer<Read> notice) {
        requireName(request.name());
        if (request.fromFile() != null && request.fromFile().endsWith(".pub")) {
            throw new Invalid(
                    Problem.PUBLIC_KEY,
                    request.fromFile()
                            + " is a public key. A machine signs with the"
                            + " private half - the same path without '.pub'.");
        }
        String value =
                request.fromFile() == null
                        ? request.value()
                        : fileValue(request.value(), request.type());
        String type = request.type();
        if (OpenSshPrivateKey.looksLikeAnyPrivateKey(value)) {
            final Key key = checkedKey(converted(runner, value, notice), request.name());
            value = key.value();
            if (type == null) {
                type = "ssh-key";
            }
            notice.accept(new Read(key.algorithm(), false));
        }
        if (value.isEmpty()) {
            throw new Invalid(
                    Problem.EMPTY,
                    "nothing on standard input. Use: echo <secret> | porelo vault put "
                            + request.name());
        }
        final String malformed = CredentialLifetime.malformedEnd(request.settings());
        if (malformed != null) {
            throw new Invalid(Problem.SETTINGS, malformed + "; nothing was stored");
        }
        final VaultEntry entry;
        try {
            entry = new VaultEntry(value, type, request.settings());
        } catch (IllegalArgumentException ex) {
            throw new Invalid(Problem.SETTINGS, String.valueOf(ex.getMessage()));
        }
        final boolean written =
                vault.update(opener.get(), entries -> replace(entries, request.name(), entry));
        return new Result(entry, written);
    }

    /** Stores an already prepared entry, leaving an identical entry unchanged. */
    public static boolean put(
            final VaultFile vault,
            final char[] passphrase,
            final String name,
            final VaultEntry entry) {
        return vault.update(passphrase, entries -> replace(entries, name, entry));
    }

    /**
     * Refuses internal names before a caller reads any input.
     *
     * @param name The requested name.
     */
    static void requireName(final String name) {
        if (name.startsWith(VaultNames.HOST_IDENTITY_PREFIX)) {
            throw new Invalid(
                    Problem.NAME,
                    "names starting with '"
                            + VaultNames.HOST_IDENTITY_PREFIX
                            + "' hold a host's identity, which Porelo keeps for that host; choose"
                            + " another");
        }
        if (TaskSecrets.reserved(name)) {
            throw new Invalid(
                    Problem.NAME,
                    "names starting with '"
                            + TaskSecrets.PREFIX
                            + "' belong to tasks; choose another");
        }
    }

    /** Whether a name belongs to a declared credential or to an old forge entry. */
    static boolean isForgeCredential(final PoreloContext context, final String name) {
        return name.startsWith("credential/")
                || name.equals("git.token")
                || name.equals("git.ssh")
                || name.equals("ssh.default")
                || name.startsWith("git.token.")
                || name.startsWith("git.ssh.")
                || name.startsWith("git.author.")
                || name.endsWith(".person")
                || name.endsWith(".central")
                || context.credentialRegistry().all().stream()
                        .anyMatch(record -> record.id().equals(name));
    }

    /** Replaces an entry and removes the client secret belonging to its old sign-in. */
    public static Map<String, VaultEntry> replace(
            final Map<String, VaultEntry> entries, final String name, final VaultEntry entry) {
        entries.put(name, entry);
        entries.remove(TaskSecrets.CLIENT_SECRET_PREFIX + name);
        return entries;
    }

    /** Reads a file's value as standard input would, preserving complete private keys. */
    public static String fileValue(final String raw, final @Nullable String kind) {
        return OpenSshPrivateKey.looksLikeAnyPrivateKey(raw) ? raw : grantValue(raw.strip(), kind);
    }

    /** An empty grant value denotes a public client. */
    public static String grantValue(final String value, final @Nullable String kind) {
        return value.isEmpty() && isGrantKind(kind) ? GrantEntry.NO_SECRET : value;
    }

    /** Whether an entry's kind is a device or code grant, whose client secret may be absent. */
    static boolean isGrantKind(final @Nullable String kind) {
        return org.fuin.porelo.vault.oauth.DeviceGrant.KIND.equals(kind)
                || org.fuin.porelo.vault.oauth.CodeGrant.KIND.equals(kind);
    }

    /** A validated key and its algorithm, with the value redacted in descriptions. */
    record Key(String value, String algorithm) {
        @Override
        public String toString() {
            return "Key[algorithm=" + algorithm + "]";
        }
    }

    /** Reads a key back before any caller can store it. */
    static Key checkedKey(final String value, final String name) {
        final String stored = StoredKey.toStore(value);
        final var read = StoredKey.of(stored, name);
        return new Key(stored, read.authorizedKeysLine().split("\\s+")[0]);
    }

    /** Converts only a copy of an unreadable OpenSSH key, then removes that copy. */
    static String converted(
            final CommandRunner runner, final String text, final Consumer<Read> notice) {
        if (!OpenSshPrivateKey.looksLikeOne(text)) {
            return text;
        }
        final OpenSshPrivateKey.Described described = OpenSshPrivateKey.describe(text);
        if (described == null || described.usable() || described.encrypted()) {
            return text;
        }
        Path directory = null;
        try {
            directory = Files.createTempDirectory("porelo-key-");
            Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------"));
            final Path copy = directory.resolve("key");
            Files.writeString(copy, text);
            Files.setPosixFilePermissions(copy, PosixFilePermissions.fromString("rw-------"));
            final var result =
                    runner.run(
                            Command.of(
                                    "ssh-keygen",
                                    "-p",
                                    "-m",
                                    "PEM",
                                    "-N",
                                    "",
                                    "-P",
                                    "",
                                    "-f",
                                    copy.toString()));
            if (!result.successful()) {
                throw new VaultException(
                        "this key is in OpenSSH's own format and converting it here failed: "
                                + result.standardError().strip());
            }
            notice.accept(new Read("", true));
            return Files.readString(copy);
        } catch (IOException ex) {
            throw new VaultException("cannot convert this key here: " + ex.getMessage());
        } finally {
            if (directory != null) {
                shred(directory);
            }
        }
    }

    /** Removes a temporary key directory, overwriting its contents first where possible. */
    public static void shred(final Path directory) {
        try (var entries = Files.list(directory)) {
            for (final Path file : entries.toList()) {
                try {
                    final long size = Files.size(file);
                    Files.write(file, new byte[(int) Math.min(size, 1 << 20)]);
                } catch (IOException ex) {
                    // Removal must still be attempted if overwriting fails.
                }
                Files.deleteIfExists(file);
            }
            Files.deleteIfExists(directory);
        } catch (IOException ex) {
            return;
        }
    }
}
