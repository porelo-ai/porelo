package org.fuin.porelo.gate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.project.AddressCredential;
import org.jspecify.annotations.Nullable;

/**
 * How far a project's mirror has fallen behind the upstream it was cloned from.
 *
 * <p><strong>This reaches the network, so nothing reads it on the way to answering a
 * question.</strong> It is measured on a schedule and the answer is reported with the time it was
 * taken, because a number somebody has to wait for is worse than a number with an age on it: an
 * interface can render "3 behind, as of 20 minutes ago" and cannot render a stall nobody on screen
 * can explain.
 *
 * <p><strong>It moves no ref.</strong> Measured rather than assumed: {@code git clone --bare} sets
 * a remote URL and no fetch refspec, so {@code git fetch origin} in the mirror writes only {@code
 * FETCH_HEAD} and leaves {@code refs/heads/*} exactly where they were. The gate's own view of what
 * has been reviewed therefore cannot be disturbed by measuring. It does add objects to the mirror,
 * which is what makes counting possible at all.
 */
public final class UpstreamDistance {

    /** Why the number is what it is - or why there is none. */
    public enum Reason {

        /** The number was measured, and {@code measured} says when. */
        MEASURED,

        /** Nothing has looked yet. Not the same as being up to date. */
        NEVER_CHECKED,

        /** The mirror was created empty, so there is nothing to be behind. */
        NO_UPSTREAM,

        /**
         * The project reaches nothing by class, so asking would break the promise the class makes.
         */
        OFFLINE,

        /** Looking failed. {@code detail} says what git said. */
        FAILED
    }

    /**
     * How far behind a project is, and how much that answer is worth.
     *
     * @param behind Commits the upstream has that the mirror does not. Meaningless unless the
     *     reason is {@link Reason#MEASURED}, and zero there means up to date.
     * @param measured When it was measured, or {@code null} when it never was.
     * @param reason Why the number is what it is.
     * @param detail What went wrong, for {@link Reason#FAILED}. Never shown as a number.
     * @param alreadyUpstream Incoming refs whose commit the upstream already has, by short name.
     *     Somebody pushed that work by hand, so it is not waiting for anything - and the gate would
     *     otherwise list it as waiting for ever, because only {@code approve} deletes the ref and a
     *     hand push does not.
     * @param central How the upstream stands against the central forge as a host last said, or
     *     {@code null} where nothing asked: off a host, or before its first answer.
     */
    public record Distance(
            int behind,
            @Nullable Instant measured,
            Reason reason,
            @Nullable String detail,
            List<String> alreadyUpstream,
            @Nullable Central central) {

        /**
         * Constructor for a measurement that did not measure how far ahead.
         *
         * @param behind Commits the upstream has that the mirror does not.
         * @param measured When, or {@code null}.
         * @param reason Why the number is what it is.
         * @param detail What went wrong, or {@code null}.
         * @param alreadyUpstream Incoming refs the upstream already has.
         */
        public Distance(
                int behind,
                @Nullable Instant measured,
                Reason reason,
                @Nullable String detail,
                List<String> alreadyUpstream) {
            this(behind, measured, reason, detail, alreadyUpstream, null);
        }

        /**
         * Returns how far ahead of central the upstream was last said to be.
         *
         * @return The commits, or {@code null} where no answer gave a number.
         */
        public @Nullable Integer ahead() {
            return central == null ? null : central.ahead();
        }

        /**
         * Returns this distance with another answer from central.
         *
         * @param answer What central's answer is now, or {@code null}.
         * @return A copy.
         */
        public Distance withCentral(@Nullable Central answer) {
            return new Distance(behind, measured, reason, detail, alreadyUpstream, answer);
        }

        /**
         * Constructor for a measurement that looked at no refs.
         *
         * @param behind Commits the upstream has that the mirror does not.
         * @param measured When, or {@code null}.
         * @param reason Why the number is what it is.
         * @param detail What went wrong, or {@code null}.
         */
        public Distance(
                int behind, @Nullable Instant measured, Reason reason, @Nullable String detail) {
            this(behind, measured, reason, detail, List.of());
        }

        /** Defensive copy. */
        public Distance {
            alreadyUpstream = List.copyOf(alreadyUpstream);
        }

        /**
         * Returns the answer for a project nothing has looked at.
         *
         * @return A distance with no number and no time.
         */
        public static Distance neverChecked() {
            return new Distance(0, null, Reason.NEVER_CHECKED, null);
        }
    }

