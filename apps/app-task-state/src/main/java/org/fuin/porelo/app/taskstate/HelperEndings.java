package org.fuin.porelo.app.taskstate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.fuin.porelo.app.base.FileLocks;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.process.HelperScope;
import org.jspecify.annotations.Nullable;

/**
 * What porelod learned of the ends of a task's helpers, kept in the task's state: whether memory
 * ended one, and which memory was short. A listing answers from it and asks nothing else.
 *
 * <p>An end is told from the next by the helper's pid file, which names the process and its start
 * and stays when the process ends by itself. A stop takes the file, so what Porelo stopped is no
 * end here.
 */
public final class HelperEndings {

    /**
     * What was learned, in a task's state directory; only what its own run's looks wrote counts.
     */
    static final String FILE = "helpers-ended.json";

    /** Which start the task runs from, and the ends that were there already. */
    static final String START = "helpers-start.json";

    /** Held while either file is changed: a start and a change of clearance are other processes. */
    private static final String LOCK = "helpers-ended.lock";

    /** The helper that follows the task's builds, whose end the builds tell in words. */
    private static final String BUILDS = "builds";

    /** How long after an end was found an answer that names no memory is asked for once more. */
    private static final Duration SETTLED = Duration.ofSeconds(10);

    /** The contract's name of each recorded helper; a relay counts as the helper it serves. */
    private static final Map<String, String> NAMES =
            Map.of(
                    "gate", "gate",
                    "vault", "broker",
                    "relay", "broker",
                    "repository", "repository",
                    "repository-relay", "repository",
                    "watcher", "clearance",
                    "egress", "egress",
                    "mcp", "mcp");

    /** The memory that was short when a helper ended, with the contract's word for it. */
    public enum Bound {
        /** The helper's own bound. */
        HELPER("helper_memory_limit"),
        /** The bound the host sets for each person. */
        PERSON("person_memory_limit"),
        /** No bound: the machine had none left. */
        MACHINE("machine_memory"),
        /** Not known which. */
        UNKNOWN("memory");

        private final String word;

        Bound(final String word) {
            this.word = word;
        }

        /**
         * Returns the contract's word for it.
         *
         * @return The word.
         */
        public String word() {
            return word;
        }
    }

    /**
     * A helper that ended for memory.
     *
     * @param helper Its name in the task's record.
     * @param by The memory that was short.
     */
    public record Ended(String helper, Bound by) {

        /**
         * Returns the name a client knows the helper by.
         *
         * @return The contract's name.
         */
        public String name() {
            return NAMES.getOrDefault(helper, helper);
        }

        /**
         * Says the reason to a person.
         *
         * @return The reason, without the helper's name.
         */
        public String reason() {
            return switch (by) {
                case HELPER -> "its memory limit" + limit(" of ", "") + " was reached";
                case PERSON -> "the memory limit of this account on the host was reached";
                case MACHINE -> "the machine had no memory left";
                case UNKNOWN -> "memory ran out" + limit(" (it may use ", ")");
            };
        }

        private String limit(final String before, final String after) {
            final String bound = "MemoryMax=";
            return HelperScope.bounds(helper).stream()
                    .filter(each -> each.startsWith(bound))
                    .map(each -> before + each.substring(bound.length()) + after)
                    .findFirst()
                    .orElse("");
        }

        /**
         * Returns it as plain values.
         *
         * @return The contract's fields.
         */
        public Map<String, Object> asMap() {
            final Map<String, Object> map = new LinkedHashMap<>();
            map.put("name", name());
            map.put("endedBy", by.word());
            return map;
        }
    }

    /**
     * What was learned of one end.
     *
     * @param process The process that ended, as its pid file names it.
     * @param found When it was found, while one more question is open; otherwise {@code null}.
     * @param by The memory that was short, or {@code null} when none was named.
     */
    private record Known(String process, @Nullable Instant found, @Nullable Bound by) {}

    /**
     * One start of the task.
     *
     * @param mark What tells it from another, "" for the first.
     * @param gone The process of each helper that had ended before it.
     */
    private record Start(String mark, Map<String, String> gone) {}

    private final Path state;

    private final Start start;

    /**
     * Reads one task's, of the run it is in now or was in last. One kept while the task is started
     * again changes nothing any more.
     *
     * @param state The task's state directory.
     */
    public HelperEndings(final Path state) {
        this.state = state;
        this.start = start();
    }

