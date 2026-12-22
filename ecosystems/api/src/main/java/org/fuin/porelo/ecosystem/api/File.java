package org.fuin.porelo.ecosystem.api;

/**
 * A settings file for a task.
 *
 * @param path Relative to the task user's home.
 * @param content What it holds.
 * @param ownerOnly Whether only that user may read it.
 */
public record File(String path, String content, boolean ownerOnly) {

    /**
     * Constructor.
     *
     * @throws IllegalArgumentException When the path is no plain one inside the home: this is where
     *     a plugin's answer becomes what Porelo places.
     */
    public File {
        for (final String segment : path.split("/", -1)) {
            if (segment.isBlank() || ".".equals(segment) || "..".equals(segment)) {
                throw new IllegalArgumentException(
                        "'" + path + "' is not a plain path relative to the home");
            }
        }
        if (path.chars()
                .anyMatch(each -> Character.isISOControl(each) || "'\"\\".indexOf(each) >= 0)) {
            throw new IllegalArgumentException(
                    "'" + path + "' holds a quote, a backslash or a control character");
        }
    }
}
