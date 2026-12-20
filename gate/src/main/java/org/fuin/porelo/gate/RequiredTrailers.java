package org.fuin.porelo.gate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Judges a task's push by the trailers its project declares: every commit it brings carries, for
 * each trailer, a line {@code <key>: <value>} with any one of the values accepted for the key, so
 * no work reaches review without the lines its project asks for. A commit may carry further lines.
 *
 * <p>The commits judged are those the pushed commit reaches that no branch, tag, landed read of
 * another task or base a task started on holds, as {@link SignedArrivals} walks them: what
 * central's main or another task's landed work brought in was judged where it came from. The
 * trailers are git's own reading of the message, with the separator set on the command line, which
 * no configuration of the account overrides.
 */
public final class RequiredTrailers {

    /** The most characters of a trailer's value. */
    public static final int LONGEST = org.fuin.porelo.core.project.CommitTrailers.LONGEST;

    private final Path mirror;

    private final Map<String, List<String>> accepted;

    private final GitHttpServer.GitProcess git;

    private int window = ArrivalWalk.WINDOW;

    /**
     * Constructor.
     *
     * @param mirror The bare mirror the push went to.
     * @param accepted The values accepted for each trailer's key, one of which a commit's line
     *     carries; each as {@link org.fuin.porelo.core.project.CommitTrailers#refusal} takes it.
     * @param git Runs git.
     */
    public RequiredTrailers(
            Path mirror, Map<String, List<String>> accepted, GitHttpServer.GitProcess git) {
        final Map<String, List<String>> kept = new LinkedHashMap<>();
        accepted.forEach(
                (key, values) -> {
                    if (values.isEmpty()) {
                        throw new IllegalArgumentException("trailer '" + key + "' has no value");
                    }
                    for (final String value : values) {
                        final String refused = refusal(key, value);
                        if (refused != null) {
                            throw new IllegalArgumentException(refused);
                        }
                    }
                    kept.put(key, List.copyOf(values));
                });
        if (kept.isEmpty()) {
            throw new IllegalArgumentException("no trailer is required");
        }
        this.mirror = mirror;
        this.accepted = Collections.unmodifiableMap(kept);
        this.git = git;
    }

    /**
     * Returns this judge walking a push in windows of the given size; a test's are small.
     *
     * @param size How many commits one window holds.
     * @return This judge.
     */
    RequiredTrailers walkingBy(final int size) {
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
                                        GitGate.LANDED,
                                        GitGate.BASE),
                                new byte[0]),
                        StandardCharsets.UTF_8)
                .isBlank();
    }

    /**
     * Says why a key and a value cannot be a required trailer, or {@code null}; the rule is core's
     * {@link org.fuin.porelo.core.project.CommitTrailers#refusal}, the start's too.
     *
     * @param key The trailer's name.
     * @param value The value.
     * @return The refusal, or {@code null}.
     */
    public static @Nullable String refusal(final String key, final String value) {
        return org.fuin.porelo.core.project.CommitTrailers.refusal(key, value);
    }

    /**
     * Returns the lines accepted for each trailer, as written in a commit.
     *
     * @return Each key to its lines {@code <key>: <value>}.
     */
    public Map<String, List<String>> lines() {
        final Map<String, List<String>> lines = new LinkedHashMap<>();
        accepted.forEach(
                (key, values) ->
                        lines.put(key, values.stream().map(value -> key + ": " + value).toList()));
        return lines;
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
                        git,
                        mirror,
                        window,
                        // A base stays when a new task of the earlier one's name drops its landed
                        // refs.
                        List.of("refs/heads/", "refs/tags/", GitGate.LANDED, GitGate.BASE),
                        List.of());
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
        final Map<String, List<String>> lines = lines();
        for (final String record : records) {
            // On '\n' alone, as git splits a message: a '\r' is the agent's, inside a line.
            final List<String> carried =
                    java.util.Arrays.stream(record.split("\n"))
                            .filter(each -> !each.isEmpty())
                            .toList();
            if (carried.isEmpty()) {
                continue;
            }
            for (final Map.Entry<String, List<String>> each : lines.entrySet()) {
                if (carried.stream().skip(1).noneMatch(each.getValue()::contains)) {
                    return "commit "
                            + carried.getFirst()
                            + " does not carry the trailer "
                            + (each.getValue().size() == 1
                                    ? "'" + each.getValue().getFirst() + "'"
                                    : "'"
                                            + each.getKey()
                                            + "' with one of "
                                            + values(each.getKey()))
                            + ", which its project asks of each commit below the subject";
                }
            }
        }
        return null;
    }

    private String values(final String key) {
        return accepted.getOrDefault(key, List.of()).stream()
                .map(value -> "'" + value + "'")
                .collect(java.util.stream.Collectors.joining(", "));
    }
}
