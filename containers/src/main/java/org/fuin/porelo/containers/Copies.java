package org.fuin.porelo.containers;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PushbackInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.archive.ArchiveRefused;
import org.fuin.porelo.core.archive.TarEntry;
import org.fuin.porelo.core.archive.TarReader;
import org.fuin.porelo.core.archive.TarWriter;
import org.fuin.porelo.supervisor.Deadlines;
import org.jspecify.annotations.Nullable;

/**
 * Copies files into and out of a task's containers. An archive is unpacked and made by a program
 * that runs in the container, with the container's own rights: on this host none is unpacked, no
 * path of one is opened, and none is kept.
 */
final class Copies implements AutoCloseable {

    /** How many run at once. */
    static final int AT_ONCE = 4;

    /** The bounds of a task's copies; a test sets its own. */
    record Bounds(long entries, long bytes, long inAll, Duration idle) {

        static final Bounds SET = new Bounds(100_000, 1L << 30, 8L << 30, Duration.ofSeconds(30));
    }

    /** The code of the texts below for a path that is not there. */
    private static final int MISSING = 44;

    /** Their code for a folder that is none. */
    private static final int NO_FOLDER = 45;

    private static final int LONGEST_SAID = 400;

    private static final String IN =
            "[ -e \"$1\" ] || exit 44; [ -d \"$1\" ] || exit 45; shift; exec \"$@\"";

    /**
     * Ends the program with its client: podman leaves one that only writes at work, so a second one
     * waits for the end of the input, to which nothing is ever sent.
     */
    private static final String OUT =
            "[ -e \"$1/$2\" ] || [ -L \"$1/$2\" ] || exit 44; shift 2; exec 3<&0;"
                    + " \"$@\" </dev/null 3<&- & tar=$!;"
                    + " { read -r end <&3; kill \"$tar\"; } >/dev/null 2>&1 & watch=$!;"
                    + " exec 3<&-; wait \"$tar\"; code=$?; kill \"$watch\" 2>/dev/null;"
                    + " exit \"$code\"";

    private final Transfer.Programs programs;

    private final CarriedTools tools;

    private final Bounds bounds;

    /** The programs at work. */
    private final Set<Transfer> open = ConcurrentHashMap.newKeySet();

    private volatile boolean closed;

    private final Semaphore places = new Semaphore(AT_ONCE);

    private final Deadlines deadlines = new Deadlines(Duration.ofMillis(200));

    /** How much the task may still copy in. */
    private long rest;

    /** Where an answer goes, once it is known what is copied out. */
    @FunctionalInterface
    interface Answer {

        /**
         * Begins the answer.
         *
         * @param stat What Docker says of the path, in the form of its header.
         * @param copy The copy, which ends when the client is gone.
         * @return Where the archive goes, or {@code null} when only the head is wanted.
         * @throws IOException When the client is gone.
         */
        @Nullable OutputStream begin(String stat, Transfer copy) throws IOException;
    }

    /** Puts the end off with every byte that arrives, whatever part of the archive it is of. */
    private final class Moving extends InputStream {

        private final InputStream in;

        private final Deadlines.Deadline deadline;

        Moving(final InputStream in, final Deadlines.Deadline deadline) {
            this.in = in;
            this.deadline = deadline;
        }

        @Override
        public int read() throws IOException {
            final int read = in.read();
            deadline.in(bounds.idle());
            return read;
        }

        @Override
        public int read(final byte[] bytes, final int at, final int length) throws IOException {
            final int read = in.read(bytes, at, length);
            deadline.in(bounds.idle());
            return read;
        }
    }

    /** The program in the container takes no more. */
    private static final class Ended extends IOException {

        private static final long serialVersionUID = 1L;

        Ended(final IOException cause) {
            super(cause);
        }
    }

    Copies(final Transfer.Programs programs, final CarriedTools tools, final Bounds bounds) {
        this.programs = programs;
        this.tools = tools;
        this.bounds = bounds;
        this.rest = bounds.inAll();
    }

    private void begin() {
        if (!places.tryAcquire()) {
            throw new Refused(
                    503, AT_ONCE + " copies are at work already, the most a task has at once");
        }
    }

    private Transfer opened(final String id, final List<String> command) {
        final Transfer program = programs.transfer(id, command);
        open.add(program);
        if (closed) {
            program.close();
        }
        return program;
    }

    private synchronized void reserve(final long bytes) {
        if (bytes > rest) {
            throw new Refused(
                    413,
                    "a task copies at most "
                            + bounds.inAll()
                            + " bytes into its containers, and no more is left");
        }
        rest -= bytes;
    }

    private synchronized void giveBack(final long bytes) {
        rest += bytes;
    }

