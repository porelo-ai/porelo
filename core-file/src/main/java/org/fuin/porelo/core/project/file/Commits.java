package org.fuin.porelo.core.project.file;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A {@code commits} block: what every commit of a task carries.
 *
 * @param trailers A trailer's name to its template, in the order written ({@code trailers}).
 */
public record Commits(Map<String, String> trailers) {

    /**
     * Constructor.
     *
     * @param trailers The trailers, in order.
     */
    public Commits {
        trailers = Collections.unmodifiableMap(new LinkedHashMap<>(trailers));
    }
}
