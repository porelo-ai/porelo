package org.fuin.porelo.build.api;

/** The account a forge says a lent token acts as. */
public record ReviewAccount(String id, String login) {
    /** Refuses an answer that cannot identify an account. */
    public ReviewAccount {
        if (id.isBlank()
                || login.isBlank()
                || id.chars().anyMatch(Character::isISOControl)
                || login.chars().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("account needs an id and login");
    }
}
