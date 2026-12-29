package org.fuin.porelo.app;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Removes a folder of this account with all it holds.
 *
 * <p>Every step is taken from a folder that is open already, so that no name on the way can be
 * turned into a link meanwhile: a link goes itself, and what it points to stays. A folder of
 * another account stops the removal.
 */
final class OwnFolder {

    private OwnFolder() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Removes the folder. It is renamed first, in one step: a removal that breaks off leaves no
     * half of it under its own name, and the next one takes the rest.
     *
     * @param folder The folder.
     * @param owner Who has to own it and every folder in it.
     * @return Whether anything of it was there.
     * @throws IOException When it is a link or no folder, a folder in it is another account's, or
     *     something cannot be removed.
     */
    static boolean remove(final Path folder, final UserPrincipal owner) throws IOException {
        final Path parent =
                java.util.Objects.requireNonNull(folder.getParent(), "the folder has a parent");
        final Path name = folder.getFileName();
        final Path aside = Path.of("." + name + "-taken-off");
        if (!Files.isDirectory(parent)) {
            return false;
        }
        try (DirectoryStream<Path> open = Files.newDirectoryStream(parent)) {
            if (!(open instanceof SecureDirectoryStream<Path> secure)) {
                throw new IOException(
                        parent + " cannot be opened so that a removal is bound to it");
            }
            final boolean left = isOwn(secure, aside, parent, owner);
            if (left) {
                removeTree(secure, aside, parent, owner);
            }
            if (!isOwn(secure, name, parent, owner)) {
                return left;
            }
            secure.move(name, secure, aside);
            removeTree(secure, aside, parent, owner);
            return true;
        }
    }

    private static boolean isOwn(
            final SecureDirectoryStream<Path> parent,
            final Path name,
            final Path shown,
            final UserPrincipal owner)
            throws IOException {
        final PosixFileAttributes found;
        try {
            found = view(parent, name).readAttributes();
        } catch (final NoSuchFileException ex) {
            return false;
        }
        if (!found.isDirectory()) {
            throw new IOException(shown.resolve(name) + " is a link or no folder");
        }
        if (!found.owner().equals(owner)) {
            throw new IOException(shown.resolve(name) + " belongs to another account");
        }
        return true;
    }

    private static void removeTree(
            final SecureDirectoryStream<Path> parent,
            final Path name,
            final Path shown,
            final UserPrincipal owner)
            throws IOException {
        final Path here = shown.resolve(name);
        try (SecureDirectoryStream<Path> folder =
                parent.newDirectoryStream(name, LinkOption.NOFOLLOW_LINKS)) {
            writable(folder);
            // Every name before any goes: a folder read while its entries go may skip some.
            final List<Path> entries = new ArrayList<>();
            for (final Path entry : folder) {
                entries.add(entry.getFileName());
            }
            for (final Path entry : entries) {
                if (view(folder, entry).readAttributes().isDirectory()) {
                    isOwn(folder, entry, here, owner);
                    removeTree(folder, entry, here, owner);
                } else {
                    folder.deleteFile(entry);
                }
            }
        }
        parent.deleteDirectory(name);
    }

    /** What a task was given to read alone lies in folders without the right to write. */
    private static void writable(final SecureDirectoryStream<Path> folder) throws IOException {
        final PosixFileAttributeView view =
                folder.getFileAttributeView(PosixFileAttributeView.class);
        final Set<PosixFilePermission> all = PosixFilePermissions.fromString("rwx------");
        if (!view.readAttributes().permissions().containsAll(all)) {
            view.setPermissions(all);
        }
    }

    private static PosixFileAttributeView view(
            final SecureDirectoryStream<Path> folder, final Path name) {
        return folder.getFileAttributeView(
                name, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
    }
}
