package org.fuin.porelo.gate.review;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;
import org.fuin.porelo.gate.GitSubprocess;
import org.fuin.porelo.gate.HeldGit;
import org.fuin.porelo.wire.LimitFactors;

/**
 * Checks a comment against the exact Git tree of its side's commit: the waiting commit for the new
 * side, its base for the old. Its fields are judged first by {@link CommentFields}, so a path that
 * breaks a rule never reaches Git; a reply is judged by its text alone.
 *
 * <p>The anchor's path must name a regular blob ({@code 100644} or {@code 100755}) holding text,
 * and its lines must be in that blob. A link, at the path or at any directory above it, is refused
 * by name and never followed; its target is never read. The tree is walked one directory at a time
 * by the object ids Git lists, asking for one name at a time as a literal pathspec and comparing
 * each listed name byte for byte, so no pathspec magic, no {@code <commit>:<path>} and no name
 * holding a slash in a crafted tree can lead elsewhere. A listing is read one entry at a time and
 * never held whole, however wide the tree. A blob's size is read from the listing first, and one
 * over {@link #MAX_BLOB_BYTES} is never read. Git reads under the memory and the time one may take
 * on what a task pushed, and an anchor it cannot read within them is refused as too large.
 *
 * <p>Lines are counted as Git's diff counts them: only a line feed ends a line, a carriage return
 * before it belongs to the line, and a last line without a line feed is a line.
 *
 * <p>Whether a producer may write into a thread is not judged here, but where the item is taken in.
 * A Git that cannot be run or read fails loudly, never as a refusal of the item.
 */
public final class ReviewAnchors implements CommentCheck {

    /** How large a blob may be before it is refused unread. */
    public static final long MAX_BLOB_BYTES = 10L * 1024 * 1024;

    private final Function<Push, Path> mirrors;

    private final Supplier<GitSubprocess> git;

    /** The encoding a program's arguments are given in. */
    private final Charset arguments;

    /**
     * Constructor with the default limits.
     *
     * @param mirrors Answers the mirror that holds a push's commits.
     */
    public ReviewAnchors(final Function<Push, Path> mirrors) {
        this(mirrors, LimitFactors.DEFAULT);
    }

    /**
     * Constructor.
     *
     * @param mirrors Answers the mirror that holds a push's commits.
     * @param limits The account's factors for how long Git may take.
     */
    public ReviewAnchors(final Function<Push, Path> mirrors, final LimitFactors limits) {
        this(mirrors, () -> HeldGit.reading(limits), MirrorFiles.argumentEncoding());
    }

    /**
     * Constructor with the Git to run, for a test that records what is asked of it.
     *
     * @param mirrors Answers the mirror that holds a push's commits.
     * @param git Answers what runs Git, asked for each check.
     * @param arguments The encoding a program's arguments are given in.
     */
    ReviewAnchors(
            final Function<Push, Path> mirrors,
            final Supplier<GitSubprocess> git,
            final Charset arguments) {
        this.mirrors = Objects.requireNonNull(mirrors, "mirrors");
        this.git = Objects.requireNonNull(git, "git");
        this.arguments = Objects.requireNonNull(arguments, "arguments");
    }

    /** Answers what runs Git. */
    GitSubprocess git() {
        return git.get();
    }

    @Override
    public Optional<ReviewRefusal> check(final Push push, final ReviewItem item) {
        final Optional<ReviewRefusal> fields = CommentFields.check(item);
        if (fields.isPresent()) {
            return fields;
        }
        return switch (item) {
            case ReviewComment comment -> anchor(push, comment.anchor());
            case ReviewReply reply -> Optional.empty();
            case ForgeReply reply -> Optional.empty();
            case ThreadResolve resolve -> Optional.empty();
        };
    }

    private Optional<ReviewRefusal> anchor(final Push push, final Anchor anchor) {
        return switch (anchor) {
            case LineAnchor line -> lineAnchor(push, line);
        };
    }

    private Optional<ReviewRefusal> lineAnchor(final Push push, final LineAnchor anchor) {
        final String commit = anchor.side() == Side.NEW ? push.head() : push.base();
        if (commit == null) {
            return refused(ReviewError.ANCHOR_OUTSIDE_BLOB, "no base");
        }
        final MirrorFiles files = new MirrorFiles(mirrors.apply(push), git, arguments);
        try {
            return switch (files.find(commit, anchor.path())) {
                case MirrorFiles.Absent _ ->
                        refused(ReviewError.ANCHOR_OUTSIDE_BLOB, "no such path");
                case MirrorFiles.NotRegular not ->
                        refused(ReviewError.NOT_A_REGULAR_FILE, not.what());
                case MirrorFiles.Blob blob -> blob(files, blob, anchor);
            };
        } catch (IOException ex) {
            if (HeldGit.exceeded(ex)) {
                return refused(ReviewError.TOO_LARGE, "git's memory or time");
            }
            throw new UncheckedIOException("The side's tree could not be read", ex);
        }
    }

    private static Optional<ReviewRefusal> blob(
            final MirrorFiles files, final MirrorFiles.Blob blob, final LineAnchor anchor)
            throws IOException {
        if (blob.size() > MAX_BLOB_BYTES) {
            return refused(ReviewError.TOO_LARGE, "blob 10 MiB");
        }
        final byte[] content = files.read(blob);
        if (!text(content)) {
            return refused(ReviewError.NOT_A_REGULAR_FILE, "binary");
        }
        if (anchor.endLine() > lines(content)) {
            return refused(ReviewError.ANCHOR_OUTSIDE_BLOB, "past the end");
        }
        return Optional.empty();
    }

    /** Whether a blob is text: no NUL byte, and valid UTF-8. */
    private static boolean text(final byte[] content) {
        for (final byte each : content) {
            if (each == 0) {
                return false;
            }
        }
        try {
            StandardCharsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(content));
            return true;
        } catch (CharacterCodingException ex) {
            return false;
        }
    }

    /** Counts lines as Git's diff does: line feeds, and a last line without one. */
    private static long lines(final byte[] content) {
        long lines = 0;
        for (final byte each : content) {
            if (each == '\n') {
                lines++;
            }
        }
        if (content.length > 0 && content[content.length - 1] != '\n') {
            lines++;
        }
        return lines;
    }

    private static Optional<ReviewRefusal> refused(final ReviewError error, final String detail) {
        return Optional.of(new ReviewRefusal(error, detail));
    }
}
