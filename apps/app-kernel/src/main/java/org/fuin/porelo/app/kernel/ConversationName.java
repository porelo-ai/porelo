package org.fuin.porelo.app.kernel;

import java.util.regex.Pattern;

/**
 * The name of a conversation within its project, which a start puts its task into: the one rule
 * every entrance checks it by, before a transport is handed it.
 */
public final class ConversationName {

    /** What a name is: a lower-case letter, then up to 47 lower-case letters, digits or hyphens. */
    public static final Pattern PATTERN = Pattern.compile("[a-z][a-z0-9-]{0,47}");

    private ConversationName() {}

    /**
     * Refuses a name that is no conversation's.
     *
     * @param name The name as given.
     * @throws IllegalArgumentException Saying what a name may be, without repeating the one given,
     *     which may hold anything.
     */
    public static void check(final String name) {
        if (!PATTERN.matcher(name).matches()) {
            throw new IllegalArgumentException(
                    "a conversation's name starts with a lower-case letter and holds at most 48"
                            + " characters, each a lower-case letter, a digit or a hyphen");
        }
    }
}
