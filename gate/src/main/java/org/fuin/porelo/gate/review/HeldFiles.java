package org.fuin.porelo.gate.review;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.Charset;
import java.nio.file.Path;
import java.util.Objects;
import java.util.function.Supplier;
import org.fuin.porelo.gate.GitSubprocess;
import org.fuin.porelo.gate.HeldGit;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;

/**
 * Reads the file a held comment refers to from the mirror its commits are in, on both sides: at the
 * commit its run pinned and at the base kept with it. Git reads under the memory and the time one
 * may take on what a task pushed.
 */
public final class HeldFiles {

    /** How large a side's file may be, in bytes; a larger one is never read. */
    public static final long MOST = 1024L * 1024;

    private final Supplier<GitSubprocess> git;

    private final Charset arguments;

    /**
     * Constructor.
     *
     * @param limits The account's factors for how long Git may take.
     */
    public HeldFiles(final LimitFactors limits) {
        this(() -> HeldGit.reading(limits), MirrorFiles.argumentEncoding());
    }

    /**
     * Constructor with the Git to run, for a test.
     *
     * @param git Answers what runs Git.
     * @param arguments The encoding a program's arguments are given in.
     */
    HeldFiles(final Supplier<GitSubprocess> git, final Charset arguments) {
        this.git = Objects.requireNonNull(git, "what runs Git");
        this.arguments = Objects.requireNonNull(arguments, "arguments");
    }

    /**
     * Reads the file on both sides.
     *
     * @param mirror The mirror of the item's repository.
     * @param commit The item's commit, in full.
     * @param compared What it is compared with, or null when that is not known.
     * @param path The file's path.
     * @return The file.
     */
    public HeldFile read(
            final Path mirror,
            final String commit,
            final @Nullable Compared compared,
            final String path) {
        final MirrorFiles files = new MirrorFiles(mirror, git, arguments);
        final HeldFile.Content after = side(files, commit, path);
        if (compared == null) {
            return new HeldFile(commit, null, HeldFile.Withheld.COMMIT_GONE, after);
        }
        final String base = compared.base();
        return new HeldFile(commit, base, base == null ? null : side(files, base, path), after);
    }

    private static HeldFile.@Nullable Content side(
            final MirrorFiles files, final String commit, final String path) {
        try {
            if (!files.isCommit(commit)) {
                return HeldFile.Withheld.COMMIT_GONE;
            }
            return switch (files.find(commit, path)) {
                case MirrorFiles.Absent _ -> null;
                case MirrorFiles.NotRegular _ -> HeldFile.Withheld.NOT_A_REGULAR_FILE;
                case MirrorFiles.Blob blob ->
                        blob.size() > MOST
                                ? HeldFile.Withheld.TOO_LARGE
                                : new HeldFile.Whole(files.read(blob));
            };
        } catch (CommitNotInMirror ex) {
            return HeldFile.Withheld.COMMIT_GONE;
        } catch (IOException ex) {
            if (HeldGit.exceeded(ex)) {
                return HeldFile.Withheld.TOO_LARGE;
            }
            throw new UncheckedIOException("A held item's file could not be read", ex);
        }
    }
}
