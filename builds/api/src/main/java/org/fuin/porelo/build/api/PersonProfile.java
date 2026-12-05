package org.fuin.porelo.build.api;

import org.jspecify.annotations.Nullable;

/**
 * A person's public profile at a forge, as the directory service answers it.
 *
 * @param login The person's login.
 * @param name Their name; {@code null} when the forge does not show one.
 * @param email Their e-mail address; {@code null} when the forge does not show one.
 */
public record PersonProfile(String login, @Nullable String name, @Nullable String email) {

    /**
     * Refuses a profile without a login.
     *
     * @param login The login.
     * @param name The name, or {@code null}.
     * @param email The address, or {@code null}.
     */
    public PersonProfile {
        Answers.required(login, "login");
    }
}
