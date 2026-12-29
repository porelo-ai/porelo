package org.fuin.porelo.ecosystem.api;

/**
 * The kind of project a plugin recognized.
 *
 * @param key Its name for programs, such as {@code java}; plugins that mean the same kind give the
 *     same key.
 * @param name Its name for a person, without the word project, such as "Java".
 */
public record ProjectKind(String key, String name) {

    /**
     * Constructor.
     *
     * @throws IllegalArgumentException Without a key or a name.
     */
    public ProjectKind {
        if (key.isBlank() || name.isBlank()) {
            throw new IllegalArgumentException("a kind of project needs a key and a name");
        }
    }
}
