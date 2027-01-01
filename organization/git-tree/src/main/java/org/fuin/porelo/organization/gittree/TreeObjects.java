package org.fuin.porelo.organization.gittree;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.OpenProgram;
import org.fuin.porelo.organization.OrganizationQuestions;
import org.fuin.porelo.vault.CardException;
import org.fuin.porelo.vault.RegistryText;
import org.jspecify.annotations.Nullable;

/**
 * Reads a repository's objects through one {@code git cat-file --batch} kept open, each asked for
 * by its id, and the paths a line of commits changed through one {@code git log}.
 *
 * <p>An answer that is cut, for another object or in another form is refused, never read as a file
 * that is not there or a commit that changed nothing.
 */
final class TreeObjects implements AutoCloseable {

    /** The most bytes of a commit or of one commit's paths that are held. */
    private static final int MOST = 16 * 1024 * 1024;

    private static final Pattern ID = Pattern.compile("[0-9a-f]{40}|[0-9a-f]{64}");

    private static final Pattern FOUND =
            Pattern.compile("([0-9a-f]+) (blob|tree|commit|tag) ([0-9]{1,18})");

    /** The longest first line of an answer: an id, a type and a size. */
    private static final int LONGEST_HEADER = 128;

    /** The part of a tree entry's mode that says what it is, and what it is for a file. */
    private static final int KIND = 0170000;

    private static final int FILE = 0100000;

    private static final int TREE = 0040000;

    private static final int LINK = 0120000;

    private static final int MODULE = 0160000;

    private final CommandRunner runner;

    private final Supplier<Command> batch;

    /** The program, from the first object asked for on. */
    private @Nullable OpenProgram open;

    /**
     * Constructor.
     *
     * @param runner How git runs.
     * @param batch The {@code git cat-file --batch} of the repository.
     */
    TreeObjects(final CommandRunner runner, final Supplier<Command> batch) {
        this.runner = runner;
        this.batch = batch;
    }

    /** An object as git answered it, without its content when that is of no use here. */
    private record Read<T>(String type, Optional<T> content) {}

    /** One entry of a tree. */
    private record Entry(int mode, String id) {}

    /** Reads an object's content, all of its bytes and none after them. */
    private interface Content<T> {
        T read(InputStream in, long size) throws IOException;
    }

    /**
     * Returns a commit as git keeps it.
     *
     * @param commit The commit's id.
     * @return Its bytes.
     * @throws CardException When there is no such commit.
     */
    byte[] commit(final String commit) {
        return read(commit, "commit", MOST, TreeObjects::bytes).orElseThrow(TreeObjects::tooLong);
    }

    /**
     * Returns a file's content.
     *
     * @param id The blob's id.
     * @param most The most bytes it may have.
     * @return Its bytes, or empty when it is longer.
     * @throws CardException When there is no such blob.
     */
    Optional<byte[]> file(final String id, final int most) {
        return read(id, "blob", most, TreeObjects::bytes);
    }

    /**
     * Returns the blob a regular file at a path is.
     *
     * @param commit The commit's id.
     * @param path The path.
     * @return The blob's id, or empty when the commit has no such path.
     * @throws CardException When the path holds anything but a regular file.
     */
    Optional<String> at(final String commit, final String path) {
        final byte[] raw = commit(commit);
        final int end = 5 + commit.length();
        final String first =
                new String(raw, 0, Math.min(raw.length, end + 1), StandardCharsets.ISO_8859_1);
        if (!first.startsWith("tree ")
                || first.length() != end + 1
                || first.charAt(end) != '\n'
                || !ID.matcher(first.substring(5, end)).matches()) {
            throw refused("a commit that names no tree");
        }
        final Entry entry = find(first.substring(5, end), path.split("/", -1), 0);
        if (entry == null) {
            return Optional.empty();
        }
        if ((entry.mode() & KIND) != FILE) {
            throw new CardException("expected a regular file, not " + kind(entry.mode()));
        }
        return Optional.of(entry.id());
    }

    private static String kind(final int mode) {
        return switch (mode & KIND) {
            case TREE -> "a folder";
            case LINK -> "a symbolic link";
            case MODULE -> "a submodule";
            default -> "an entry of another kind";
        };
    }

