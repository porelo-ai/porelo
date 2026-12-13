package org.fuin.porelo.app.gate;

import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code PullRequestsPage} asks.
 *
 * @param project The project's name; "" when the call sent no string.
 * @param reading The reading paged; "" when the call sent no string.
 * @param from Where the page starts, as sent; whether the reading holds it is the pages' to judge.
 */
public record PullRequestsPageRequest(String project, String reading, long from) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     * @throws BadRequest Naming a position that is absent or no whole number.
     */
    public static PullRequestsPageRequest from(final Map<String, Object> fields) {
        return new PullRequestsPageRequest(
                RequestFields.text(fields, "project"),
                RequestFields.text(fields, "reading"),
                RequestFields.number(fields, "from"));
    }
}
