package org.fuin.porelo.gate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.core.process.BoundedPrograms;
import org.jspecify.annotations.Nullable;

/**
 * Judges the commits a task's push brings by its certificate, at the time they arrive.
 *
 * <p>Every commit the push makes new to the mirror - not on one of its branches or tags, and not
 * below what the ref held before - must carry a signature that {@code ssh-keygen -Y verify} accepts
 * for the task's principal against the signers file, whose lines are the project's {@code
 * cert-authority} certifiers. It is verified at the time of arrival, never at the date the commit
 * carries, which its signer sets: a commit arriving after its certificate expired is refused
 * however it is dated.
 */
public final class SignedArrivals {

    /** Git's name for "no commit", as the old side of a ref that did not exist. */
    public static final String ZERO = "0000000000000000000000000000000000000000";

    private static final DateTimeFormatter VERIFY_TIME =
            DateTimeFormatter.ofPattern("yyyyMMddHHmmss").withZone(ZoneOffset.UTC);

    private final Path mirror;

    private final String principal;

    private final Path allowedSigners;

    private final GitHttpServer.GitProcess git;

    private final Clock clock;

    private final String keygen;

    /** How long {@code ssh-keygen} may take to check one signature. */
    static final java.time.Duration CHECK = java.time.Duration.ofSeconds(60);

    private java.time.Duration check = CHECK;

    private int window = ArrivalWalk.WINDOW;

    /** The mirror's own branches and tags, whose commits no push brings. */
    private static final List<String> HELD = List.of("refs/heads/", "refs/tags/");

    /** Full commit ids the gate accepted before, left out with their history. */
    private List<String> accepted = List.of();

    /**
     * Returns these arrivals walking a push in windows of the given size; a test's are small.
     *
     * @param size How many commits one window holds.
     * @return These arrivals.
     */
    SignedArrivals walkingBy(final int size) {
        this.window = size;
        return this;
    }

    /**
     * Returns these arrivals leaving out the given commits and their history as well: the base the
     * task was started on and the landed work it was started to read, each accepted before. Every
     * other commit must be the task's own.
     *
     * @param commits Each commit's full id, never a ref: one that moves between the check of what
     *     it holds and the walk would leave out work nobody accepted.
     * @return These arrivals.
     * @throws IllegalArgumentException When one is no full commit id.
     */
    public SignedArrivals leavingOut(final List<String> commits) {
        for (final String commit : commits) {
            if (!GitGate.COMMIT_ID.matcher(commit).matches()) {
                throw new IllegalArgumentException("'" + commit + "' is no full commit id");
            }
        }
        this.accepted = List.copyOf(commits);
        return this;
    }

    /**
     * Returns these arrivals with their own time limit under the account's factors.
     *
     * @param limits The factors.
     * @return These arrivals.
     */
    public SignedArrivals limitedBy(final org.fuin.porelo.wire.LimitFactors limits) {
        this.check = check(limits);
        return this;
    }

    /**
     * Returns how long {@code ssh-keygen} may take to check one signature.
     *
     * @param limits The factors.
     * @return {@link #CHECK} under {@code machines}.
     */
    static java.time.Duration check(final org.fuin.porelo.wire.LimitFactors limits) {
        return limits.machines(CHECK);
    }

    /**
     * Constructor.
     *
     * @param mirror The bare mirror the push went to.
     * @param principal The task's principal, {@code task:<project>:<task>}.
     * @param allowedSigners The signers file, in {@code ssh-keygen}'s allowed signers format.
     * @param git Runs git.
     * @param clock Says when a push arrives.
     */
    public SignedArrivals(
            Path mirror,
            String principal,
            Path allowedSigners,
            GitHttpServer.GitProcess git,
            Clock clock) {
        this(mirror, principal, allowedSigners, git, clock, "ssh-keygen");
    }

    /** Constructor naming the program that verifies; a test has an older one stand in. */
    SignedArrivals(
            Path mirror,
            String principal,
            Path allowedSigners,
            GitHttpServer.GitProcess git,
            Clock clock,
            String keygen) {
        this.keygen = keygen;
        this.mirror = mirror;
        this.principal = principal;
        this.allowedSigners = allowedSigners;
        this.git = git;
        this.clock = clock;
    }

    /**
     * Judges what a push brought.
     *
     * @param old What the ref pointed at before, or {@link #ZERO}.
     * @param commit What it points at now.
     * @return {@code null} when every new commit is accepted, else why the first is not.
     * @throws IOException If git cannot be asked.
     */
    public @Nullable String judge(String old, String commit) throws IOException {
        final String arrived = VERIFY_TIME.format(clock.instant());
        final ArrivalWalk walk = ArrivalWalk.excluding(git, mirror, window, HELD, accepted);
        long skip = 0;
        while (true) {
            final List<String> commits =
                    new String(
                                    walk.window(
                                            List.of("rev-list"),
                                            ZERO.equals(old) ? null : old,
                                            commit,
                                            skip),
                                    StandardCharsets.US_ASCII)
                            .lines()
                            .filter(line -> !line.isBlank())
                            .toList();
            for (final String each : commits) {
                final String refused = judgeOne(each, arrived);
                if (refused != null) {
                    return refused;
                }
            }
            if (commits.size() < walk.size()) {
                return null;
            }
            skip += commits.size();
        }
    }

