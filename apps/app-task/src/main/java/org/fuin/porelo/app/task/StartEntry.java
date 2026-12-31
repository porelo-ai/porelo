package org.fuin.porelo.app.task;

import java.time.DateTimeException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.model.StartStep;
import org.jspecify.annotations.Nullable;

/**
 * One start as its record says it, whoever began it.
 *
 * @param id Names the start, and no other one ever.
 * @param number Its place in the order the account's starts were accepted in.
 * @param pid The process that starts.
 * @param processStart When that process began, as {@link
 *     org.fuin.porelo.core.process.ProcessStarts} writes it.
 * @param described What is started.
 * @param container The task's container once it was made, or empty before.
 * @param startedAt When the start was accepted.
 * @param state Where it stands.
 * @param step The step it is at or failed at, or {@code null} before the first.
 * @param done How many repositories are fetched, or {@code null} while none are being fetched.
 * @param of How many there are, or {@code null} with {@code done}.
 * @param progress How much of it is done, from 0 to 1.
 * @param endsAt When it probably ends, or {@code null} where nothing was measured.
 * @param laterSeconds How long the steps after the one it is at take, which {@code endsAt} never
 *     goes below.
 * @param reason The contract's word for why it ended without a task, or {@code null}.
 * @param detail The lines that say why.
 * @param refusal The named error it was refused with, or {@code null}.
 * @param exitCode What it ended with, or {@code null} while it goes on.
 * @param endedAt When it ended, or {@code null} while it goes on.
 * @param replacedAt When a later start took the place of this failed one, or {@code null}.
 */
