package org.fuin.porelo.ecosystem.api;

/**
 * A repository a task's tool reaches.
 *
 * @param name The name the project declares it under.
 * @param url Its URL inside the task.
 */
public record Repository(String name, String url) {

    /**
     * Constructor.
     *
     * @throws IllegalArgumentException Without a name or URL.
     */
    public Repository {
        if (name.isBlank()) {
            throw new IllegalArgumentException("a repository needs a name");
        }
        if (url.isBlank()) {
            throw new IllegalArgumentException("repository '" + name + "' needs a URL");
        }
    }
}
