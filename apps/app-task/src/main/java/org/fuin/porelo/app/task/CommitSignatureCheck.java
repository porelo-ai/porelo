package org.fuin.porelo.app.task;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.fuin.porelo.app.task.TaskSignatureCheck.Cannot;
import org.fuin.porelo.app.task.TaskSignatureCheck.Impossible;
import org.fuin.porelo.core.process.BoundedPrograms;
import org.jspecify.annotations.Nullable;

/**
 * Judges a git commit's SSH signature against the allowed signers its caller sends, for the window
 * to judge a commit before it pushes it. The daemon reads no repository and no file of the
 * person's: it judges the commit object and the allowed-signers lines it is given. {@code
 * ssh-keygen -Y verify} judges the signature in namespace {@value #NAMESPACE}, as git itself asks
 * it. A check that cannot run is never an answer, nor a refusal.
 */
public final class CommitSignatureCheck {

    /** The one SSH namespace a commit is signed in. */
    public static final String NAMESPACE = "git";

    /** The most bytes of a commit object. */
    public static final int MOST_COMMIT_BYTES = 1024 * 1024;

    /** The most allowed-signers lines. */
    public static final int MOST_SIGNERS = 1000;

    /** The most characters of one allowed-signers line. */
    public static final int MOST_SIGNER_CHARS = 16 * 1024;

    /** How often a key listed under refused principals is looked up again. */
    static final int MOST_LOOKUPS = 8;

    /** How long ssh-keygen is given, for each call. */
    static final long KEYGEN_SECONDS = 30;

    private static final String ARMOR = "-----BEGIN SSH SIGNATURE-----";

    /** What ssh-keygen prints for a good signature: the principal and the key's fingerprint. */
    private static final Pattern GOOD =
            Pattern.compile(
                    "^Good \"" + NAMESPACE + "\" signature for (.+) with \\S+ key (SHA256:\\S+)$",
                    Pattern.MULTILINE);

    private CommitSignatureCheck() {}

    /**
     * Who signed.
     *
     * @param fingerprint The signing key's fingerprint, {@code SHA256:} and unpadded base64.
     * @param principal The principal of the allowed-signers line whose key signed.
     */
    public record Answer(String fingerprint, String principal) {}

    /** Why a commit's signature is refused, each with the word the interface gives it. */
    public enum Reason {
        UNSIGNED("unsigned"),
        NOT_A_SIGNATURE("notASignature"),
        BAD_SIGNATURE("badSignature"),
        SIGNER_NOT_ALLOWED("signerNotAllowed");

        private final String word;

        Reason(final String word) {
            this.word = word;
        }

        /**
         * Returns the interface's word.
         *
         * @return The word.
         */
        public String word() {
            return word;
        }
    }

    /** The commit was judged and refused; the message is one sentence for a person. */
    public static final class Refused extends Exception {

        private static final long serialVersionUID = 1L;

        private final Reason reason;

        Refused(final Reason reason, final String message) {
            super(message);
            this.reason = reason;
        }

        /**
         * Returns why.
         *
         * @return The reason.
         */
        public Reason reason() {
            return reason;
        }
    }

    /**
     * Tells whether the allowed signers are within the bounds the interface states, each one line.
     *
     * @param allowedSigners The lines.
     * @return Whether they may be judged against.
     */
    public static boolean acceptable(final List<String> allowedSigners) {
        if (allowedSigners.size() > MOST_SIGNERS) {
            return false;
        }
        for (final String line : allowedSigners) {
            if (line.length() > MOST_SIGNER_CHARS
                    || line.indexOf('\n') >= 0
                    || line.indexOf('\r') >= 0
                    || line.indexOf('\0') >= 0) {
                return false;
            }
        }
        return true;
    }

    /**
     * Judges a commit's signature with the ssh-keygen on the path.
     *
     * @param commit The raw commit object, as {@code git cat-file commit} prints it.
     * @param allowedSigners The allowed-signers lines, within {@link #acceptable}.
     * @return Who signed.
     * @throws Refused If the commit is unsigned, its signature is no SSH signature or does not
     *     verify, or its signer is on no line.
     * @throws Impossible If ssh-keygen cannot run or does not answer in time.
     */
    public static Answer check(final byte[] commit, final List<String> allowedSigners)
            throws Refused, Impossible {
        return check(commit, allowedSigners, "ssh-keygen");
    }

    static Answer check(final byte[] commit, final List<String> allowedSigners, final String keygen)
            throws Refused, Impossible {
        if (commit.length > MOST_COMMIT_BYTES || !acceptable(allowedSigners)) {
            throw new IllegalArgumentException("commit or allowed signers beyond the bounds");
        }
        final Signed signed = split(commit);
        if (signed == null) {
            throw new Refused(Reason.UNSIGNED, "The commit is not signed.");
        }
        if (!signed.signature().startsWith(ARMOR + "\n")) {
            throw new Refused(
                    Reason.NOT_A_SIGNATURE, "The commit's signature is not an SSH signature.");
        }
        return keygenVerifies(signed, allowedSigners, keygen);
    }

