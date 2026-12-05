package org.fuin.porelo.build.api;

/**
 * A deploy key added, or the same key found already there.
 *
 * @param id The forge's id of the key.
 * @param added Whether this call added it; {@code false} when it was already there.
 */
public record DeployKeyAdded(String id, boolean added) {

    /**
     * Refuses an answer without an id.
     *
     * @param id The id.
     * @param added Whether this call added it.
     */
    public DeployKeyAdded {
        Answers.required(id, "id");
    }
}