    /**
     * Copies an archive's files into a folder of a container that runs, as root's.
     *
     * @param id The container.
     * @param folder The folder.
     * @param archive The archive, read to its end.
     * @param stalled Ends the archive's reading; called when nothing has moved for too long.
     * @throws Refused When the archive, or where it goes, is refused. What came before the refused
     *     entry is there then, as with Docker.
     * @throws IOException When the archive does not arrive.
     */
    void in(
            final String id,
            final CopyPath folder,
            final InputStream archive,
            final Runnable stalled)
            throws IOException {
        final List<String> arguments = new ArrayList<>(List.of("-x", "-p"));
        if (tools.wholeTar()) {
            // A folder or a link to one that is there stays as it is; busybox leaves both anyway.
            arguments.addAll(List.of("--no-overwrite-dir", "--keep-directory-symlink"));
        }
        arguments.addAll(List.of("-f", "-", "-C", folder.absolute()));
        final List<String> command = new ArrayList<>(tools.shell(IN));
        command.add(folder.absolute());
        command.addAll(tools.tar(arguments));
        begin();
        try (Transfer program = opened(id, command)) {
            final Said said = new Said(program);
            try (Deadlines.Deadline deadline =
                    deadlines.watch(
                            bounds.idle(),
                            () -> {
                                program.close();
                                stalled.run();
                            })) {
                try {
                    passed(new TarReader(new Moving(archive, deadline)), program, deadline);
                } catch (Ended ex) {
                    // Its exit code says why.
                }
                program.endInput();
                deadline.in(bounds.idle());
                said.require(program.exitCode(), folder);
            } finally {
                open.remove(program);
            }
        } catch (ArchiveRefused ex) {
            throw new Refused(400, String.valueOf(ex.getMessage()));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new Refused(503, "the task's containers are being taken down");
        } finally {
            places.release();
        }
    }

    private void passed(
            final TarReader from, final Transfer program, final Deadlines.Deadline deadline)
            throws IOException {
        final TarWriter to =
                new TarWriter(
                        new FilterOutputStream(program.input()) {
                            @Override
                            public void write(final byte[] bytes, final int at, final int length)
                                    throws IOException {
                                try {
                                    out.write(bytes, at, length);
                                } catch (IOException ex) {
                                    throw new Ended(ex);
                                }
                            }

                            @Override
                            public void flush() throws IOException {
                                try {
                                    out.flush();
                                } catch (IOException ex) {
                                    throw new Ended(ex);
                                }
                            }
                        });
        final byte[] buffer = new byte[32 * 1024];
        long entries = 0;
        long bytes = 0;
        TarEntry entry;
        while ((entry = from.next()) != null) {
            final CopyPath path = CopyPath.entry(entry);
            if (entry.kind() != TarEntry.Kind.FILE && entry.kind() != TarEntry.Kind.FOLDER) {
                throw new Refused(
                        400,
                        "the archive is refused: '"
                                + TarEntry.shown(entry.name())
                                + "' is a link or a device, and only files and folders are copied"
                                + " into a container");
            }
            entries++;
            bytes += entry.size();
            if (entries > bounds.entries() || bytes > bounds.bytes()) {
                throw new Refused(
                        413,
                        "one copy holds at most "
                                + bounds.entries()
                                + " files and folders and "
                                + bounds.bytes()
                                + " bytes");
            }
            // An entry takes room of its own, however little it holds.
            reserve(entry.size() + TarReader.BLOCK);
            long moved = 0;
            try {
                if (path.root()) {
                    if (entry.kind() == TarEntry.Kind.FILE) {
                        throw new Refused(400, "the archive is refused: a file in it has no name");
                    }
                    // The folder that is copied to, which stays as it is.
                    continue;
                }
                to.put(entry.ofRoot(path.relative()));
                int read;
                while ((read = from.read(buffer)) >= 0) {
                    to.write(buffer, read);
                    moved += read;
                    deadline.in(bounds.idle());
                }
            } finally {
                giveBack(entry.size() - moved);
            }
            deadline.in(bounds.idle());
        }
        to.end();
    }

    /**
     * Copies a file, a link or a folder with all in it out of a container that runs.
     *
     * @param id The container.
     * @param path It.
     * @param answer Where to; closed once the archive is whole, and only then.
     * @param stalled Ends the answer's writing; called when nothing has moved for too long.
     * @throws Refused When it is not there or nothing that is copied.
     * @throws IOException When the client is gone, or the archive ended early; its end is written
     *     only when all of it was.
     */
    void out(final String id, final CopyPath path, final Answer answer, final Runnable stalled)
            throws IOException {
        if (path.root()) {
            throw new Refused(400, "a container is not copied whole: name a folder or a file");
        }
        final List<String> command = new ArrayList<>(tools.shell(OUT));
        command.add(path.parent());
        command.add(path.last());
        command.addAll(tools.tar(List.of("-c", "-f", "-", "-C", path.parent(), "--", path.last())));
        begin();
        try (Transfer program = opened(id, command)) {
            final Said said = new Said(program);
            try (Deadlines.Deadline deadline =
                    deadlines.watch(
                            bounds.idle(),
                            () -> {
                                program.close();
                                stalled.run();
                            })) {
                final PushbackInputStream archive =
                        new PushbackInputStream(new Moving(program.output(), deadline));
                final int first = archive.read();
                if (first < 0) {
                    said.require(program.exitCode(), path);
                    throw kind(path);
                }
                archive.unread(first);
                final TarReader from = new TarReader(archive);
                final TarEntry entry = from.next();
                if (entry == null || entry.kind() == TarEntry.Kind.OTHER) {
                    throw kind(path);
                }
                final OutputStream client = answer.begin(stat(entry, path), program);
                if (client != null) {
                    handedOut(from, entry, client, deadline);
                    final int code = program.exitCode();
                    // GNU's tar says by 1 that a file changed while it was read.
                    if (code != 0 && !(code == 1 && tools.wholeTar())) {
                        throw new IOException("the archive did not end well");
                    }
                    new TarWriter(client).end();
                    client.close();
                }
            } finally {
                open.remove(program);
            }
        } catch (ArchiveRefused ex) {
            throw new Refused(400, String.valueOf(ex.getMessage()));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new Refused(503, "the task's containers are being taken down");
        } finally {
            places.release();
        }
    }