    /**
     * How a host's forge copy stands against the central forge, as the host said.
     *
     * @param state {@code up-to-date}, {@code ahead}, {@code moved-on}, {@code cannot-say} or
     *     {@code no-central}.
     * @param ahead Commits the copy has that central lacks, or {@code null} where no answer gave
     *     one; never 0 for "not known", since 0 says nothing waits to reach central.
     * @param aheadMeasured When {@code ahead} was answered, or {@code null} with it.
     * @param why Why it cannot say, or {@code null}.
     */
    public record Central(
            String state,
            @Nullable Integer ahead,
            @Nullable Instant aheadMeasured,
            @Nullable String why) {}

    private UpstreamDistance() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Measures one project's mirror against its upstream.
     *
     * @param runner Runs git.
     * @param mirror The project's bare mirror.
     * @param mode What the project's security class allows.
     * @return The distance, always an answer and never an exception: this runs on a timer, and a
     *     project that cannot be reached must not stop the others being measured.
     */
    public static Distance measure(CommandRunner runner, Path mirror, GateMode mode) {
        return measure(
                runner,
                mirror,
                mode,
                GitCredentials.NONE,
                org.fuin.porelo.wire.LimitFactors.DEFAULT);
    }

    /**
     * Measures one project's mirror against its upstream, reaching it with what the credentials
     * lend.
     *
     * <p>The same lease the gate's own refresh takes: a private upstream over ssh answers only to
     * its deploy key, and measured without it every answer was "Permission denied".
     *
     * @param runner Runs git.
     * @param mirror The project's bare mirror.
     * @param mode What the project's security class allows.
     * @param credentials What reaches the upstream.
     * @param limits The account's factors: what waits is compared under the gate's limit.
     * @return The distance, always an answer and never an exception.
     */
    public static Distance measure(
            CommandRunner runner,
            Path mirror,
            GateMode mode,
            GitCredentials credentials,
            org.fuin.porelo.wire.LimitFactors limits) {
        try {
            return measure(runner, () -> HeldGit.of(runner, limits), mirror, mode, credentials);
        } catch (CommandException ex) {
            // One that met its bound of memory is this project's alone.
            return new Distance(0, null, Reason.FAILED, ex.getMessage());
        }
    }

    /** Measures with the git that reads what waits, for a test that holds it to less. */
    static Distance measure(
            CommandRunner runner,
            java.util.function.Supplier<CommandRunner> held,
            Path mirror,
            GateMode mode,
            GitCredentials credentials) {

        if (!mode.canForward()) {
            // An offline project's whole promise is that nothing leaves. Contacting the upstream to
            // see how far behind it is would break that promise to answer a question nobody can act
            // on: an offline project is never going to catch up.
            return new Distance(0, null, Reason.OFFLINE, null);
        }
        if (!Files.isDirectory(mirror.resolve("objects"))) {
            return Distance.neverChecked();
        }
        final String origin = remoteUrl(runner, mirror);
        if (origin == null) {
            // Created by 'git init --bare' rather than cloned. There is no upstream, so "behind"
            // has no meaning - as opposed to having a meaning nobody has measured yet.
            return new Distance(0, null, Reason.NO_UPSTREAM, null);
        }

        if (AddressCredential.of(origin) == AddressCredential.UNCLEAR) {
            // A mirror from before such an address was refused: git would repeat it as it fails.
            return new Distance(
                    0,
                    null,
                    Reason.FAILED,
                    "the upstream's address may hold a password that cannot be told apart from the"
                            + " rest of it; give the repository an address without one");
        }

        final CommandResult fetched;
        try (GitCredentials.Lease lease = credentials.forUrl(origin)) {
            final List<String> command = new java.util.ArrayList<>(List.of("git"));
            command.addAll(lease.arguments());
            command.addAll(List.of("--git-dir", mirror.toString(), "fetch", "--quiet", "origin"));
            fetched = runner.run(Command.of(command).withEnvironment(lease.environment()));
        } catch (RuntimeException ex) {
            return new Distance(0, null, Reason.FAILED, String.valueOf(ex.getMessage()));
        }
        if (!fetched.successful()) {
            return new Distance(0, null, Reason.FAILED, firstLine(fetched));
        }
        // HEAD rather than a branch name: the mirror's own default is whatever it was cloned with,
        // and naming 'main' would answer 0 for every repository that calls it something else.
        final CommandResult counted =
                git(runner, mirror, "rev-list", "--count", "HEAD..FETCH_HEAD");
        if (!counted.successful()) {
            return new Distance(0, null, Reason.FAILED, firstLine(counted));
        }
        try {
            return new Distance(
                    Integer.parseInt(counted.standardOutput().strip()),
                    Instant.now(),
                    Reason.MEASURED,
                    null,
                    alreadyUpstream(held.get(), mirror));
        } catch (GateException ex) {
            return new Distance(0, null, Reason.FAILED, ex.getMessage());
        } catch (NumberFormatException ex) {
            return new Distance(
                    0,
                    null,
                    Reason.FAILED,
                    "git answered '" + counted.standardOutput().strip() + "'");
        }
    }

