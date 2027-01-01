package org.fuin.porelo.app.taskstate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.kernel.TaskPaths;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.project.TaskRuntime;
import org.jspecify.annotations.Nullable;

/**
 * What is known of how a task is held: its runtime, the protections it does not have, and whether
 * it counts as weaker for that, which {@link TaskLacks#weaker} alone decides.
 *
 * @param runtime The runtime's word, or {@code null} when it is not known.
 * @param lacks The protections it does not have, or {@code null} when nothing is known.
 * @param weaker Whether it runs with less protection than Porelo's own.
 */
public record TaskProtection(
        @Nullable String runtime, @Nullable List<String> lacks, boolean weaker) {

    /** The mark of a task that counts as weaker, as a column or a line shows it. */
    public static final String WEAKER = "weaker";

    /** A task of which nothing is known, which counts as weaker. */
    public static final TaskProtection UNKNOWN = of(null, null);

    private static final String RUNTIME = "runtime";

    private static final String LACKS = "lacks";

    /** Keeps the protections as given. */
    public TaskProtection {
        lacks = lacks == null ? null : List.copyOf(lacks);
    }

    /**
     * Judges what was recorded of a task.
     *
     * @param runtime The runtime's word, or {@code null}.
     * @param lacks The protections it does not have, or {@code null}.
     * @return What is known, judged.
     */
    public static TaskProtection of(
            final @Nullable String runtime, final @Nullable List<String> lacks) {
        return new TaskProtection(runtime, lacks, TaskLacks.weaker(runtime, lacks));
    }

    /**
     * Reads the members {@link #into} wrote, and judges them by the rule.
     *
     * @param document A record that may hold them.
     * @return What it says; a member that is missing or of another kind is not known.
     */
    public static TaskProtection in(final Map<?, ?> document) {
        return of(
                document.get(RUNTIME) instanceof String runtime ? runtime : null,
                document.get(LACKS) instanceof List<?> lacks
                                && lacks.stream().allMatch(String.class::isInstance)
                        ? lacks.stream().map(String.class::cast).toList()
                        : null);
    }

    /**
     * Returns what the work record of a container's task says, of its last task once that is
     * removed.
     *
     * @param paths Where the records are.
     * @param container The container name.
     * @return What is known; {@link #UNKNOWN} without a record that can be read, and for a task
     *     that is there without one: an earlier task of its name never answers for it.
     */
    public static TaskProtection recorded(final PoreloPaths paths, final String container) {
        try {
            final Map<?, ?> current = read(paths.tasks().workRecord(container));
            if (current != null) {
                return in(current);
            }
            if (Files.exists(paths.tasks().workRecord(container), LinkOption.NOFOLLOW_LINKS)
                    || Files.exists(
                            paths.tasks().containerState(container), LinkOption.NOFOLLOW_LINKS)
                    // A reboot takes the folder above and leaves the task.
                    || Files.exists(paths.tasks().taskRecord(container), LinkOption.NOFOLLOW_LINKS)
                    || !Files.isDirectory(paths.tasks().workRecords(), LinkOption.NOFOLLOW_LINKS)) {
                return UNKNOWN;
            }
            final Map<?, ?> last = lastRemoved(paths.tasks().workRecords(), container);
            return last == null ? UNKNOWN : in(last);
        } catch (final IOException | RuntimeException ex) {
            return UNKNOWN;
        }
    }

    /** The record of the last removed task of a name: the one that went latest. */
    private static @Nullable Map<?, ?> lastRemoved(final Path directory, final String container)
            throws IOException {
        final String prefix = container + TaskPaths.REMOVED_RECORD;
        Path last = null;
        long latest = -1;
        try (var files = Files.list(directory)) {
            for (final Path file : files.toList()) {
                final String name = file.getFileName().toString();
                if (name.startsWith(prefix) && name.endsWith(".json")) {
                    final long went =
                            Long.parseLong(
                                    name.substring(
                                            prefix.length(), name.length() - ".json".length()));
                    if (went > latest) {
                        latest = went;
                        last = file;
                    }
                }
            }
        }
        return last == null ? null : read(last);
    }

    private static @Nullable Map<?, ?> read(final Path file) throws IOException {
        return Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                        && Json.parseExact(Files.readString(file, StandardCharsets.UTF_8))
                                instanceof Map<?, ?> record
                ? record
                : null;
    }

    /**
     * Returns the members of a record or a row.
     *
     * @return {@code runtime} and {@code lacks}, each only when it is known, and {@code weaker}.
     */
    public Map<String, Object> members() {
        final Map<String, Object> members = new LinkedHashMap<>();
        if (runtime != null) {
            members.put(RUNTIME, runtime);
        }
        if (lacks != null) {
            members.put(LACKS, lacks);
        }
        members.put(WEAKER, weaker);
        return members;
    }

    /**
     * Writes the members into a record or a row, in place of any it had.
     *
     * @param document The record.
     */
    public void into(final Map<String, Object> document) {
        document.remove(RUNTIME);
        document.remove(LACKS);
        document.putAll(members());
    }

    /**
     * Returns the mark a list shows.
     *
     * @return A runtime other than the standard one by its word, {@code weaker: } with why, both,
     *     or "" for a standard task that does not count as weaker.
     */
    public String mark() {
        // The standard runtime goes without saying, but where it is all that is known of a task.
        final boolean named = runtimeKnown() && (!standard() || weaker && lacks == null);
        if (!weaker) {
            return named ? String.valueOf(runtime) : "";
        }
        final String why = String.join(", ", reasons());
        return (named ? runtime + ", " : "") + WEAKER + (why.isEmpty() ? "" : ": " + why);
    }

    /**
     * Returns the lines a status or a review shows.
     *
     * @return {@code runtime} always, {@code lacks} when it is known, and {@code weaker} with why
     *     for a task that counts as weaker.
     */
    public Map<String, String> lines() {
        final Map<String, String> lines = new LinkedHashMap<>();
        lines.put(RUNTIME, runtimeKnown() ? String.valueOf(runtime) : "unknown");
        if (lacks != null) {
            lines.put(LACKS, lacks.isEmpty() ? "nothing" : String.join(", ", lacks));
        }
        if (weaker) {
            lines.put(WEAKER, why());
        }
        return lines;
    }

    private String why() {
        if (!runtimeKnown() || lacks == null) {
            return "nothing is known of its protection";
        }
        return String.join(", ", reasons())
                + (lacks.contains(TaskLacks.GATE)
                        ? ": nobody reviews its work before it leaves"
                        : "");
    }

    private List<String> reasons() {
        final List<String> reasons = new ArrayList<>();
        if (!runtimeKnown()) {
            reasons.add("runtime unknown");
        } else if (lacks == null) {
            reasons.add("protection unknown");
        }
        TaskLacks.decisive(lacks).stream().map(TaskProtection::phrase).forEach(reasons::add);
        return reasons;
    }

    private boolean standard() {
        return TaskRuntime.STANDARD.word().equals(runtime);
    }

    private boolean runtimeKnown() {
        return runtime != null && TaskRuntime.of(runtime).isPresent();
    }

    private static String phrase(final String word) {
        return switch (word) {
            case TaskLacks.GATE -> "no gate";
            case TaskLacks.EGRESS_ENFORCED -> "no network block";
            case TaskLacks.CREDENTIALS_OUTSIDE -> "real credentials inside";
            default -> word;
        };
    }
}
