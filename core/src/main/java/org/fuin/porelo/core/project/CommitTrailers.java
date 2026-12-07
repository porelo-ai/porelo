package org.fuin.porelo.core.project;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * The trailers every commit of a task carries, as the project declares them: a trailer's name to a
 * template whose {@code {NAME}} places are filled from the task's values.
 *
 * @param templates The templates by trailer name, in the order the project file names them.
 */
public record CommitTrailers(Map<String, String> templates) {

    /** The most trailers a project declares. */
    public static final int MOST = 16;

    /** What a trailer's name looks like. */
    public static final String KEY = "[A-Za-z0-9][A-Za-z0-9-]{0,63}";

    /** The most characters a trailer's value holds. */
    public static final int LONGEST = 200;

    /** A project that declares none. */
    public static final CommitTrailers NONE = new CommitTrailers(Map.of());

    /**
     * Constructor.
     *
     * @param templates The templates, in order.
     */
    public CommitTrailers {
        templates = Collections.unmodifiableMap(new LinkedHashMap<>(templates));
    }

    /**
     * Fills each template from a task's values: once per value of the list parameter it names, so
     * its accepted set is one value or several. A template whose parameter has no value is left
     * out, and so is not checked.
     *
     * @param parameters The project's parameters.
     * @param values The task's values, as {@link Parameters#resolve} settled them.
     * @param task The task's name.
     * @param project The project's name.
     * @param repository The repository's name.
     * @return The accepted values by trailer name, never an empty list.
     * @throws ProjectException Naming the trailer whose filled value {@link #refusal} refuses.
     */
    public Map<String, List<String>> filled(
            Parameters parameters,
            Map<String, Parameters.Given> values,
            String task,
            String project,
            String repository) {
        final Map<String, List<String>> filled = new LinkedHashMap<>();
        templates.forEach(
                (key, template) -> {
                    final List<String> each =
                            new ArrayList<>(
                                    parameters.fillEach(
                                            template, values, task, project, repository));
                    for (final String value : each) {
                        if (valueRefusal(key, value) != null) {
                            throw new ProjectException(
                                    "trailer '"
                                            + key
                                            + "' ('"
                                            + template
                                            + "') is not filled with 1 to "
                                            + LONGEST
                                            + " characters of printable ASCII without a backtick"
                                            + " and with no space at its ends");
                        }
                    }
                    if (!each.isEmpty()) {
                        filled.put(key, List.copyOf(each));
                    }
                });
        return Collections.unmodifiableMap(filled);
    }

    /**
     * The one rule for a trailer, which the start fills by and the gate judges by. A key is
     * letters, digits and hyphens, 1 to 64 characters, not led by a hyphen; a value is 1 to {@value
     * #LONGEST} characters of printable ASCII (so no control character, C1 included) without a
     * backtick, and neither led nor ended by a space.
     *
     * @param key The trailer's name.
     * @param value Its value.
     * @return Why it is no trailer, or {@code null}.
     */
    public static @Nullable String refusal(final String key, final String value) {
        if (!key.matches(KEY)) {
            return "'" + key + "' is no trailer name: letters, digits and hyphens, at most 64";
        }
        return valueRefusal(key, value);
    }

    private static @Nullable String valueRefusal(final String key, final String value) {
        if (value.isEmpty()
                || value.length() > LONGEST
                || value.chars().anyMatch(c -> c < 0x20 || c > 0x7e || c == '`')
                || value.startsWith(" ")
                || value.endsWith(" ")) {
            return "the value of trailer '"
                    + key
                    + "' is 1 to "
                    + LONGEST
                    + " characters of printable ASCII without a backtick, and no space at its"
                    + " ends";
        }
        return null;
    }
}