    private void handedOut(
            final TarReader from,
            final TarEntry first,
            final OutputStream client,
            final Deadlines.Deadline deadline)
            throws IOException {
        final TarWriter to = new TarWriter(client);
        final byte[] buffer = new byte[32 * 1024];
        TarEntry entry = first;
        while (entry != null) {
            if (entry.kind() != TarEntry.Kind.OTHER) {
                to.put(entry);
                int read;
                while ((read = from.read(buffer)) >= 0) {
                    to.write(buffer, read);
                    deadline.in(bounds.idle());
                }
            }
            deadline.in(bounds.idle());
            entry = from.next();
        }
        to.done();
    }

    private static Refused kind(final CopyPath path) {
        return new Refused(
                400,
                "'"
                        + StrictObject.shown(path.absolute())
                        + "' is no file, folder or link, and nothing else is copied");
    }

    /** What Docker tells of a path, with the numbers its own tools have for each kind. */
    private static String stat(final TarEntry entry, final CopyPath path) {
        long mode = entry.mode() & 0777;
        mode |= (entry.mode() & 04000) == 0 ? 0 : 1L << 23;
        mode |= (entry.mode() & 02000) == 0 ? 0 : 1L << 22;
        mode |= (entry.mode() & 01000) == 0 ? 0 : 1L << 20;
        if (entry.kind() == TarEntry.Kind.FOLDER) {
            mode |= 1L << 31;
        } else if (entry.kind() == TarEntry.Kind.LINK) {
            mode |= 1L << 27;
        }
        final Map<String, Object> stat = new LinkedHashMap<>();
        stat.put("name", path.last());
        final byte[] target = entry.target().getBytes(StandardCharsets.ISO_8859_1);
        stat.put("size", entry.kind() == TarEntry.Kind.LINK ? target.length : entry.size());
        stat.put("mode", mode);
        stat.put("mtime", Instant.ofEpochSecond(entry.modified()).toString());
        stat.put("linkTarget", new String(target, StandardCharsets.UTF_8));
        return Base64.getEncoder()
                .encodeToString(Json.write(stat).getBytes(StandardCharsets.UTF_8));
    }

    /** The beginning of what the program prints as errors, read so that it never waits. */
    private static final class Said {

        private final StringBuilder text = new StringBuilder();

        private final Thread reading;

        Said(final Transfer program) {
            reading =
                    Thread.ofPlatform()
                            .name("porelo-containers-copy")
                            .daemon(true)
                            .start(() -> read(program.errors()));
        }

        private void read(final InputStream errors) {
            final byte[] buffer = new byte[1024];
            try {
                int read;
                while ((read = errors.read(buffer)) >= 0) {
                    synchronized (text) {
                        if (text.length() < LONGEST_SAID) {
                            text.append(new String(buffer, 0, read, StandardCharsets.UTF_8));
                        }
                    }
                }
            } catch (IOException ex) {
                // The program was ended.
            }
        }

        void require(final int code, final CopyPath path) throws InterruptedException {
            final String shown = "'" + StrictObject.shown(path.absolute()) + "'";
            switch (code) {
                case 0 -> {
                    return;
                }
                case MISSING ->
                        throw new Refused(404, "the container has no file or folder " + shown);
                case NO_FOLDER -> throw new Refused(400, shown + " is no folder");
                default -> {
                    reading.join(Duration.ofSeconds(2));
                    final String said;
                    synchronized (text) {
                        said = text.toString().strip().replaceAll("\\p{Cntrl}+", " ");
                    }
                    throw new EngineException(
                            "the copy failed in the container: "
                                    + said.substring(0, Math.min(said.length(), LONGEST_SAID)));
                }
            }
        }
    }

    /** Ends every copy at work, and each that still begins. */
    @Override
    public void close() {
        closed = true;
        open.forEach(Transfer::close);
        deadlines.close();
    }
}