    /**
     * Returns the helpers that memory ended and that do not run again, in the order of the task's
     * record and each name once. The builds' own is none of them.
     *
     * @return They, empty when none is known.
     */
    public List<Ended> ended() {
        final Map<String, Known> known = read();
        final Map<String, Ended> found = new LinkedHashMap<>();
        if (!known.isEmpty()) {
            for (final TaskHelpers.Helper helper : TaskHelpers.readFrom(state).helpers()) {
                final Ended ended =
                        NAMES.containsKey(helper.name()) ? of(helper.name(), known) : null;
                if (ended != null) {
                    found.putIfAbsent(ended.name(), ended);
                }
            }
        }
        return List.copyOf(found.values());
    }

    /**
     * Returns why the helper that follows the task's builds ended.
     *
     * @return Its end, or {@code null} when it is not known to be for memory.
     */
    public @Nullable Ended builds() {
        return of(BUILDS, read());
    }

    /**
     * Says whether porelod has its last answer on a helper's present end, memory the reason or not.
     *
     * @param helper Its name in the task's record.
     * @return {@code true} when nothing is left to ask.
     */
    public boolean told(final String helper) {
        final String process = process(helper);
        return process != null && process.equals(start.gone().get(helper))
                || read().get(helper) instanceof Known known
                        && known.found() == null
                        && known.process().equals(process);
    }

    /**
     * Returns the recorded helpers that ended by themselves and are to be asked about now, and
     * forgets what was known of each that runs again.
     *
     * @param now The moment of this look.
     * @return Each one's name with the process that ended, in the order of the record.
     * @throws IOException If what is known cannot be kept.
     */
    public Map<String, String> untold(final Instant now) throws IOException {
        final Map<String, Known> known = read();
        final Map<String, String> found = new LinkedHashMap<>();
        final List<String> again = new ArrayList<>();
        for (final TaskHelpers.Helper helper : TaskHelpers.readFrom(state).helpers()) {
            final String name = helper.name();
            final String process = process(name);
            if (process == null || !(NAMES.containsKey(name) || BUILDS.equals(name))) {
                continue;
            }
            if (runs(name)) {
                if (known.containsKey(name)) {
                    again.add(name);
                }
                continue;
            }
            if (process.equals(start.gone().get(name))) {
                continue;
            }
            final Known told = known.get(name);
            if (told == null
                    || !told.process().equals(process)
                    || told.found() != null && !now.isBefore(told.found().plus(SETTLED))) {
                found.put(name, process);
            }
        }
        if (!again.isEmpty()) {
            change(kept -> again.forEach(kept::remove));
        }
        return found;
    }

    /**
     * Keeps the answer on the ends {@link #untold} named. One that names no memory is kept for good
     * only the second time, since the first question may come before systemd's entry. One whose pid
     * file is gone or names another process meanwhile is left out: it was stopped or started again.
     * Nothing is kept once the task was started again.
     *
     * @param asked Each helper's name with the process that ended.
     * @param by The memory that was short, for each that memory ended.
     * @param now The moment of the look.
     * @throws IOException If it cannot be kept.
     */
    public void keep(
            final Map<String, String> asked, final Map<String, Bound> by, final Instant now)
            throws IOException {
        change(
                known ->
                        asked.forEach(
                                (helper, process) -> {
                                    if (!process.equals(process(helper))) {
                                        return;
                                    }
                                    final Bound bound = by.get(helper);
                                    final boolean first =
                                            !(known.get(helper) instanceof Known told)
                                                    || !told.process().equals(process);
                                    known.put(
                                            helper,
                                            new Known(
                                                    process,
                                                    bound == null && first ? now : null,
                                                    bound));
                                }));
    }

    /**
     * Forgets what was known of a helper as another process takes its place.
     *
     * @param helper Its name in the task's record.
     * @throws IOException If it cannot be forgotten.
     */
    public void replaced(final String helper) throws IOException {
        if (read().containsKey(helper)) {
            change(known -> known.remove(helper));
        }
    }

    /**
     * Forgets every reason as the task is started again. An end that is there already is not asked
     * about any more: a helper that does not come up again did not end in this run.
     *
     * @throws IOException If it cannot be forgotten.
     */
    public void forget() throws IOException {
        final Map<String, Object> gone = new LinkedHashMap<>();
        for (final TaskHelpers.Helper helper : TaskHelpers.readFrom(state).helpers()) {
            final String process = process(helper.name());
            if (process != null) {
                gone.put(helper.name(), process);
            }
        }
        final Map<String, Object> document = new LinkedHashMap<>();
        document.put("start", UUID.randomUUID().toString());
        document.put("gone", gone);
        FileLocks.holdingInside(
                state.resolve(LOCK),
                () -> {
                    write(START, document);
                    return true;
                });
    }

