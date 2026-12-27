package org.fuin.porelo.organization.access;

import org.fuin.porelo.organization.OrganizationQuestions.Refused;

/** The refusals of a write an area tells apart by what they say. */
public final class Refusals {

    /** This computer has no Git, or not the ssh-keygen Git checks signatures with. */
    public static final String GIT_MISSING = "git-missing";

    /**
     * How the two refusals begin that a forge's silence about its people gives: the ones a person's
     * token decides, and a shut vault may be why it was not lent.
     */
    public static final String COULD_NOT_JUDGE =
            "the forge could not say enough of its people's keys and owners to ";

    private Refusals() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Says whether a refusal is one the forge's silence about its people gave.
     *
     * @param refused The refusal.
     * @return Whether it is.
     */
    public static boolean couldNotJudge(final Refused refused) {
        return Refused.CANNOT_SAY.equals(refused.reason())
                && String.valueOf(refused.getMessage()).startsWith(COULD_NOT_JUDGE);
    }
}
