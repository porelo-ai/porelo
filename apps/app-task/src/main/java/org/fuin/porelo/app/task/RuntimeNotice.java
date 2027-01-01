package org.fuin.porelo.app.task;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.taskstate.TaskLacks;
import org.fuin.porelo.contracts.http.Caller;
import org.jspecify.annotations.Nullable;

/**
 * What the owner account is told once, before the first task it starts under a runtime that gives
 * less protection than Porelo's own.
 *
 * @param runtime The runtime's word.
 * @param lacks The protections a task started now does not have, in alphabetical order.
 * @param id Names this notice: the runtime and exactly these missing protections.
 */
public record RuntimeNotice(String runtime, List<String> lacks, String id) {

    private static final String FILE = "runtime-notices";

    /** Keeps the protections as given, unchangeable. */
    public RuntimeNotice {
        lacks = List.copyOf(lacks);
    }

    /**
     * Returns the notice a start owes the account.
     *
     * @param paths Where the account's state is.
     * @param runtime The word of what the task runs under.
     * @param lacks The protections it will not have.
     * @return The notice; empty for a task that does not count as weaker, and once this account was
     *     told of exactly these missing protections under this runtime.
     */
    public static Optional<RuntimeNotice> due(
            final PoreloPaths paths, final String runtime, final List<String> lacks) {
        if (!TaskLacks.weaker(runtime, lacks)) {
            return Optional.empty();
        }
        final List<String> sorted = lacks.stream().distinct().sorted().toList();
        final RuntimeNotice notice =
                new RuntimeNotice(
                        runtime, sorted, (runtime + " " + String.join(" ", sorted)).strip());
        return told(paths).contains(notice.id) ? Optional.empty() : Optional.of(notice);
    }

    /**
     * Keeps that this notice was said, in place of what was said of the same runtime before.
     *
     * @param paths Where the account's state is.
     * @param shown The id of the notice that was said; another notice's keeps nothing.
     * @throws IOException If it cannot be kept; it is then said again.
     */
    public void said(final PoreloPaths paths, final String shown) throws IOException {
        if (!id.equals(shown)) {
            return;
        }
        final List<String> lines = new ArrayList<>(told(paths));
        lines.removeIf(line -> line.equals(runtime) || line.startsWith(runtime + " "));
        lines.add(id);
        final Path file = file(paths);
        Files.createDirectories(file.getParent());
        // Moved into place, so a reader never sees half a line.
        final Path written = Files.createTempFile(file.getParent(), FILE, null);
        try {
            Files.write(written, lines, StandardCharsets.UTF_8);
            Files.move(written, file, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(written);
        }
    }

    /**
     * Keeps that a client showed the person the notice of the start that now goes ahead. A task's
     * word for it keeps nothing, nor does an id that is not this start's own notice.
     *
     * @param paths Where the account's state is.
     * @param by Who asked for the start.
     * @param shown The id the client sent, or {@code null} for none.
     * @param runtime The word of what the task runs under.
     * @param lacks The protections it does not have.
     * @throws IOException If it cannot be kept; it is then said again.
     */
    public static void shown(
            final PoreloPaths paths,
            final Caller by,
            final @Nullable String shown,
            final String runtime,
            final List<String> lacks)
            throws IOException {
        if (!(by instanceof Caller.Owner) || shown == null) {
            return;
        }
        final Optional<RuntimeNotice> due = due(paths, runtime, lacks);
        if (due.isPresent()) {
            due.get().said(paths, shown);
        }
    }

    /**
     * Returns the notice as {@code porelo task run} prints it.
     *
     * @return One line.
     */
    public String line() {
        final List<String> without = lacks.stream().map(RuntimeNotice::phrase).toList();
        final int last = without.size() - 1;
        final String named =
                without.isEmpty()
                        ? "and nothing is known of their protection"
                        : last == 0
                                ? without.getFirst()
                                : String.join(", ", without.subList(0, last))
                                        + " and "
                                        + without.get(last);
        return "porelo: tasks here run under " + runtime + ", " + named + ". This is said once.";
    }

    private static String phrase(final String word) {
        return switch (word) {
            case TaskLacks.GATE -> "without a git gate";
            case TaskLacks.EGRESS_ENFORCED -> "without a network block";
            case TaskLacks.CREDENTIALS_OUTSIDE -> "with real credentials inside";
            case TaskLacks.SECURITY_LABEL -> "without a security label";
            default -> "without " + word;
        };
    }

    private static List<String> told(final PoreloPaths paths) {
        try {
            return Files.isRegularFile(file(paths), LinkOption.NOFOLLOW_LINKS)
                    ? Files.readAllLines(file(paths), StandardCharsets.UTF_8)
                    : List.of();
        } catch (final IOException ex) {
            // Said once more rather than never.
            return List.of();
        }
    }

    private static Path file(final PoreloPaths paths) {
        return paths.xdg().state().resolve(FILE);
    }
}
