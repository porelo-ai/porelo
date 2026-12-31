package org.fuin.porelo.app.task;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.app.taskstate.HostDirectories;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.daemon.taskfiles.FolderReason;
import org.fuin.porelo.contracts.daemon.taskfiles.TaskFileEntry;
import org.fuin.porelo.core.hardening.RootedFiles;
import org.jspecify.annotations.Nullable;

/**
 * Lists one folder of a task whose files are on this machine for the moment. The task fills them
 * and changes them meanwhile, so each lookup is one of {@link RootedFiles}, which no link leaves.
 */
final class TaskFolder {

    /** The most entries of one answer. */
    static final int PAGE = 1000;

    /** The most names read in one folder. */
    static final int MOST_NAMES = 100_000;

    /** The most bytes of JSON the entries of one answer take, well below what an answer may. */
    static final int MOST_BYTES = 3 * 1024 * 1024;

    /** By the name as it is shown, and by its bytes where two are shown alike. */
    private static final Comparator<Name> ORDER =
            Comparator.comparing(Name::shown, String.CASE_INSENSITIVE_ORDER)
                    .thenComparing(Name::shown)
                    .thenComparing(Name::raw);

    private TaskFolder() {}

    /**
     * What is asked.
     *
     * @param id What the runtime knows the container by.
     * @param path The folder, absolute and without {@code .} or {@code ..}.
     * @param hidden Whether names that begin with a dot are listed.
     * @param after The bytes of the name the entries come after, one character for each, or {@code
     *     null} for the first ones.
     * @param covered The places at which the task has something else than is found here.
     * @param mounted The directory of this machine a person had mounted, or {@code null} for none.
     * @param limit How long it may take.
     */
    record Question(
            String id,
            String path,
            boolean hidden,
            @Nullable String after,
            List<String> covered,
            HostDirectories.@Nullable Standing mounted,
            Duration limit) {

        /** Copies the list. */
        Question {
            covered = List.copyOf(covered);
        }

        String json() {
            final Map<String, @Nullable Object> all = new LinkedHashMap<>();
            all.put("id", id);
            all.put("path", path);
            all.put("hidden", hidden);
            all.put("after", after);
            all.put("covered", covered);
            all.put("mounted", mounted == null ? null : mounted.asMap());
            all.put("limit", limit.toMillis());
            return Json.write(all);
        }

        /**
         * Reads one.
         *
         * @param json What {@link #json} wrote.
         * @return The question.
         * @throws IOException When it is none.
         */
        static Question read(final String json) throws IOException {
            if (Json.parse(json) instanceof Map<?, ?> all
                    && all.get("id") instanceof String id
                    && all.get("path") instanceof String path
                    && all.get("hidden") instanceof Boolean hidden
                    && all.get("covered") instanceof List<?> covered
                    && all.get("limit") instanceof Number limit) {
                return new Question(
                        id,
                        path,
                        hidden,
                        all.get("after") instanceof String after ? after : null,
                        covered.stream().map(String::valueOf).toList(),
                        all.get("mounted") instanceof Map<?, ?> mounted
                                ? HostDirectories.Standing.read(mounted)
                                : null,
                        Duration.ofMillis(limit.longValue()));
            }
            throw new IOException("the question for a folder cannot be read");
        }
    }

    /**
     * What is answered.
     *
     * @param refused Why the folder is not read, a word of {@link FolderReason}, or {@code null}.
     * @param entries What is in it.
     * @param after The name to go on after, as in the question, or {@code null} at the end.
     */
    record Answer(@Nullable String refused, List<TaskFileEntry> entries, @Nullable String after) {

        /** Copies the list. */
        Answer {
            entries = List.copyOf(entries);
        }

        private static Answer refusing(final String reason) {
            return new Answer(reason, List.of(), null);
        }

        String json() {
            final Map<String, @Nullable Object> all = new LinkedHashMap<>();
            all.put("refused", refused);
            all.put("entries", entries.stream().map(TaskFileEntry::toDocument).toList());
            all.put("after", after);
            return Json.write(all);
        }

        /**
         * Reads one.
         *
         * @param json What {@link #json} wrote.
         * @return The answer.
         * @throws IOException When it is none.
         */
        static Answer read(final String json) throws IOException {
            final Object read;
            try {
                read = Json.parse(json);
            } catch (final RuntimeException ex) {
                throw new IOException("the answer for a folder cannot be read", ex);
            }
            if (!(read instanceof Map<?, ?> all && all.get("entries") instanceof List<?> given)) {
                throw new IOException("the answer for a folder cannot be read");
            }
            final List<TaskFileEntry> entries = new ArrayList<>();
            for (final Object each : given) {
                entries.add(TaskFileEntry.read(each).orThrow());
            }
            return new Answer(
                    all.get("refused") instanceof String refused ? refused : null,
                    entries,
                    all.get("after") instanceof String after ? after : null);
        }
    }

    /** A name: its bytes, one character for each, and how it is shown. */
    private record Name(String raw, String shown, boolean exact) {

        static Name of(final String raw) {
            final byte[] bytes = raw.getBytes(StandardCharsets.ISO_8859_1);
            boolean exact = true;
            String text;
            try {
                text =
                        StandardCharsets.UTF_8
                                .newDecoder()
                                .decode(ByteBuffer.wrap(bytes))
                                .toString();
            } catch (final CharacterCodingException ex) {
                text = new String(bytes, StandardCharsets.UTF_8);
                exact = false;
            }
            final String shown = TaskPathText.shown(text);
            return new Name(raw, shown, exact && shown.equals(text));
        }
    }

