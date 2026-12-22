package org.fuin.porelo.app.project;

import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.model.DefaultProposal;

/** What a person took of a project's proposal, as a call names it. */
public final class ProposalChoice {

    private ProposalChoice() {}

    /**
     * Reads it, spelled exactly as the contract does.
     *
     * @param said What the call sent as {@code choice}.
     * @return The choice.
     * @throws BadRequest Naming {@code choice} for a value that names none.
     */
    public static DefaultProposal.Choice of(final String said) {
        try {
            return DefaultProposal.Choice.valueOf(said);
        } catch (final IllegalArgumentException ex) {
            throw new BadRequest("choice");
        }
    }
}