    /**
     * Returns the incoming refs the upstream already has.
     *
     * <p><strong>Why this is worth a second question during a fetch we are doing anyway.</strong>
     * {@code approve} pushes and then deletes the ref; a push made by hand does the first and not
     * the second. So the ref stays and the gate lists it as waiting for review permanently - a
     * queue that always has something in it is a queue nobody reads, and then the entry that really
     * is waiting does not stand out. Worse, {@code reject} afterwards records it as discarded while
     * the code is upstream.
     *
     * <p><strong>What it can and cannot see.</strong> {@code FETCH_HEAD} is the upstream's default
     * branch, so this answers "the upstream's main line already has this". Work pushed by hand to
     * some other branch is not found, and reads as still waiting - which is the safe direction to
     * be wrong in: it leaves the entry in the queue rather than clearing something that is not
     * really there.
     *
     * @param held Runs git under the limit of a review.
     * @param mirror The bare mirror, with FETCH_HEAD from the fetch just made.
     * @return Short ref names, without the incoming namespace.
     */
    private static List<String> alreadyUpstream(CommandRunner held, Path mirror) {
        final CommandResult listed =
                git(held, mirror, "for-each-ref", "--format=%(refname)", GitGate.INCOMING);
        if (!listed.successful()) {
            return List.of();
        }
        final List<String> found = new java.util.ArrayList<>();
        listed.standardOutput()
                .lines()
                .map(String::strip)
                .filter(line -> line.startsWith(GitGate.INCOMING))
                .forEach(
                        ref -> {
                            if (merged(held, mirror, ref)) {
                                found.add(ref.substring(GitGate.INCOMING.length()));
                            }
                        });
        return List.copyOf(found);
    }

    /**
     * Whether the upstream has a ref; work past the limit is not known to be there, so it waits.
     */
    private static boolean merged(CommandRunner held, Path mirror, String ref) {
        try {
            return git(held, mirror, "merge-base", "--is-ancestor", ref, "FETCH_HEAD").successful();
        } catch (BoundedGit.Exceeded ex) {
            return false;
        }
    }

    @Nullable
    private static String remoteUrl(CommandRunner runner, Path mirror) {
        final CommandResult result = git(runner, mirror, "config", "--get", "remote.origin.url");
        if (!result.successful()) {
            return null;
        }
        final String url = result.standardOutput().strip();
        return url.isEmpty() ? null : url;
    }

    private static CommandResult git(CommandRunner runner, Path mirror, String... arguments) {
        final List<String> command =
                new java.util.ArrayList<>(List.of("git", "--git-dir", mirror.toString()));
        command.addAll(List.of(arguments));
        return runner.run(Command.of(command));
    }

    private static String firstLine(CommandResult result) {
        final String said = (result.standardOutput() + " " + result.standardError()).strip();
        return said.lines().findFirst().orElse("git failed and said nothing").strip();
    }
}
