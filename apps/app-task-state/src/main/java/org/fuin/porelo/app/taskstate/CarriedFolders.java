package org.fuin.porelo.app.taskstate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.signing.SigningShim;
import org.fuin.porelo.runtime.ContainerException;
import org.fuin.porelo.runtime.container.TaskFiles;
import org.fuin.porelo.wire.LimitFactors;

/**
 * What a task is given where its runtime shares no folder with this machine: Porelo carries it into
 * the running container, at each start and resume, before anything of the agent runs there.
 *
 * <p>Which folders those are is recorded beside the task's state when its container is made, and is
 * never asked again: the record is what says that this container shares none.
 */
public final class CarriedFolders {

    /** The record in a task's state directory: where each folder is in the container, a line. */
    public static final String FILE = "carried";

    /** The mark beside it that everything is in the container that runs now. */
    private static final String MARK = "carried-in";

    /** How long all of it together may take, at the machines factor 1.0. */
    static final Duration LIMIT = Duration.ofMinutes(10);

    /** One folder or file. */
    enum Folder {
        /** The host's authority. */
        CERTIFICATE("the host's certificate", TaskCertificates.MOUNT) {
            @Override
            Path source(final PoreloPaths paths, final String container) {
                return paths.tasks().containerState(container).resolve(TaskCertificates.FILE);
            }
        },
        /** What a certified task's git signs with. */
        SIGNING("the program that signs its commits", SigningShim.MOUNT) {
            @Override
            Path source(final PoreloPaths paths, final String container) {
                return paths.tasks().containerState(container).resolve(SigningShim.FILE);
            }
        },
        /** What the agent is told. */
        GUIDE("its instructions", TaskGuide.MOUNT) {
            @Override
            Path source(final PoreloPaths paths, final String container) {
                return new TaskGuide(paths, container).directory();
            }
        },
        /** The files its start gave. */
        GIVEN("the files it is given", TaskGiven.MOUNT) {
            @Override
            Path source(final PoreloPaths paths, final String container) {
                return new TaskGiven(paths).files(container);
            }
        },
        /** What a reading task reads. */
        REPOSITORIES("the repositories it reads", TaskRepositories.MOUNT) {
            @Override
            Path source(final PoreloPaths paths, final String container) {
                return new TaskRepositories(paths, container).directory();
            }
        },
        /** Where it writes the file it hands back; nothing is carried in. */
        RESULT("the folder of its result", TaskResult.MOUNT) {
            @Override
            Path source(final PoreloPaths paths, final String container) {
                return new TaskResult(paths).box(container);
            }
        };

        private final String said;

        private final String target;

        Folder(final String said, final String target) {
            this.said = said;
            this.target = target;
        }

        abstract Path source(PoreloPaths paths, String container);
    }

    private final PoreloPaths paths;

    private final String container;

    /**
     * Constructor. Reads nothing.
     *
     * @param paths The machine's roots.
     * @param container The task.
     */
    public CarriedFolders(final PoreloPaths paths, final String container) {
        this.paths = paths;
        this.container = container;
    }

    private Path file() {
        return paths.tasks().containerState(container).resolve(FILE);
    }

    /**
     * Records the folders, before the container is made.
     *
     * @param folders They, or {@code null} for a container that has them mounted.
     * @throws IOException If it cannot be recorded; an earlier task's record is gone then too.
     */
    void record(final @org.jspecify.annotations.Nullable List<Folder> folders) throws IOException {
        Files.deleteIfExists(file());
        begin();
        if (folders == null) {
            return;
        }
        final Path written = file().resolveSibling(FILE + ".new");
        Files.writeString(
                written,
                String.join("\n", folders.stream().map(each -> each.target).toList()) + "\n",
                StandardCharsets.UTF_8);
        Files.move(
                written,
                file(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE);
    }

    /**
     * Forgets that everything is in the container, before it is started.
     *
     * @throws IOException If that cannot be forgotten; the container is not to be started then.
     */
    public void begin() throws IOException {
        Files.deleteIfExists(file().resolveSibling(MARK));
    }

    /**
     * Says whether everything the task is given is in its running container.
     *
     * @return Whether it is; always so for a container that has its folders mounted.
     */
    public boolean complete() {
        return Files.notExists(file()) || Files.exists(file().resolveSibling(MARK));
    }

    private List<Folder> recorded() throws IOException {
        final List<String> lines;
        try {
            lines = Files.readAllLines(file());
        } catch (final NoSuchFileException ex) {
            return List.of();
        }
        final List<Folder> folders = new ArrayList<>();
        for (final Folder folder : Folder.values()) {
            if (lines.contains(folder.target)) {
                folders.add(folder);
            }
        }
        if (folders.size() != lines.stream().filter(line -> !line.isBlank()).count()) {
            throw new IOException(file() + " names a folder that is not one of a task's");
        }
        return folders;
    }

    /**
     * Returns the paths in the container that are Porelo's and not the task's own, for a count of
     * what the task added.
     *
     * @return The paths; empty for a container that has its folders mounted.
     */
    public List<String> inContainer() {
        final List<Folder> folders;
        try {
            folders = recorded();
        } catch (final IOException ex) {
            return List.of();
        }
        final List<String> targets =
                new ArrayList<>(folders.stream().map(folder -> folder.target).toList());
        if (targets.stream().anyMatch(target -> target.startsWith(ROOT + "/"))) {
            targets.add(ROOT);
        }
        return List.copyOf(targets);
    }

    /** The folder most of them lie in, which carrying makes and which holds nothing else. */
    private static final String ROOT = "/run/porelo";

    /** What a task is given is not all in its container. */
    public static final class NotCarried extends ContainerException {

        private static final long serialVersionUID = 1L;

        NotCarried(final String message, final Throwable cause) {
            super(message, cause);
        }
    }

    /**
     * Puts every recorded folder into the running container. Does nothing for a container that has
     * them mounted.
     *
     * @param files Writes into it.
     * @param limits The factors the limit follows.
     * @param again Whether the container was given them before.
     * @throws NotCarried When one did not arrive, naming it: no agent may run then, and the caller
     *     stops the container.
     */
    void carry(final TaskFiles files, final LimitFactors limits, final boolean again) {
        final List<Folder> folders;
        try {
            folders = recorded();
        } catch (final IOException ex) {
            throw new NotCarried(
                    "what " + container + " is to be given cannot be read: " + ex.getMessage(), ex);
        }
        final Duration limit = limits.machines(LIMIT);
        final long until = System.nanoTime() + limit.toNanos();
        for (final Folder folder : folders) {
            final Duration left = Duration.ofNanos(until - System.nanoTime());
            try {
                if (!left.isPositive()) {
                    throw new ContainerException(
                            "everything together took longer than "
                                    + limit.toSeconds()
                                    + " seconds");
                }
                if (folder == Folder.RESULT) {
                    files.openFolder(container, folder.target, left);
                } else {
                    files.carryIn(
                            container, folder.source(paths, container), folder.target, again, left);
                }
            } catch (final ContainerException ex) {
                throw new NotCarried(
                        folder.said
                                + " did not arrive in "
                                + container
                                + " at "
                                + folder.target
                                + ": "
                                + ex.getMessage(),
                        ex);
            }
        }
        if (folders.isEmpty()) {
            return;
        }
        try {
            Files.writeString(file().resolveSibling(MARK), "");
        } catch (final IOException ex) {
            throw new NotCarried(
                    "that everything is in "
                            + container
                            + " cannot be noted on this machine: "
                            + ex.getMessage(),
                    ex);
        }
    }
}
