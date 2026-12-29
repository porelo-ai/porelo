package org.fuin.porelo.ecosystem.api;

/**
 * One value a plugin recognized.
 *
 * @param part What it belongs to.
 * @param key Its name.
 * @param value Its value, "" when {@code unknown}. A credential is named by its id only.
 * @param file Where it is set: relative to the directory for {@link Origin#CHECKOUT}, otherwise to
 *     the home; "" only for {@link Origin#MACHINE}, when the value comes from no file.
 * @param line Its line, 0 when the file has no line for it, and always 0 without a file.
 * @param origin Whose file it is.
 * @param unknown Whether it is set where it cannot be read without running something.
 * @param note What a person should know of it, or "".
 */
public record Finding(
        Part part,
        String key,
        String value,
        String file,
        int line,
        Origin origin,
        boolean unknown,
        String note) {

    /** What a finding belongs to. */
    public enum Part {

        /** What a task's image needs. */
        TOOLS,

        /** What a project's file may declare. */
        RULES,

        /**
         * That the program has a window or pages a person looks at: the key is {@code browser}, the
         * value {@code true} or {@code false}, at most one for each plugin and never unknown.
         */
        VIEW
    }

    /** Whose file a finding comes from. */
    public enum Origin {

        /** The person's own files, under the home. */
        YOURS,

        /** The directory that was asked about. */
        CHECKOUT,

        /**
         * Neither the person nor the checkout wrote it: a parent in a local repository, or the
         * tool's built-in default.
         */
        MACHINE
    }

    /**
     * Constructor.
     *
     * @throws IllegalArgumentException Without a key, with a negative line, without a file where
     *     one is needed, with a file that may not stand so, or with a value that is unknown.
     */
    public Finding {
        if (key.isBlank()) {
            throw new IllegalArgumentException("a finding needs a key");
        }
        if (unknown && !value.isEmpty()) {
            throw new IllegalArgumentException("finding '" + key + "' is unknown and has a value");
        }
        checkPlace("finding '" + key + "'", file, line, origin);
    }

    /** Refuses a place that names no file where one is needed, one outside, or no line. */
    static void checkPlace(
            final String what, final String file, final int line, final Origin origin) {
        if (file.isEmpty() ? origin != Origin.MACHINE : file.isBlank()) {
            throw new IllegalArgumentException(what + " needs a file");
        }
        if (file.startsWith("/") && origin != Origin.MACHINE) {
            throw new IllegalArgumentException(what + " has an absolute file");
        }
        if (java.util.Arrays.asList(file.split("/")).contains("..")) {
            throw new IllegalArgumentException(what + " has a file with ..");
        }
        if (line < 0 || (file.isEmpty() && line != 0)) {
            throw new IllegalArgumentException(what + " has line " + line);
        }
    }
}