    /** A commit's signature and the bytes it was made over. */
    record Signed(String signature, byte[] payload) {}

    /**
     * Splits a commit object into its signature and the bytes the signature covers: the object
     * without its signature headers, {@code gpgsig} and {@code gpgsig-sha256} with their
     * continuation lines, as git verifies it.
     *
     * @return Them, or null when the header block holds no signature.
     * @throws Refused If it holds more than one.
     */
    static @Nullable Signed split(final byte[] commit) throws Refused {
        final String text = new String(commit, StandardCharsets.ISO_8859_1);
        final int end = text.indexOf("\n\n");
        final String headers = end < 0 ? text : text.substring(0, end + 1);
        final StringBuilder payload = new StringBuilder(text.length());
        // Split on line feeds alone and put each back as it was: a carriage return stays a byte of
        // its line, so a changed line end changes the payload as it changes what git verifies.
        final String[] lines = headers.split("\n", -1);
        final int count = lines[lines.length - 1].isEmpty() ? lines.length - 1 : lines.length;
        String signature = null;
        for (int i = 0; i < count; i++) {
            final String line = lines[i];
            final String name =
                    line.startsWith("gpgsig ")
                            ? "gpgsig"
                            : line.startsWith("gpgsig-sha256 ") ? "gpgsig-sha256" : null;
            if (name == null) {
                payload.append(line);
                if (i < lines.length - 1) {
                    payload.append('\n');
                }
                continue;
            }
            if (signature != null) {
                // Git verifies one signature; which of two it would take is not this check's guess.
                throw new Refused(
                        Reason.NOT_A_SIGNATURE, "The commit carries more than one signature.");
            }
            final StringBuilder value =
                    new StringBuilder(line.substring(name.length() + 1)).append('\n');
            while (i + 1 < count && lines[i + 1].startsWith(" ")) {
                value.append(lines[++i].substring(1)).append('\n');
            }
            signature = value.toString();
        }
        if (end >= 0) {
            payload.append(text, end + 1, text.length());
        }
        if (signature == null) {
            return null;
        }
        return new Signed(signature, payload.toString().getBytes(StandardCharsets.ISO_8859_1));
    }

    /**
     * Asks ssh-keygen whether the signature holds over the payload, then which allowed principal
     * the signature's key belongs to, then whether that principal may sign commits.
     */
    private static Answer keygenVerifies(
            final Signed signed, final List<String> allowedSigners, final String keygen)
            throws Refused, Impossible {
        Path dir = null;
        try {
            dir =
                    Files.createTempDirectory(
                            "porelo-commit-verify-",
                            PosixFilePermissions.asFileAttribute(
                                    PosixFilePermissions.fromString("rwx------")));
            final Path payload = Files.write(dir.resolve("commit"), signed.payload());
            final Path signature =
                    Files.writeString(
                            dir.resolve("commit.sig"),
                            signed.signature(),
                            StandardCharsets.US_ASCII);
            final Path signers =
                    Files.writeString(
                            dir.resolve("allowed_signers"),
                            String.join("\n", allowedSigners) + "\n",
                            StandardCharsets.UTF_8);
            // First whether the signature holds over the commit at all, whoever made it.
            final Run checked =
                    run(
                            dir,
                            payload,
                            keygen,
                            "-Y",
                            "check-novalidate",
                            "-n",
                            NAMESPACE,
                            "-s",
                            signature.toString());
            if (checked.exit() != 0) {
                refusedOrImpossible(checked);
                if (checked.said().contains("invalid format")) {
                    throw new Refused(
                            Reason.NOT_A_SIGNATURE,
                            "The commit's signature cannot be read as an SSH signature.");
                }
                if (!checked.said().contains("incorrect signature")
                        && !checked.said().contains("namespace does not match")) {
                    throw unexpected(checked);
                }
                throw new Refused(
                        Reason.BAD_SIGNATURE,
                        "The commit's signature does not hold over its content as a git signature.");
            }
            // find-principals names only the first line holding the key and does not hold its
            // namespaces or validity; verify does. A principal verify refuses is left out and
            // the key looked up again, a bounded number of times.
            List<String> remaining = allowedSigners;
            for (int round = 0; round < MOST_LOOKUPS; round++) {
                final Path listed =
                        Files.writeString(
                                dir.resolve("listed-" + round),
                                String.join("\n", remaining) + "\n",
                                StandardCharsets.UTF_8);
                final Run found =
                        run(
                                dir,
                                null,
                                keygen,
                                "-Y",
                                "find-principals",
                                "-f",
                                listed.toString(),
                                "-n",
                                NAMESPACE,
                                "-s",
                                signature.toString());
                final String field = found.said().strip().lines().findFirst().orElse("");
                if (found.exit() != 0) {
                    refusedOrImpossible(found);
                }
                if (found.exit() != 0 || field.isEmpty()) {
                    throw notAllowed();
                }
                for (final String principal : field.split(",")) {
                    final Run verified =
                            run(
                                    dir,
                                    payload,
                                    keygen,
                                    "-Y",
                                    "verify",
                                    "-f",
                                    signers.toString(),
                                    "-I",
                                    principal,
                                    "-n",
                                    NAMESPACE,
                                    "-s",
                                    signature.toString());
                    if (verified.exit() != 0) {
                        refusedOrImpossible(verified);
                        continue;
                    }
                    {
                        final Matcher good = GOOD.matcher(verified.said());
                        if (!good.find() || !good.group(1).equals(principal)) {
                            throw new Impossible(
                                    Cannot.VERIFIER_FAILED,
                                    "ssh-keygen verified the commit but did not say by which key");
                        }
                        return new Answer(good.group(2), principal);
                    }
                }
                final List<String> rest =
                        remaining.stream()
                                .filter(line -> !principalsOf(line).equals(field))
                                .toList();
                if (rest.size() == remaining.size()) {
                    throw notAllowed();
                }
                remaining = rest;
            }
            throw notAllowed();
        } catch (final IOException ex) {
            throw new Impossible(
                    Cannot.VERIFIER_FAILED, "ssh-keygen cannot be run: " + ex.getMessage());
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new Impossible(Cannot.VERIFIER_FAILED, "interrupted while ssh-keygen verified");
        } finally {
            delete(dir);
        }
    }

