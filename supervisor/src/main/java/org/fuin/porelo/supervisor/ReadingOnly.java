package org.fuin.porelo.supervisor;

import java.util.Locale;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Says whether a request only reads: {@code GET} or {@code HEAD}, with no header that asks the
 * server to take it for another method.
 *
 * <p>For a route whose credential may do more than the task was given, such as a person's sign-in
 * lent for reading.
 */
final class ReadingOnly {

    private static final Set<String> METHODS = Set.of("GET", "HEAD");

    /** The headers a server may take a request's method from, lower case. */
    private static final Set<String> OVERRIDES =
            Set.of("x-http-method-override", "x-http-method", "x-method-override");

    private ReadingOnly() {}

    /**
     * Returns why a request is refused.
     *
     * @param head The request.
     * @return The reason, or {@code null} for a request that only reads.
     */
    static @Nullable String refusal(final HttpHead head) {
        if (!METHODS.contains(head.method())) {
            return "this credential is lent to the task for reading, so only GET and HEAD are sent"
                    + " with it";
        }
        for (final String name : head.names()) {
            if (OVERRIDES.contains(name.toLowerCase(Locale.ROOT))) {
                return "this credential is lent to the task for reading, so a request with a header"
                        + " that overrides its method is not sent";
            }
        }
        return null;
    }
}
