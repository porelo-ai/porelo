package org.fuin.porelo.app.project;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.fuin.porelo.app.model.SubtreeSources;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code KeepSubtreeSource} asks.
 *
 * @param checkout A path on this machine, or {@code null}.
 * @param project With no checkout, the project's name.
 * @param repository With no checkout, the repository's name in it.
 * @param directory The subtree's directory.
 * @param address Where it comes from.
 * @param branch The branch it is pulled from, or {@code null} for the address's default one.
 * @param build Where its builds are read, or {@code null} for the project's.
 */
public record KeepSubtreeSourceRequest(
        @Nullable String checkout,
        @Nullable String project,
        @Nullable String repository,
        String directory,
        String address,
        @Nullable String branch,
        SubtreeSources.@Nullable Build build) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     * @throws org.fuin.porelo.app.base.BadRequest For a field that cannot be read, and as {@link
     *     SubtreePlace#named} says.
     */
    public static KeepSubtreeSourceRequest from(final Map<String, Object> fields) {
        final KeepSubtreeSourceRequest request =
                new KeepSubtreeSourceRequest(
                        RequestFields.absent(fields, "checkout"),
                        RequestFields.absent(fields, "project"),
                        RequestFields.absent(fields, "repository"),
                        RequestFields.text(fields, "directory"),
                        RequestFields.text(fields, "address"),
                        RequestFields.absent(fields, "branch"),
                        RequestFields.optionalObject(
                                fields, "build", KeepSubtreeSourceRequest::build));
        request.place();
        return request;
    }

    /**
     * Returns the repository it means.
     *
     * @return The place.
     */
    public SubtreePlace place() {
        return SubtreePlace.named(checkout, project, repository);
    }

    private static SubtreeSources.Build build(final Map<String, Object> source) {
        return new SubtreeSources.Build(
                RequestFields.text(source, "adapter"),
                RequestFields.text(source, "address"),
                RequestFields.absent(source, "api"),
                RequestFields.absent(source, "credential"),
                RequestFields.absent(source, "logs"));
    }

    /** Never an address. */
    @Override
    public String toString() {
        return "KeepSubtreeSourceRequest[directory=" + directory + "]";
    }
}
