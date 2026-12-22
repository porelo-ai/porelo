package org.fuin.porelo.app;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.contracts.daemon.machine.CheckoutRequest;
import org.fuin.porelo.contracts.daemon.machine.FolderRequest;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code Folder} asks, held to what a list can be made of.
 *
 * @param path The folder, absolute and normalized, or {@code null} for the account's home.
 * @param hidden Whether folders whose name begins with a dot are listed too.
 * @param from How many entries to leave out before the first.
 */
public record FolderAsk(@Nullable Path path, boolean hidden, int from) {

    /**
     * Reads a call.
     *
     * @param request What the call carried.
     * @return What it asks.
     * @throws BadRequest For a path that is not absolute, or a start no list has.
     */
    public static FolderAsk of(final FolderRequest request) {
        final Long from = request.from();
        if (from != null && (from < 0 || from > Integer.MAX_VALUE)) {
            throw new BadRequest("from");
        }
        final String path = request.path();
        return new FolderAsk(
                path == null ? null : absolute(path),
                Boolean.TRUE.equals(request.hidden()),
                from == null ? 0 : from.intValue());
    }

    /**
     * Reads the folder a call of {@code Checkout} names.
     *
     * @param request What the call carried.
     * @return It, absolute and normalized.
     * @throws BadRequest For a path that is not absolute.
     */
    public static Path checkout(final CheckoutRequest request) {
        return absolute(request.path());
    }

    private static Path absolute(final String named) {
        try {
            final Path path = Path.of(named);
            if (path.isAbsolute()) {
                return path.normalize();
            }
        } catch (final InvalidPathException ex) {
            // Refused as a relative one is.
        }
        throw new BadRequest("path");
    }
}
