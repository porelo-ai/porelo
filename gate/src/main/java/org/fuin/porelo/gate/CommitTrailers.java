package org.fuin.porelo.gate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Judges a task's push by the trailers the task was started with: every commit it brings carries,
 * for each trailer key, a line {@code <key>: <value>} with one of the values given for that key. A
 * trailer is what the project file declares for a task's commits, so no work reaches review that
 * lacks what the project asks of it.
 *
 * <p>The commits judged are those the pushed commit reaches that no branch, tag or landed read of
 * another task holds, as {@link SignedArrivals} walks them: what central's main or another task's
 * landed work brought in was judged where it came from. The trailers are git's own reading of the
 * message, with the separator set on the command line, which no configuration of the account
 * overrides.
 */
public final class CommitTrailers {

    /** The most characters of a trailer's value. */
    public static final int MOST = 200;

    /** The most characters of a trailer's key. */
    public static final int MOST_KEY = 64;

    private static final java.util.regex.Pattern KEY =
            java.util.regex.Pattern.compile("[A-Za-z0-9][A-Za-z0-9-]{0,63}");

    private final Path mirror;

    /** The accepted lines by key, in the order the keys were first given. */
    private final java.util.Map<String, List<String>> accepted = new java.util.LinkedHashMap<>();

    private final GitHttpServer.GitProcess git;

    private int window = ArrivalWalk.WINDOW;

    /**
     * Constructor.
     *
     * @param mirror The bare mirror the push went to.
     * @param trailers The trailers, each {@code <key>: <value>}; one {@link #refusal(String)}
     *     takes. Several of one key accept any one of their values.
     * @param git Runs git.
     */
    public CommitTrailers(Path mirror, List<String> trailers, GitHttpServer.GitProcess git) {
        for (final String trailer : trailers) {
            final String refused = refusal(trailer);
            if (refused != null) {
                throw new IllegalArgumentException(refused);
            }
            accepted.computeIfAbsent(keyOf(trailer), key -> new java.util.ArrayList<>())
                    .add(trailer);
        }
        this.mirror = mirror;
        this.git = git;
    }

    private static String keyOf(final String trailer) {
        return trailer.substring(0, trailer.indexOf(':'));
    }

    /**
     * Returns this judge walking a push in windows of the given size; a test's are small.
     *
     * @param size How many commits one window holds.
     * @return This judge.
     */
    CommitTrailers walkingBy(final int size) {
        this.window = size;
        return this;
    }

    /** Whether a branch, a tag or another task's landed read already holds the commit. */
    private boolean heldElsewhere(final String commit) throws IOException {
        return !new String(
                        git.run(
                                List.of(
                                        "--git-dir",
                                        mirror.toString(),
                                        "for-each-ref",
                                        "--count=1",
                                        "--format=%(refname)",
                                        "--contains",
                                        commit,
                                        "refs/heads/",
                                        "refs/tags/",
                                        GitGate.LANDED),
                                new byte[0]),
                        StandardCharsets.UTF_8)
                .isBlank();
    }

    /**
     * Says why text cannot be a trailer, or {@code null}: {@code <key>: <value>}, the key 1 to
     * {@value #MOST_KEY} letters, digits and hyphens not led by a hyphen, the value 1 to {@value
     * #MOST} characters of printable ASCII, a space inside it allowed, not led or ended by one.
     * Such a line stands as it is in a commit's trailer and a process's option.
     *
     * @param trailer The trailer.
     * @return The refusal, or {@code null}.
     */
    public static @Nullable String refusal(final String trailer) {
        final int colon = trailer.indexOf(':');
        if (colon < 0 || !KEY.matcher(trailer.substring(0, colon)).matches()) {
            return "a trailer is '<key>: <value>', the key of 1 to "
                    + MOST_KEY
                    + " letters, digits and hyphens, not starting with a hyphen, such as"
                    + " 'Customer: acme-1'";
        }
        if (!trailer.startsWith(": ", colon)) {
            return "a trailer has a space after its colon, such as 'Customer: acme-1'";
        }
        final String value = trailer.substring(colon + 2);
        if (value.isEmpty() || value.length() > MOST) {
            return "a trailer's value has 1 to " + MOST + " characters, not " + value.length();
        }
        if (value.chars().anyMatch(c -> c < ' ' || c > '~' || c == '`')
                || value.startsWith(" ")
                || value.endsWith(" ")) {
            return "a trailer's value is printable ASCII without a backtick, and neither starts nor"
                    + " ends with a space";
        }
        return null;
    }

    /**
     * Judges one update of the task's ref.
     *
     * @param old What the ref pointed at before, or git's zero name; not used, since every commit
     *     of the task's own is judged again.
     * @param commit What it points at now.
     * @return {@code null} when every commit carries the line, else why not, for the agent.
     * @throws IOException If it cannot be judged.
     */
    public @Nullable String judge(String old, String commit) throws IOException {
        final String type =
                new String(
                                git.run(
                                        List.of(
                                                "--git-dir",
                                                mirror.toString(),
                                                "cat-file",
                                                "-t",
                                                commit),
                                        new byte[0]),
                                StandardCharsets.US_ASCII)
                        .strip();
        if (!"commit".equals(type)) {
            return "the push brings a "
                    + (type.isEmpty() ? "missing object" : type)
                    + ", not a commit";
        }
        final ArrivalWalk walk =
                ArrivalWalk.excluding(
                        git, mirror, window, List.of("refs/heads/", "refs/tags/", GitGate.LANDED));
        long skip = 0;
        while (true) {
            final List<String> records =
                    java.util.Arrays.stream(
                                    new String(
                                                    walk.window(
                                                            List.of(
                                                                    "-c",
                                                                    "trailer.separators=:",
                                                                    "log",
                                                                    "-z",
                                                                    "--no-show-signature",
                                                                    "--format=%H%n%(trailers:only)"),
                                                            null,
                                                            commit,
                                                            skip),
                                                    StandardCharsets.UTF_8)
                                            .split("\0"))
                            .filter(each -> !each.isBlank())
                            .toList();
            if (skip == 0 && records.isEmpty() && !heldElsewhere(commit)) {
                // git's exit code does not reach here: an empty walk is believed only when the
                // commit is already on a branch, a tag or a landed read, else a walk that failed
                // would pass.
                return "commit " + commit + " could not be judged; push again";
            }
            final String refused = refused(records);
            if (refused != null) {
                return refused;
            }
            if (records.size() < walk.size()) {
                return null;
            }
            skip += records.size();
        }
    }

    private @Nullable String refused(final List<String> records) {
        for (final String record : records) {
            // On '\n' alone, as git splits a message: a '\r' is the agent's, inside a line.
            final List<String> lines =
                    java.util.Arrays.stream(record.split("\n"))
                            .filter(each -> !each.isEmpty())
                            .toList();
            if (lines.isEmpty()) {
                continue;
            }
            for (final List<String> wanted : accepted.values()) {
                if (lines.stream().skip(1).noneMatch(wanted::contains)) {
                    return "commit "
                            + lines.getFirst()
                            + " does not carry the trailer "
                            + String.join(" or ", wanted.stream().map(w -> "'" + w + "'").toList())
                            + ", which each of this task's commits names in a line below the"
                            + " subject";
                }
            }
        }
        return null;
    }
}
