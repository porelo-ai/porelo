package org.fuin.porelo.daemon;

import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.app.account.HostKeys;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.model.SubtreeSources;
import org.fuin.porelo.app.project.SubtreePlace;
import org.fuin.porelo.contracts.daemon.common.SourceBuild;
import org.fuin.porelo.contracts.http.InvalidParameter;
import org.jspecify.annotations.Nullable;

/**
 * What the project calls ask beyond the types of their members: what "" and blank stand for, and
 * which value is no host, no address, no place and no choice.
 */
final class ProjectAsked {

    private ProjectAsked() {}

    /**
     * Reads a text where "" means the same as none.
     *
     * @param said What the call sent.
     * @return It, or {@code null} when none or "" was sent; a blank one is handed on.
     */
    static @Nullable String given(final @Nullable String said) {
        return said == null || said.isEmpty() ? null : said;
    }

    /**
     * Reads a text where a blank one means the same as none.
     *
     * @param said What the call sent.
     * @return It, or {@code null} when none or a blank one was sent.
     */
    static @Nullable String filled(final @Nullable String said) {
        return said == null || said.isBlank() ? null : said;
    }

    /**
     * Reads a text that becomes an argument of another program, where one that starts with a dash
     * would be an option: {@code --upload-pack=...} is a command git runs.
     *
     * @param said What the call sent.
     * @param member The member it was sent as.
     * @return It.
     * @throws InvalidParameter For a value that starts with a dash.
     */
    static String argument(final String said, final String member) {
        if (said.startsWith("-")) {
            throw new InvalidParameter(member);
        }
        return said;
    }

    /**
     * Reads the host a call names, on its port, as every answer names it.
     *
     * @param said What the call sent as {@code host}.
     * @return {@code host}, or {@code host:port} off port 22.
     * @throws InvalidParameter For a value that is no host or starts with a dash.
     */
    static String host(final String said) {
        try {
            return HostKeys.Address.of(argument(said, "host")).name();
        } catch (final IllegalArgumentException ex) {
            throw new InvalidParameter("host");
        }
    }

    /**
     * Reads the path in a checkout whose kept addresses are taken over.
     *
     * @param said What the call sent as {@code checkout}.
     * @return The path, or {@code null} when none or a blank one was sent.
     * @throws InvalidParameter For a path that is not absolute.
     */
    static @Nullable Path checkout(final @Nullable String said) {
        final String checkout = filled(said);
        return checkout == null ? null : place(checkout, null, null).checkout();
    }

    /**
     * Reads which repository a call about subtrees means; a blank member is none.
     *
     * @param checkout What the call sent as {@code checkout}.
     * @param project What it sent as {@code project}.
     * @param repository What it sent as {@code repository}.
     * @return The place.
     * @throws InvalidParameter As {@link SubtreePlace#named} refuses it.
     */
    static SubtreePlace place(
            final @Nullable String checkout,
            final @Nullable String project,
            final @Nullable String repository) {
        try {
            return SubtreePlace.named(filled(checkout), filled(project), filled(repository));
        } catch (final BadRequest ex) {
            throw new InvalidParameter(ex.field());
        }
    }

    /**
     * Reads the directories a pull names.
     *
     * @param said What the call sent as {@code directories}.
     * @return They.
     * @throws InvalidParameter When it names none.
     */
    static List<String> directories(final List<String> said) {
        if (said.isEmpty()) {
            throw new InvalidParameter("directories");
        }
        return said;
    }

    /**
     * Reads where a subtree's builds are read; what may be left out is none when blank.
     *
     * @param said What the call sent as {@code build}.
     * @return The source, or {@code null} when none was sent.
     */
    static SubtreeSources.@Nullable Build build(final @Nullable SourceBuild said) {
        return said == null
                ? null
                : new SubtreeSources.Build(
                        said.adapter(),
                        said.address(),
                        filled(said.api()),
                        filled(said.credential()),
                        filled(said.logs()));
    }
}