    /** Changes what is known, unless the task was started again since this was read. */
    private void change(final Consumer<Map<String, Known>> change) throws IOException {
        FileLocks.holdingInside(
                state.resolve(LOCK),
                () -> {
                    if (!start().mark().equals(start.mark())) {
                        return false;
                    }
                    final Map<String, Known> known = read();
                    change.accept(known);
                    write(FILE, document(known));
                    return true;
                });
    }

    private Start start() {
        final Map<String, String> gone = new LinkedHashMap<>();
        if (!(json(START) instanceof Map<?, ?> map) || !(map.get("start") instanceof String mark)) {
            return new Start("", gone);
        }
        if (map.get("gone") instanceof Map<?, ?> each) {
            each.forEach(
                    (helper, process) -> gone.put(String.valueOf(helper), String.valueOf(process)));
        }
        return new Start(mark, gone);
    }

    private @Nullable Ended of(final String helper, final Map<String, Known> known) {
        final Known told = known.get(helper);
        final Bound by = told == null ? null : told.by();
        if (told == null || by == null) {
            return null;
        }
        // A stop takes the pid file and leaves the reason; another process has an end of its own.
        final String process = process(helper);
        return process == null || process.equals(told.process()) && !runs(helper)
                ? new Ended(helper, by)
                : null;
    }

    private boolean runs(final String helper) {
        return TaskLifecycle.alive(state.resolve(helper + ".pid"));
    }

    private @Nullable String process(final String helper) {
        try {
            return Files.readString(state.resolve(helper + ".pid"), StandardCharsets.UTF_8).strip();
        } catch (final IOException ex) {
            return null;
        }
    }

    /** What is known of the run this was read for. */
    private Map<String, Known> read() {
        final Map<String, Known> known = new LinkedHashMap<>();
        if (json(FILE) instanceof Map<?, ?> map
                && start.mark().equals(map.get("start"))
                && map.get("helpers") instanceof Map<?, ?> helpers) {
            helpers.forEach(
                    (helper, told) -> {
                        if (told instanceof Map<?, ?> each
                                && each.get("process") instanceof String process) {
                            known.put(
                                    String.valueOf(helper),
                                    new Known(
                                            process,
                                            instant(each.get("found")),
                                            bound(each.get("endedBy"))));
                        }
                    });
        }
        return known;
    }

    private @Nullable Object json(final String name) {
        final Path file = state.resolve(name);
        try {
            return Files.isRegularFile(file)
                    ? Json.parse(Files.readString(file, StandardCharsets.UTF_8))
                    : null;
        } catch (final IOException | RuntimeException ex) {
            // One that cannot be read says nothing, as one that is missing.
            return null;
        }
    }

    private static @Nullable Instant instant(final @Nullable Object value) {
        try {
            return value instanceof String text ? Instant.parse(text) : null;
        } catch (final DateTimeException ex) {
            return null;
        }
    }

    private static @Nullable Bound bound(final @Nullable Object word) {
        for (final Bound bound : Bound.values()) {
            if (bound.word().equals(word)) {
                return bound;
            }
        }
        return null;
    }

    private Map<String, Object> document(final Map<String, Known> known) {
        final Map<String, Object> helpers = new LinkedHashMap<>();
        known.forEach(
                (helper, told) -> {
                    final Map<String, Object> each = new LinkedHashMap<>();
                    each.put("process", told.process());
                    if (told.found() != null) {
                        each.put("found", told.found().toString());
                    }
                    if (told.by() != null) {
                        each.put("endedBy", told.by().word());
                    }
                    helpers.put(helper, each);
                });
        final Map<String, Object> document = new LinkedHashMap<>();
        document.put("start", start.mark());
        document.put("helpers", helpers);
        return document;
    }

    private void write(final String name, final Map<String, Object> document) throws IOException {
        final Path written = state.resolve(name + "." + UUID.randomUUID() + ".new");
        try {
            Files.writeString(written, Json.write(document), StandardCharsets.UTF_8);
            Files.move(
                    written,
                    state.resolve(name),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(written);
        }
    }
}