    private @Nullable String judgeOne(String commit, String arrived) throws IOException {
        final byte[] raw =
                git.run(
                        List.of("--git-dir", mirror.toString(), "cat-file", "commit", commit),
                        new byte[0]);
        final Signed signed = Signed.of(raw);
        if (signed == null) {
            return "commit " + commit + " is not signed; a task's commits are signed by its key";
        }
        final Path dir = Files.createTempDirectory(spool(), "arrival-");
        try {
            final Path signature = dir.resolve("commit.sig");
            final Path payload = dir.resolve("commit");
            Files.write(signature, signed.signature());
            Files.write(payload, signed.payload());
            final ProcessBuilder verifying =
                    new ProcessBuilder(
                                    BoundedPrograms.held(
                                            List.of(
                                                    keygen,
                                                    "-Y",
                                                    "verify",
                                                    "-n",
                                                    "git",
                                                    "-I",
                                                    principal,
                                                    "-f",
                                                    allowedSigners.toString(),
                                                    "-s",
                                                    signature.toString(),
                                                    "-Overify-time=" + arrived)))
                            .redirectInput(payload.toFile())
                            .redirectErrorStream(true);
            // The arrival in UTC by the environment: a time ending in Z fails before OpenSSH 9.1.
            verifying.environment().put("TZ", "UTC");
            final Process process = verifying.start();
            final String said =
                    new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            try {
                if (!process.waitFor(check.toMillis(), TimeUnit.MILLISECONDS)) {
                    process.destroyForcibly();
                    return "commit " + commit + " could not be judged in time";
                }
            } catch (InterruptedException ex) {
                process.destroyForcibly();
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted while judging " + commit, ex);
            }
            if (process.exitValue() == 0) {
                return null;
            }
            return "commit "
                    + commit
                    + " is not signed for "
                    + principal
                    + " by a certified key at its arrival "
                    + arrived
                    + "Z: "
                    + signedAnew(reason(said));
        } finally {
            try (var files = Files.list(dir)) {
                for (final Path file : files.toList()) {
                    Files.deleteIfExists(file);
                }
            }
            Files.deleteIfExists(dir);
        }
    }

    /**
     * Adds to the cause that the certificate ended what lets the work through: a commit keeps the
     * certificate it was signed with, so certifying the task anew is not enough.
     */
    private static String signedAnew(final String cause) {
        return cause.equals("expired")
                ? cause
                        + ". Once the task is certified anew, sign the commit again with 'git commit"
                        + " --amend --no-edit', or several with 'git rebase --force-rebase"
                        + " <the commit before them>', and push again"
                : cause;
    }

    /** ssh-keygen's own words, the line that names the cause, printable. */
    private static String reason(String said) {
        final String line =
                said.lines()
                        .filter(
                                each ->
                                        each.contains("Certificate invalid")
                                                || each.contains("not authorized"))
                        .findFirst()
                        .orElse(
                                said.lines()
                                        .filter(each -> !each.isBlank())
                                        .findFirst()
                                        .orElse(""));
        final int colon = line.indexOf("Certificate invalid: ");
        final String cause =
                colon >= 0 ? line.substring(colon + "Certificate invalid: ".length()) : line;
        return cause.replaceAll("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]", "?").strip();
    }

    private Path spool() {
        final Path parent = mirror.toAbsolutePath().getParent();
        return parent == null ? mirror : parent;
    }

    /**
     * A commit split into what was signed and its signature, as git splits it.
     *
     * @param payload The commit without any header whose name starts with {@code gpgsig}.
     * @param signature The armored signature.
     */
    public record Signed(byte[] payload, byte[] signature) {

        /**
         * Splits a raw commit.
         *
         * @param raw The commit, as {@code git cat-file commit} answers it.
         * @return The parts, or {@code null} when it carries no signature of its own.
         */
        public static @Nullable Signed of(byte[] raw) {
            return of(raw, "gpgsig");
        }

        /**
         * Splits a raw commit by the signature header its repository's object format names.
         *
         * @param raw The commit, as {@code git cat-file commit} answers it.
         * @param header {@code gpgsig} in a SHA-1 repository, {@code gpgsig-sha256} in a SHA-256
         *     one.
         * @return The parts, or {@code null} when it carries no signature of its own.
         */
        public static @Nullable Signed of(byte[] raw, String header) {
            final String text = new String(raw, StandardCharsets.UTF_8);
            final int end = text.indexOf("\n\n");
            final String headers = end < 0 ? text : text.substring(0, end + 1);
            final String rest = end < 0 ? "" : text.substring(end + 1);
            final StringBuilder payload = new StringBuilder();
            final StringBuilder signature = new StringBuilder();
            boolean inSignature = false;
            boolean leftOut = false;
            boolean found = false;
            for (final String line : headers.split("\n", -1)) {
                if (line.isEmpty()) {
                    continue;
                }
                if (line.startsWith(" ") && leftOut) {
                    if (inSignature) {
                        signature.append(line.substring(1)).append('\n');
                    }
                    continue;
                }
                inSignature = false;
                // Git leaves out every header whose name starts with gpgsig, whatever follows;
                // a mergetag's signature is the tag's, inside its own header.
                leftOut = line.startsWith("gpgsig");
                if (line.startsWith(header + " ") && !found) {
                    found = true;
                    inSignature = true;
                    signature.append(line.substring(header.length() + 1)).append('\n');
                }
                if (!leftOut) {
                    payload.append(line).append('\n');
                }
            }
            if (!found) {
                return null;
            }
            payload.append(rest);
            return new Signed(
                    payload.toString().getBytes(StandardCharsets.UTF_8),
                    signature.toString().getBytes(StandardCharsets.UTF_8));
        }
    }
}
