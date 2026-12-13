package org.fuin.porelo.app.task;

import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * What a call on a task's socket names of its reach - the task, the project and the gate push it
 * reads - read once, before any other field of the call is judged. A value of another type reads as
 * none here, which no rule holds to the caller's own; the method's own record refuses it before the
 * method runs, and a rule that reads the gate at a place has the record read first.
 *
 * <p>Only these top-level fields named {@code task} and {@code project} are held to the caller's
 * own; a task or project named under another name or inside another field is not, and a method
 * taking one is the person's alone.
 *
 * @param task The task named, {@code ""} when none is.
 * @param project The project named, {@code ""} when none is.
 * @param name The gate push named, {@code ""} when none is.
 * @param against The base named, {@code ""} when none is.
 * @param commit The commit named, {@code ""} when none is.
 * @param repository The repository named, or {@code null}.
 * @param upstream The upstream named, or {@code null}.
 * @param checkout The checkout named, {@code ""} when none is.
 */
public record TaskCallScope(
        String task,
        String project,
        String name,
        String against,
        String commit,
        @Nullable String repository,
        @Nullable String upstream,
        String checkout) {

    /**
     * Reads a call's scope; it never refuses.
     *
     * @param fields What the call carried.
     * @return Its scope.
     */
    public static TaskCallScope from(final Map<String, Object> fields) {
        return new TaskCallScope(
                named(fields, "task"),
                named(fields, "project"),
                named(fields, "name"),
                named(fields, "against"),
                named(fields, "commit"),
                fields.get("repository") instanceof String repository ? repository : null,
                fields.get("upstream") instanceof String upstream ? upstream : null,
                named(fields, "checkout"));
    }

    /** A scope field's text, "" when the call sent none or one of another type. */
    private static String named(final Map<String, Object> fields, final String name) {
        return fields.get(name) instanceof String text ? text : "";
    }
}