    /**
     * Lists a folder.
     *
     * @param question What is asked.
     * @param root The folder of this machine that is the container's root.
     * @return The answer.
     * @throws IOException When it cannot be read, holds too many names or takes too long; the
     *     message says which.
     */
    static Answer list(final Question question, final Path root) throws IOException {
        final long until = System.nanoTime() + question.limit().toNanos();
        try (RootedFiles files = RootedFiles.in(root)) {
            final Set<String> covered = covered(files, question.covered());
            stand(files, question.mounted(), covered);
            final RootedFiles.Place folder;
            try {
                folder = files.find(raw(question.path()), covered::contains);
            } catch (final RootedFiles.NotThere ex) {
                return Answer.refusing(FolderReason.NOT_THERE);
            } catch (final RootedFiles.NoAccess ex) {
                return Answer.refusing(FolderReason.NO_ACCESS);
            }
            if (folder.kind() != RootedFiles.Kind.FOLDER) {
                return Answer.refusing(FolderReason.NO_FOLDER);
            }
            if (covered.contains(folder.path())) {
                return Answer.refusing(FolderReason.NO_ACCESS);
            }
            final List<Name> names;
            try {
                names = names(files, folder.path(), question, until);
            } catch (final RootedFiles.NotThere ex) {
                return Answer.refusing(FolderReason.NOT_THERE);
            } catch (final RootedFiles.NoAccess ex) {
                return Answer.refusing(FolderReason.NO_ACCESS);
            }
            return page(files, folder.path(), question.path(), names, covered, until);
        }
    }

    /** Puts the person's directory where the task has it; another one at its path stays unread. */
    private static void stand(
            final RootedFiles files,
            final HostDirectories.@Nullable Standing mounted,
            final Set<String> covered)
            throws IOException {
        if (mounted == null || !covered.contains(HostDirectories.MOUNT)) {
            return;
        }
        try {
            files.mount(HostDirectories.MOUNT, mounted.path(), mounted.identity());
            covered.remove(HostDirectories.MOUNT);
        } catch (final RootedFiles.NotThere | RootedFiles.NoAccess ex) {
            // Listed as a place that is not read.
        }
    }

    /** The covered places as they are named without a link, since a path is judged by that. */
    private static Set<String> covered(final RootedFiles files, final List<String> given)
            throws IOException {
        final Set<String> covered = new HashSet<>();
        for (final String each : given) {
            covered.add(raw(each));
            try {
                covered.add(files.find(raw(each), path -> false).path());
            } catch (final RootedFiles.NotThere | RootedFiles.NoAccess ex) {
                // Nothing is found below it here either.
            }
        }
        return covered;
    }

    private static List<Name> names(
            final RootedFiles files, final String folder, final Question question, final long until)
            throws IOException {
        final String after = question.after();
        final Name last = after == null ? null : Name.of(after);
        final List<Name> names = new ArrayList<>();
        final int[] read = {0};
        files.names(
                folder,
                raw -> {
                    if (++read[0] > MOST_NAMES) {
                        throw new IOException(
                                "it holds more than " + MOST_NAMES + " files and folders");
                    }
                    requireTime(until);
                    if (raw.startsWith(".") && !question.hidden()) {
                        return;
                    }
                    final Name name = Name.of(raw);
                    if (last == null || ORDER.compare(name, last) > 0) {
                        names.add(name);
                    }
                });
        names.sort(ORDER);
        return names;
    }

    private static Answer page(
            final RootedFiles files,
            final String folder,
            final String asked,
            final List<Name> names,
            final Set<String> covered,
            final long until)
            throws IOException {
        final List<TaskFileEntry> entries = new ArrayList<>();
        long bytes = 0;
        String after = null;
        for (final Name name : names) {
            requireTime(until);
            if (entries.size() == PAGE) {
                return new Answer(null, entries, after);
            }
            final TaskFileEntry entry =
                    entry(files, below(folder, name.raw()), asked, name, covered);
            if (entry != null) {
                bytes +=
                        Json.write(entry.toDocument()).getBytes(StandardCharsets.UTF_8).length + 1L;
                if (bytes > MOST_BYTES && !entries.isEmpty()) {
                    return new Answer(null, entries, after);
                }
                entries.add(entry);
            }
            after = name.raw();
        }
        return new Answer(null, entries, null);
    }

    /** One entry, or {@code null} when it went meanwhile. */
    private static @Nullable TaskFileEntry entry(
            final RootedFiles files,
            final String at,
            final String asked,
            final Name name,
            final Set<String> covered)
            throws IOException {
        final boolean link;
        try {
            link = files.link(at);
        } catch (final RootedFiles.NotThere ex) {
            return null;
        }
        RootedFiles.Place found = null;
        try {
            found = files.find(at, covered::contains);
        } catch (final RootedFiles.NotThere | RootedFiles.NoAccess ex) {
            // Shown, and not to be opened.
        }
        final boolean folder = found != null && found.kind() == RootedFiles.Kind.FOLDER;
        final boolean here =
                found != null
                        && found.kind() != RootedFiles.Kind.OTHER
                        && !covered.contains(found.path());
        return TaskFileEntry.builder()
                .name(name.shown())
                .path(name.exact() ? below(asked, name.shown()) : null)
                .folder(folder)
                .link(link)
                .readable(here && name.exact())
                .bytes(found != null && here && !folder ? found.bytes() : null)
                .build();
    }

    private static String below(final String folder, final String name) {
        return folder.equals("/") ? "/" + name : folder + "/" + name;
    }

    private static String raw(final String text) {
        return new String(text.getBytes(StandardCharsets.UTF_8), StandardCharsets.ISO_8859_1);
    }

    private static void requireTime(final long until) throws IOException {
        if (System.nanoTime() - until > 0) {
            throw new IOException("it took too long");
        }
    }
}