    /**
     * The first entry at the path, looking into every folder of a name listed twice, as git does.
     */
    private @Nullable Entry find(final String tree, final String[] path, final int depth) {
        final byte[] name = path[depth].getBytes(StandardCharsets.UTF_8);
        final List<Entry> named =
                read(
                                tree,
                                "tree",
                                Long.MAX_VALUE,
                                (in, size) -> entries(in, size, name, tree.length() / 2))
                        .orElseThrow();
        for (final Entry entry : named) {
            if (depth == path.length - 1) {
                return entry;
            }
            if ((entry.mode() & KIND) == TREE) {
                final Entry found = find(entry.id(), path, depth + 1);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /**
     * The entries of a name in a folder, picked out while git writes it: a folder may be of any
     * size, and whoever may push could otherwise stop every read with a huge one.
     */
    private static List<Entry> entries(
            final InputStream in, final long size, final byte[] wanted, final int idLength)
            throws IOException {
        final List<Entry> entries = new ArrayList<>();
        long left = size;
        while (left > 0) {
            int mode = 0;
            int digits = 0;
            int read = in.read();
            left--;
            while (left > 0 && read >= '0' && read <= '7' && digits < 6) {
                mode = mode * 8 + read - '0';
                digits++;
                read = in.read();
                left--;
            }
            if (digits == 0 || read != ' ') {
                throw new IOException("a folder with an entry of another form");
            }
            int length = 0;
            boolean same = true;
            for (read = -1; left > 0 && read != 0; ) {
                read = in.read();
                left--;
                if (read > 0) {
                    same &= length < wanted.length && wanted[length] == (byte) read;
                    length = Math.min(length, wanted.length) + 1;
                } else if (read == -1) {
                    throw new EOFException("git's answer ends within a folder");
                }
            }
            if (length == 0 || left < idLength) {
                throw new IOException("a folder that ends within an entry");
            }
            final byte[] id = in.readNBytes(idLength);
            left -= idLength;
            if (id.length < idLength) {
                throw new EOFException("git's answer ends within a folder");
            }
            if (same && length == wanted.length) {
                entries.add(new Entry(mode, HexFormat.of().formatHex(id)));
            }
        }
        return entries;
    }

    private static byte[] bytes(final InputStream in, final long size) throws IOException {
        final byte[] content = in.readNBytes(Math.toIntExact(size));
        if (content.length < size) {
            throw new EOFException("git's answer ends within an object");
        }
        return content;
    }

    /** What an object of this type holds, or empty when it is longer than allowed. */
    private <T> Optional<T> read(
            final String id, final String type, final long most, final Content<T> content) {
        // An id alone is asked for: another word could hold a line of its own.
        if (!ID.matcher(id).matches()) {
            throw new CardException("cannot read the organization's history: no object's id");
        }
        final Optional<Read<T>> answer;
        try {
            answer =
                    asked(
                            program(),
                            (id + "\n").getBytes(StandardCharsets.US_ASCII),
                            in -> answer(in, id, type, most, content));
        } catch (final RuntimeException ex) {
            // The program ended with its failed answer.
            close();
            throw ex;
        }
        final Read<T> read =
                answer.orElseThrow(
                        () ->
                                new CardException(
                                        "cannot read the organization's history: "
                                                + id
                                                + " is missing"));
        if (read.content().isEmpty()) {
            // What is left of it is not read, so the next object needs another program.
            close();
        }
        if (!read.type().equals(type)) {
            throw new CardException(
                    "cannot read the organization's history: " + id + " is no " + type);
        }
        return read.content();
    }

    private OpenProgram program() {
        OpenProgram program = open;
        if (program == null) {
            program = runner.open(batch.get());
            open = program;
        }
        return program;
    }

    /** Reads one object's answer, or empty when git has no such object. */
    private static <T> Optional<Read<T>> answer(
            final InputStream in,
            final String id,
            final String type,
            final long most,
            final Content<T> content)
            throws IOException {
        final String header = header(in);
        if (header.equals(id + " missing")) {
            return Optional.empty();
        }
        final Matcher found = FOUND.matcher(header);
        if (!found.matches() || !found.group(1).equals(id)) {
            throw new IOException("git answered for another object than the one asked for");
        }
        final long size = Long.parseLong(found.group(3));
        if (size > most || !found.group(2).equals(type)) {
            return Optional.of(new Read<>(found.group(2), Optional.empty()));
        }
        final T read = content.read(in, size);
        final int end = in.read();
        if (end == -1) {
            throw new EOFException("git's answer ends within an object");
        }
        if (end != '\n') {
            throw new IOException("git's answer is longer than the size it names");
        }
        return Optional.of(new Read<>(type, Optional.of(read)));
    }

    private static String header(final InputStream in) throws IOException {
        final StringBuilder header = new StringBuilder();
        for (int read = in.read(); read != '\n'; read = in.read()) {
            if (read == -1) {
                throw new EOFException("git ended before it answered");
            }
            if (header.length() == LONGEST_HEADER) {
                throw new IOException("git answered in another form");
            }
            header.append((char) read);
        }
        return header.toString();
    }

    /**
     * Returns the paths each commit of a line changed against its first parent.
     *
     * @param runner How git runs.
     * @param log The {@code git log} that writes a line, oldest first, in the form of {@link
     *     #FORMAT}.
     * @param line The commits it must name, each with its first parent, "" for the founding one.
     * @param wanted Which paths are kept.
     * @return Each commit's wanted paths, in git's order.
     * @throws OrganizationQuestions.Refused When git named the line otherwise or not whole.
     */
    static Map<String, List<String>> changed(
            final CommandRunner runner,
            final Command log,
            final List<Map.Entry<String, String>> line,
            final Predicate<String> wanted) {
        try (OpenProgram program = runner.open(log)) {
            final Map<String, List<String>> changed =
                    asked(program, new byte[0], in -> paths(in, line, wanted));
            try {
                program.finish().orFail();
            } catch (final CommandException ex) {
                throw heard(ex);
            }
            return changed;
        }
    }

    /**
     * What {@code git log -z --name-only} is told to write of a commit: a NUL, the commit, its
     * parents and a NUL. Git adds a NUL, and for a commit that changed something a line's end and
     * each path with a NUL after it. No path is empty, so a NUL in a path's place begins a commit,
     * whatever a path says.
     */
    static final String FORMAT = "--format=%x00%H %P%x00";

    private static Map<String, List<String>> paths(
            final InputStream in,
            final List<Map.Entry<String, String>> line,
            final Predicate<String> wanted)
            throws IOException {
        final Map<String, List<String>> changed = new LinkedHashMap<>();
        // The same few files change again and again, so each path's text is held once.
        final Map<String, String> known = new HashMap<>();
        int next = in.read();
        for (final Map.Entry<String, String> commit : line) {
            if (next == -1) {
                throw new EOFException("git left out a commit of the line");
            }
            final String[] named = next == 0 ? word(in, in.read()).split(" ", 3) : new String[0];
            if (named.length < 2
                    || !named[0].equals(commit.getKey())
                    || !named[1].equals(commit.getValue())
                    || in.read() != 0) {
                throw new IOException("git named another commit than the line holds");
            }
            final List<String> paths = new ArrayList<>();
            long kept = 0;
            next = in.read();
            if (next == '\n') {
                next = in.read();
                if (next < 1) {
                    throw new IOException("git named no path where one must stand");
                }
                while (next > 0) {
                    final String path = word(in, next);
                    if (wanted.test(path)) {
                        kept += path.length();
                        if (kept > MOST) {
                            throw tooLong();
                        }
                        paths.add(known.computeIfAbsent(path, each -> each));
                    }
                    next = in.read();
                }
            }
            changed.put(commit.getKey(), List.copyOf(paths));
        }
        if (next != -1) {
            throw new IOException("git named more commits than the line holds");
        }
        return changed;
    }

    /** Reads up to the next NUL, from a byte already read on. */
    private static String word(final InputStream in, final int first) throws IOException {
        final ByteArrayOutputStream word = new ByteArrayOutputStream();
        for (int read = first; read != 0; read = in.read()) {
            if (read == -1) {
                throw new EOFException("git's answer ends within a name");
            }
            if (word.size() == MOST) {
                throw tooLong();
            }
            word.write(read);
        }
        return word.toString(StandardCharsets.UTF_8);
    }

    private static <T> T asked(
            final OpenProgram program, final byte[] question, final OpenProgram.Answer<T> answer) {
        try {
            return program.ask(question, answer);
        } catch (final CommandException ex) {
            throw heard(ex);
        }
    }

    /** A git that ran out of time or memory stays what it is; any other failure is a refusal. */
    private static RuntimeException heard(final CommandException ex) {
        if (ex.timedOut() || ex.cancelled() || ex.outOfMemory()) {
            return ex;
        }
        final String said = ex.standardError().strip();
        final Throwable cause = ex.getCause();
        return refused(
                RegistryText.printable(
                        !said.isEmpty()
                                ? said
                                : cause == null
                                        ? "git failed"
                                        : String.valueOf(cause.getMessage())));
    }

    private static OrganizationQuestions.Refused refused(final String why) {
        return new OrganizationQuestions.Refused(
                OrganizationQuestions.Refused.CANNOT_SAY,
                "the organization's history cannot be read whole: " + why,
                null);
    }

    private static OrganizationQuestions.Refused tooLong() {
        return new OrganizationQuestions.Refused(
                OrganizationQuestions.Refused.CANNOT_SAY,
                "the organization's history is too long to read whole",
                null);
    }

    @Override
    public void close() {
        final OpenProgram program = open;
        open = null;
        if (program != null) {
            program.close();
        }
    }
}
