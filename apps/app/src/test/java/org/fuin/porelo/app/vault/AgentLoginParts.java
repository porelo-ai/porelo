package org.fuin.porelo.app.vault;

import org.fuin.porelo.app.base.PoreloContext;

/**
 * Builds a sign-in from given parts for a test in another package; the constructor it calls stays
 * package-private, so main code of another module cannot hand a sign-in a stand-in vault or token
 * endpoint.
 */
public final class AgentLoginParts {

    private AgentLoginParts() {}

    /**
     * Returns a sign-in made of the given parts.
     *
     * @param context The machine.
     * @param parts The parts, fakes in a test.
     * @return The sign-in.
     */
    public static AgentLogin of(final PoreloContext context, final AgentLogin.Parts parts) {
        return new AgentLogin(context, parts);
    }
}
