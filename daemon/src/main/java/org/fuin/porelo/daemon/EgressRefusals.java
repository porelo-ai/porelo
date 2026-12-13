package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.PoreloDaemon.INTERFACE;

import java.util.Map;
import java.util.function.Function;
import org.fuin.porelo.app.egress.ScopeMissing;
import org.fuin.porelo.wire.varlink.VarlinkException;

/**
 * The contract part 25-egress's errors for the refusals its area answers, so the area's classes
 * name none; the methods themselves still name the server's own, such as a stream required.
 */
final class EgressRefusals {

    private EgressRefusals() {}

    /**
     * Wraps a reading so that a scope it finds missing is answered with {@code ScopeRequired}.
     *
     * @param <R> The request record.
     * @param reader The record's reading.
     * @return The same reading, answering a missing scope as the contract says.
     */
    static <R extends Record> Function<Map<String, Object>, R> scopeRequired(
            final Function<Map<String, Object>, R> reader) {
        return fields -> {
            try {
                return reader.apply(fields);
            } catch (final ScopeMissing ex) {
                throw new VarlinkException(INTERFACE + ".ScopeRequired", Map.of());
            }
        };
    }

    /**
     * The answer to a prompt's answer for a task that has no watcher.
     *
     * @param task The task, as the call named it.
     * @return {@code NoClearance} naming it.
     */
    static VarlinkException noClearance(final String task) {
        return new VarlinkException(INTERFACE + ".NoClearance", Map.of("task", task));
    }

    /**
     * The answer to a question about a task that is not there.
     *
     * @param task The task, as the call named it.
     * @return {@code NoSuchTask} naming it.
     */
    static VarlinkException noSuchTask(final String task) {
        return new VarlinkException(INTERFACE + ".NoSuchTask", Map.of("task", task));
    }

    /**
     * The answer to a change of a project file, which Porelo leaves to the person.
     *
     * @param message What to write and where, as the area says it.
     * @return {@code Failed} carrying it.
     */
    static VarlinkException byHand(final String message) {
        return new VarlinkException(INTERFACE + ".Failed", Map.of("message", message));
    }
}
