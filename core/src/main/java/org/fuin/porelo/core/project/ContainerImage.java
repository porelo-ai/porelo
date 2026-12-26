package org.fuin.porelo.core.project;

import java.util.regex.Pattern;

/**
 * A full reference to a container image a build in a task may start: a name with a tag, a digest or
 * both, as a container runtime reads it.
 *
 * <p>The form is closed, so no reference can be read as an option, a pattern or two words.
 */
public final class ContainerImage {

    /** The most characters a reference has; a longer one is refused before it is matched. */
    private static final int MOST = 512;

    private static final String LABEL = "[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?";

    private static final String REGISTRY =
            "(?:" + LABEL + "(?:\\." + LABEL + ")*(?::[0-9]{1,5})?/)?";

    private static final String PART = "[a-z0-9]+(?:(?:\\.|__?|-+)[a-z0-9]+)*";

    private static final String NAME = REGISTRY + PART + "(?:/" + PART + ")*";

    private static final String TAG = ":[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}";

    private static final String DIGEST = "@sha256:[0-9a-f]{64}";

    private static final Pattern BARE = Pattern.compile(NAME);

    private static final Pattern FULL =
            Pattern.compile(NAME + "(?:" + TAG + "(?:" + DIGEST + ")?|" + DIGEST + ")");

    private ContainerImage() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Returns whether a text is a full reference.
     *
     * @param text The text as written.
     * @return {@code true} for a name with a tag, a digest or both.
     */
    public static boolean isReference(final String text) {
        return text.length() <= MOST && FULL.matcher(text).matches();
    }

    /**
     * Returns the full reference a build asks for by a text: a name with neither tag nor digest is
     * what a runtime reads as its tag {@code latest}.
     *
     * @param text The text as the build's file writes it.
     * @return The reference, or the text unchanged when it is no image's name.
     */
    public static String full(final String text) {
        return text.length() <= MOST && BARE.matcher(text).matches() ? text + ":latest" : text;
    }
}