public record StartEntry(
        String id,
        long number,
        long pid,
        String processStart,
        Described described,
        String container,
        Instant startedAt,
        State state,
        @Nullable StartStep step,
        @Nullable Integer done,
        @Nullable Integer of,
        double progress,
        @Nullable Instant endsAt,
        long laterSeconds,
        @Nullable String reason,
        List<String> detail,
        @Nullable Refusal refusal,
        @Nullable Integer exitCode,
        @Nullable Instant endedAt,
        @Nullable Instant replacedAt) {

    /** The form of the record; one of another form is passed over. */
    static final int VERSION = 1;

    /** Where a start stands. */
    public enum State {
        /** It is under way. */
        STARTING,
        /** It ended without its task. */
        FAILED,
        /** Its task was handed to its session or its run. */
        SUCCEEDED,
        /** Somebody ended it, and nothing of it is left running. */
        STOPPED
    }

    /**
     * What is started, as far as it is known.
     *
     * @param project The project, or empty.
     * @param task The task's name in it, or empty while none is chosen.
     * @param readable The name its caller gave it for a person, or empty; no call takes it.
     * @param agent The agent, or empty.
     * @param mode SHELL, AGENT or UNATTENDED.
     * @param callerKey The starting program's own key, or empty.
     */
    public record Described(
            String project,
            String task,
            String readable,
            String agent,
            String mode,
            String callerKey) {

        /** What a person is shown while the task has no name. */
        static final String NEW_TASK = "A new task";

        /**
         * Returns what a person is shown for the task.
         *
         * @return Its readable name, else the name a command takes, else that it is a new one.
         */
        public String display() {
            return readable.isEmpty() ? commandName(task) : readable;
        }

        /**
         * Returns the name a person types into the next command.
         *
         * @param task The task's name in its project, or empty while none is chosen.
         * @return It, or that the task is a new one.
         */
        static String commandName(final String task) {
            return task.isEmpty() ? NEW_TASK : task;
        }

        /** Whether a start of the other takes the place of a failed one of this. */
        boolean sameAs(final Described other) {
            // Two without a name are the same start only where neither has a key of its caller.
            return project.equals(other.project)
                    && (callerKey.isEmpty() && other.callerKey.isEmpty() || !task.isEmpty()
                            ? task.equals(other.task)
                                    || !callerKey.isEmpty() && callerKey.equals(other.callerKey)
                            : callerKey.equals(other.callerKey));
        }
    }

    /**
     * The named error of the contract a start was refused with.
     *
     * @param name The error's name.
     * @param parameters Its parameters.
     */
    public record Refusal(String name, Map<String, @Nullable Object> parameters) {}

    /**
     * Whether this start failed and nothing took its place.
     *
     * @return Whether it is.
     */
    public boolean failed() {
        return state == State.FAILED && replacedAt == null;
    }

    /**
     * Returns how long it probably still takes.
     *
     * @param now The time it is.
     * @return Whole seconds, never fewer than the steps still to come take, or {@code null} where
     *     nothing was measured.
     */
    public @Nullable Long secondsLeft(final Instant now) {
        final Instant end = endsAt;
        return end == null
                ? null
                : Math.max(laterSeconds, java.time.Duration.between(now, end).toSeconds());
    }

    /** This start, ended without a word of its own since its process is gone. */
    StartEntry gone(final Instant now) {
        final String why = "the process that started it ended before the start did";
        return ended(
                State.FAILED,
                now,
                StartRefusal.START_FAILED.word(),
                List.of(why),
                null,
                StartRefusal.START_FAILED.exitCode());
    }

    /** This start, ended; one that failed names its step as the one that failed. */
    StartEntry ended(
            final State end,
            final Instant now,
            final @Nullable String why,
            final List<String> lines,
            final @Nullable Refusal refused,
            final int code) {
        return new StartEntry(
                id,
                number,
                pid,
                processStart,
                described,
                container,
                startedAt,
                end,
                end == State.FAILED ? failedStep(lines) : step,
                null,
                null,
                progress,
                null,
                0,
                why,
                List.copyOf(lines),
                refused,
                code,
                now,
                null);
    }

    private @Nullable StartStep failedStep(final List<String> lines) {
        final StartStep at = step;
        if (at == null || at.state() == StartStep.State.FAILED && !at.cause().isEmpty()) {
            return at;
        }
        return new StartStep(
                at.step(),
                StartStep.State.FAILED,
                at.text(),
                "",
                lines.isEmpty() ? "" : StartStep.cleanCause(lines.getFirst()),
                at.container(),
                at.directory());
    }

    /** This failed start, whose place another one took. */
    StartEntry replaced(final Instant now) {
        return new StartEntry(
                id,
                number,
                pid,
                processStart,
                described,
                container,
                startedAt,
                state,
                step,
                done,
                of,
                progress,
                endsAt,
                laterSeconds,
                reason,
                detail,
                refusal,
                exitCode,
                endedAt,
                now);
    }

    /** The record's document. */
    Map<String, @Nullable Object> document() {
        final Map<String, @Nullable Object> all = new LinkedHashMap<>();
        all.put("version", VERSION);
        all.put("id", id);
        all.put("number", number);
        all.put("pid", pid);
        all.put("processStart", processStart);
        all.put("project", described.project());
        all.put("task", described.task());
        all.put("readable", described.readable());
        all.put("agent", described.agent());
        all.put("mode", described.mode());
        all.put("callerKey", described.callerKey());
        all.put("container", container);
        all.put("startedAt", startedAt.toString());
        all.put("state", state.name());
        all.put("progress", progress);
        all.put("detail", detail);
        put(all, "step", step == null ? null : step.asMap());
        put(all, "done", done);
        put(all, "of", of);
        put(all, "endsAt", endsAt == null ? null : endsAt.toString());
        if (laterSeconds > 0) {
            all.put("laterSeconds", laterSeconds);
        }
        put(all, "reason", reason);
        final Refusal refused = refusal;
        if (refused != null) {
            final Map<String, @Nullable Object> named = new LinkedHashMap<>();
            named.put("name", refused.name());
            named.put("parameters", refused.parameters());
            all.put("refusal", named);
        }
        put(all, "exitCode", exitCode);
        put(all, "endedAt", endedAt == null ? null : endedAt.toString());
        put(all, "replacedAt", replacedAt == null ? null : replacedAt.toString());
        return all;
    }

    private static void put(
            final Map<String, @Nullable Object> all,
            final String name,
            final @Nullable Object value) {
        if (value != null) {
            all.put(name, value);
        }
    }

    /**
     * Reads a record's document.
     *
     * @param read What the file holds.
     * @return The start, or {@code null} for what is no record of this form: another version, or
     *     one that does not say which process starts.
     */
    static @Nullable StartEntry of(final @Nullable Object read) {
        if (!(read instanceof Map<?, ?> all)
                || !(all.get("version") instanceof Number version)
                || version.longValue() != VERSION
                || !(all.get("pid") instanceof Number pid)
                || pid.longValue() < 1
                || text(all, "processStart").isBlank()) {
            return null;
        }
        try {
            final State state = State.valueOf(text(all, "state"));
            final Instant endedAt = instant(all, "endedAt");
            if (state != State.STARTING && endedAt == null) {
                return null;
            }
            return new StartEntry(
                    text(all, "id"),
                    all.get("number") instanceof Number number ? number.longValue() : 0,
                    pid.longValue(),
                    text(all, "processStart"),
                    new Described(
                            text(all, "project"),
                            text(all, "task"),
                            text(all, "readable"),
                            text(all, "agent"),
                            text(all, "mode"),
                            text(all, "callerKey")),
                    text(all, "container"),
                    Instant.parse(text(all, "startedAt")),
                    state,
                    step(all.get("step")),
                    whole(all, "done"),
                    whole(all, "of"),
                    all.get("progress") instanceof Number share ? share.doubleValue() : 0,
                    instant(all, "endsAt"),
                    all.get("laterSeconds") instanceof Number later ? later.longValue() : 0,
                    all.get("reason") instanceof String word ? word : null,
                    all.get("detail") instanceof List<?> lines
                            ? lines.stream().map(String::valueOf).toList()
                            : List.of(),
                    refusal(all.get("refusal")),
                    whole(all, "exitCode"),
                    endedAt,
                    instant(all, "replacedAt"));
        } catch (final IllegalArgumentException | DateTimeException ex) {
            return null;
        }
    }

    private static @Nullable StartStep step(final @Nullable Object read) {
        return read instanceof Map<?, ?> step
                ? new StartStep(
                        StartStep.Step.valueOf(text(step, "step")),
                        StartStep.State.valueOf(text(step, "state")),
                        text(step, "text"),
                        text(step, "waitingOn"),
                        text(step, "cause"),
                        text(step, "container"),
                        text(step, "directory"))
                : null;
    }

    private static @Nullable Refusal refusal(final @Nullable Object read) {
        if (!(read instanceof Map<?, ?> refusal)) {
            return null;
        }
        final Map<String, @Nullable Object> parameters = new LinkedHashMap<>();
        if (refusal.get("parameters") instanceof Map<?, ?> given) {
            given.forEach((name, value) -> parameters.put(String.valueOf(name), value));
        }
        return new Refusal(text(refusal, "name"), parameters);
    }

    private static @Nullable Integer whole(final Map<?, ?> all, final String name) {
        return all.get(name) instanceof Number number ? number.intValue() : null;
    }

    private static @Nullable Instant instant(final Map<?, ?> all, final String name) {
        return all.get(name) instanceof String text ? Instant.parse(text) : null;
    }

    private static String text(final Map<?, ?> all, final String name) {
        return all.get(name) instanceof String text ? text : "";
    }
}
