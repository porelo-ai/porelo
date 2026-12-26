package org.fuin.porelo.organization;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * What Porelo asks of the central forge about its accounts and a token: who the keys are of, how a
 * token stands and how far it reaches. How the forge is asked is not said here; an installed forge
 * adapter answers.
 *
 * <p>Whatever the forge answers but a plain yes or no is "cannot say", never a no: a no refuses a
 * person, and a forge being down must not. An account the forge does not know lists no keys, and
 * that is said as an empty, complete list.
 */
public interface ForgeDirectory extends IdentitySource {

    /** The kind of a forge that says who owns an organization only to a token, and got none. */
    String NO_TOKEN = "no token for the organisation's members";

    /** Every kind {@link #cannotSay()} answers: Porelo's own words, never the forge's. */
    Set<String> KINDS =
            Set.of(
                    "no answer",
                    "rate limited",
                    "another status",
                    "an answer that does not read",
                    NO_TOKEN,
                    "the token cannot see the organisation's members");

    /**
     * Public profile fields.
     *
     * @param login The login.
     * @param name The name, if the forge shows one.
     * @param email The address, if the forge shows one.
     */
    record Profile(@Nullable String login, @Nullable String name, @Nullable String email) {}

    /**
     * What the forge says of the configured token, without saying it anywhere.
     *
     * @param state How it stands.
     * @param login Whose it is, when the forge said.
     */
    record TokenAccount(TokenState state, @Nullable String login) {}

    /** How a token stands at the forge. */
    enum TokenState {
        /** No token was configured. */
        NONE,
        /** The forge took it, and says whose it is. */
        ACCEPTED,
        /** The forge refused it. */
        REFUSED,
        /** The forge took it and will not say whose, as for an app's installation token. */
        CANNOT_SAY,
        /** The forge did not answer. */
        NOT_REACHED
    }

    /** How far a token reaches for one thing a move asks of it. */
    enum ReachState {
        /** The forge says the token may. */
        READY,
        /** The forge says the token may not. */
        MISSING,
        /** The forge does not say whether the token may. */
        CANNOT_TELL
    }

    /**
     * One thing a move asks of a token, and how the token stands for it.
     *
     * @param need What the move does with it: {@code members}, {@code administration}, {@code
     *     contents} or {@code workflows}.
     * @param permission The forge's own name for the permission it takes.
     * @param state How the token stands.
     */
    record Reach(String need, String permission, ReachState state) {}

    /**
     * Returns the account the configured token belongs to.
     *
     * @return Its profile; empty without a token or when the forge cannot say.
     */
    Optional<Profile> account();

    /**
     * Asks whose the configured token is, telling refused from not reached.
     *
     * @return The answer.
     */
    TokenAccount tokenAccount();

    /**
     * Asks how far the configured token reaches in an organization, changing nothing.
     *
     * @param organisation The organization.
     * @param repository A repository of it the token should reach.
     * @return One reach per need, in the order members, administration, contents, workflows; none
     *     without a token.
     */
    List<Reach> tokenReach(String organisation, String repository);

    /**
     * Returns a login's public profile.
     *
     * @param login The login.
     * @return The profile; empty when the forge cannot answer.
     */
    Optional<Profile> profile(String login);

    /**
     * Returns the signing keys alone, without authentication keys merged into them.
     *
     * @param login The login.
     * @return The keys; empty when the forge did not say.
     */
    Optional<List<String>> signingKeys(String login);

    /**
     * Returns signing keys as a founding counts them: only those a forge lists for signing.
     *
     * @param login The login.
     * @return The keys, none on a forge that lists none; empty when the forge did not say.
     */
    Optional<List<String>> foundingSigningKeys(String login);

    /**
     * Returns the authentication keys alone.
     *
     * @param login The login.
     * @return The keys; empty when the forge did not say.
     */
    Optional<List<String>> authenticationKeys(String login);
}