    /** ssh-keygen judges and refuses with 255 alone; any other failure is no judgment. */
    private static void refusedOrImpossible(final Run run) throws Impossible {
        if (run.exit() != 255) {
            throw unexpected(run);
        }
    }

    private static Impossible unexpected(final Run run) {
        return new Impossible(
                Cannot.VERIFIER_FAILED,
                "ssh-keygen failed with "
                        + run.exit()
                        + ": "
                        + run.said()
                                .strip()
                                .lines()
                                .findFirst()
                                .orElse("")
                                .replaceAll("[\\p{Cc}\\p{Cf}]", "?"));
    }

    private static Refused notAllowed() {
        return new Refused(
                Reason.SIGNER_NOT_ALLOWED,
                "The commit was signed by a key no allowed signer holds for git.");
    }

    /** One ssh-keygen call's exit code and what it printed, both streams together. */
    private record Run(int exit, String said) {}

    private static Run run(final Path dir, final @Nullable Path input, final String... command)
            throws IOException, InterruptedException, Impossible {
        final Path said = Files.createTempFile(dir, "said-", "");
        final ProcessBuilder builder =
                new ProcessBuilder(BoundedPrograms.held(List.of(command)))
                        .redirectErrorStream(true)
                        .redirectOutput(said.toFile());
        builder.redirectInput(
                input == null
                        ? ProcessBuilder.Redirect.from(new java.io.File("/dev/null"))
                        : ProcessBuilder.Redirect.from(input.toFile()));
        final Process keygen = builder.start();
        // Waited for first: a read of its output would block past the bound.
        if (!keygen.waitFor(KEYGEN_SECONDS, TimeUnit.SECONDS)) {
            keygen.destroyForcibly().waitFor(KEYGEN_SECONDS, TimeUnit.SECONDS);
            throw new Impossible(
                    Cannot.VERIFIER_FAILED,
                    "ssh-keygen did not answer in " + KEYGEN_SECONDS + " s");
        }
        // 255 is its own refusal; a signal ends it with 128 and the signal's number.
        if (keygen.exitValue() > 128 && keygen.exitValue() < 255) {
            throw new Impossible(
                    Cannot.VERIFIER_FAILED,
                    "ssh-keygen was ended by signal " + (keygen.exitValue() - 128));
        }
        final byte[] bytes;
        try (java.io.InputStream in = Files.newInputStream(said)) {
            bytes = in.readNBytes(16 * 1024);
        }
        return new Run(keygen.exitValue(), new String(bytes, StandardCharsets.UTF_8));
    }

    /** A line's principals field, its first, without the quotes around it. */
    private static String principalsOf(final String line) {
        final String stripped = line.strip();
        if (stripped.startsWith("\"")) {
            final int end = stripped.indexOf('"', 1);
            return end < 0 ? stripped : stripped.substring(1, end);
        }
        final String[] fields = stripped.split("\\s+", 2);
        return fields[0];
    }

    private static void delete(final @Nullable Path dir) {
        if (dir == null) {
            return;
        }
        try (var each = Files.list(dir)) {
            for (final Path file : each.toList()) {
                Files.deleteIfExists(file);
            }
            Files.deleteIfExists(dir);
        } catch (final IOException ex) {
            // Temporary files of public bytes alone: the commit and its signers were handed in.
        }
    }
}
