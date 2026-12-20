package org.fuin.porelo.app;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code Folder} asks.
 *
 * @param path The folder, absolute and normalized, or {@code null} for the account's home.
 * @param hidden Whether folders whose name begins with a dot are listed too; {@code null}: not.
 * @param from How many entries to leave out before the first; {@code null}: none.
 */
public record FolderRequest(
        @Nullable String path, @Nullable Boolean hidden, @Nullable Integer from) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static FolderRequest from(final Map<String, Object> fields) {
        final String path = RequestFields.optionalText(fields, "path");
        final Integer from = RequestFields.optionalInt(fields, "from");
        if (from != null && from < 0) {
            throw new BadRequest("from");
        }
        return new FolderRequest(
                path == null ? null : absolute(path),
                RequestFields.optionalFlag(fields, "hidden"),
                from);
    }

    /** The path of a call's field {@code path}, which has to be absolute. */
    static String absolute(final String named) {
        try {
            final Path path = Path.of(named);
            if (path.isAbsolute()) {
                return path.normalize().toString();
            }
        } catch (final InvalidPathException ex) {
            // Refused as a relative one is.
        }
        throw new BadRequest("path");
    }
}
