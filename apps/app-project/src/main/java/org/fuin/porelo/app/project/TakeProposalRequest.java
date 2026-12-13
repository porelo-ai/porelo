package org.fuin.porelo.app.project;

import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.fuin.porelo.app.model.DefaultProposal;

/**
 * What a call of {@code TakeProposal} asks.
 *
 * @param project The project's name; "" when the call named none.
 * @param repository The repository the proposal is for; "" when the call named none.
 * @param choice What the person took, by the name of a {@link DefaultProposal.Choice}.
 */
public record TakeProposalRequest(String project, String repository, String choice) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     * @throws BadRequest For a choice that names none.
     */
    public static TakeProposalRequest from(final Map<String, Object> fields) {
        final String choice = RequestFields.text(fields, "choice");
        try {
            DefaultProposal.Choice.valueOf(choice);
        } catch (final IllegalArgumentException ex) {
            throw new BadRequest("choice");
        }
        return new TakeProposalRequest(
                RequestFields.text(fields, "project"),
                RequestFields.text(fields, "repository"),
                choice);
    }

    /**
     * What the person took.
     *
     * @return The choice.
     * @throws IllegalArgumentException For a record not read from a call, whose choice names none.
     */
    public DefaultProposal.Choice chosen() {
        return DefaultProposal.Choice.valueOf(choice);
    }
}
