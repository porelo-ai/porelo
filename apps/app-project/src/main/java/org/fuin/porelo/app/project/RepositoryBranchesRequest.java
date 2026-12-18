package org.fuin.porelo.app.project;

import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code RepositoryBranches} asks: a repository at an address, or one of a project.
 *
 * @param address The address, or {@code null} for a project's repository.
 * @param project The project, or {@code null} for an address.
 * @param repository The project's repository, set with the project alone.
 * @param search What a branch's name must hold, or {@code null} for every branch.
 * @param reading A reading to search again, or {@code null} for a new one.
 */
public record RepositoryBranchesRequest(
        @Nullable String address,
        @Nullable String project,
        @Nullable String repository,
        @Nullable String search,
        @Nullable String reading) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     * @throws BadRequest Naming a field that is no string, {@code address} when neither or both of
     *     it and a project are given, or {@code repository} when it is not given with a project.
     */
    public static RepositoryBranchesRequest from(final Map<String, Object> fields) {
        final String address = RequestFields.absent(fields, "address");
        final String project = RequestFields.absent(fields, "project");
        final String repository = RequestFields.absent(fields, "repository");
        final String search = RequestFields.absent(fields, "search");
        final String reading = RequestFields.absent(fields, "reading");
        // After every field is read, so that a malformed one is named before a missing one.
        if ((address == null) == (project == null)) {
            throw new BadRequest("address");
        }
        if ((project == null) != (repository == null)) {
            throw new BadRequest("repository");
        }
        return new RepositoryBranchesRequest(address, project, repository, search, reading);
    }
}
