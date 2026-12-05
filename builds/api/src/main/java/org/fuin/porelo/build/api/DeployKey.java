package org.fuin.porelo.build.api;

import java.util.Objects;

/**
 * One deploy key of a repository: a public key, never a secret.
 *
 * @param id The forge's id of the key.
 * @param title Its title.
 * @param key The public key, as the forge holds it.
 * @param readOnly Whether it may only read.
 */
public record DeployKey(String id, String title, String key, boolean readOnly) {

    /**
     * Refuses a key without an id or a key.
     *
     * @param id The id.
     * @param title The title.
     * @param key The public key.
     * @param readOnly Whether it may only read.
     */
    public DeployKey {
        Answers.required(id, "id");
        Objects.requireNonNull(title, "title");
        Answers.required(key, "key");
    }
}
