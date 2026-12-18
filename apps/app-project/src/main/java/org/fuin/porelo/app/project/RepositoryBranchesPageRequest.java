package org.fuin.porelo.app.project;

import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code RepositoryBranchesPage} asks.
 *
 * @param reading The reading paged.
 * @param from Where the page starts, as sent; whether the reading holds it is the pages' to judge.
 */
public record RepositoryBranchesPageRequest(String reading, long from) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     * @throws BadRequest Naming a reading that is absent, or a position that is no whole number.
     */
    public static RepositoryBranchesPageRequest from(final Map<String, Object> fields) {
        return new RepositoryBranchesPageRequest(
                RequestFields.text(fields, "reading"), RequestFields.number(fields, "from"));
    }
}
