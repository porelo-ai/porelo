package org.fuin.porelo.app.task;

import org.jspecify.annotations.Nullable;

/**
 * A repository a start names for a checkout that is not made yet.
 *
 * @param address Its address, or with a project its name there.
 * @param branch Its branch, or {@code null} for its default one.
 * @param directory The directory it is to have, or {@code null} for its own name.
 */
public record ChosenSource(String address, @Nullable String branch, @Nullable String directory) {

    /** Never the address, which can name a private repository. */
    @Override
    public String toString() {
        return "ChosenSource[" + directory + "]";
    }
}
