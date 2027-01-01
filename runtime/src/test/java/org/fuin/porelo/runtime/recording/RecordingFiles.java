package org.fuin.porelo.runtime.recording;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.OpenProgram;
import org.fuin.porelo.runtime.ContainerException;
import org.fuin.porelo.runtime.container.FileRead;
import org.fuin.porelo.runtime.container.TaskFiles;
import org.fuin.porelo.runtime.container.TaskView;
import org.jspecify.annotations.Nullable;

/**
 * TaskFiles in memory: what a test asks is recorded in the runtime's state, and nothing runs. A
 * task's files are its {@link RecordingRuntime.Task#files}, as text; its links and what is no
 * regular file are paths of their own. A name the state holds no record of is refused, as Podman
 * refuses it.
 */
public final class RecordingFiles implements TaskFiles {

    /** The exit code Podman's read gives for a missing file. */
    private static final int MISSING = 3;

    /** The exit code Podman's read gives for a link. */
    private static final int LINKED = 4;

    /** The exit code Podman's read gives for what is no regular file. */
    private static final int NOT_A_FILE = 5;

    /** The user every write runs as. */
    private static final String AGENT = "agent";

    private final RecordingRuntime.State state;

    RecordingFiles(final RecordingRuntime.State state) {
        this.state = state;
    }

    @Override
    public FileRead read(
            final String container, final String path, final long most, final Path target) {
        state.ask("read " + container);
        final String refused = state.refusing.get("read");
        if (refused != null) {
            throw new ContainerException(refused);
        }
        final RecordingRuntime.Task task = HeldTasks.of(state, container);
        if (linked(task, path)) {
            return new FileRead(FileRead.Outcome.LINKED, LINKED);
        }
        final String content = task.files.get(path);
        if (content == null) {
            return task.directories.contains(path)
                    ? new FileRead(FileRead.Outcome.NOT_A_FILE, NOT_A_FILE)
                    : new FileRead(FileRead.Outcome.MISSING, MISSING);
        }
        final byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        write(target, Arrays.copyOf(bytes, (int) Math.min(bytes.length, Math.max(0, most))));
        return new FileRead(FileRead.Outcome.READ, 0);
    }

    /**
     * Copies a file, or every file below a directory, as {@code podman cp} does: into the target
     * when it is a directory there, else as the target.
     */
    @Override
    public void copyOut(final String container, final String source, final Path target) {
        state.ask("copyOut " + container);
        copy(state, container, source, target);
    }

    @Override
    public void copyOutAsRoot(final String container, final String source, final Path target) {
        state.ask("copyOutAsRoot " + container);
        copy(state, container, source, target);
    }

    /**
     * Copies out as {@link #copyOut} does, without recording a call: for each role that copies.
     *
     * @param state The runtime's state.
     * @param container Container name.
     * @param source Path in the container.
     * @param target Path on the host.
     */
    static void copy(
            final RecordingRuntime.State state,
            final String container,
            final String source,
            final Path target) {
        final RecordingRuntime.Task task = HeldTasks.of(state, container);
        final Path into =
                Files.isDirectory(target)
                        ? target.resolve(source.substring(source.lastIndexOf('/') + 1))
                        : target;
        final String content = task.files.get(source);
        if (content != null) {
            write(into, content.getBytes(StandardCharsets.UTF_8));
            return;
        }
        final String below = source.endsWith("/") ? source : source + "/";
        boolean copied = task.directories.contains(source);
        for (final Map.Entry<String, String> file : task.files.entrySet()) {
            if (file.getKey().startsWith(below)) {
                final Path to = into.resolve(file.getKey().substring(below.length())).normalize();
                if (!to.startsWith(into)) {
                    throw new ContainerException(
                            "Cannot copy " + file.getKey() + " out of " + container);
                }
                write(to, file.getValue().getBytes(StandardCharsets.UTF_8));
                copied = true;
            }
        }
        if (!copied) {
            throw new ContainerException("No " + source + " in " + container + " to copy out");
        }
    }

    /**
     * Writes the file as the agent, its directories made first; it fails, in Podman's words, where
     * a directory would have to be made over a file or a link, or the file written over one of
     * those or a directory. The bytes are kept as text.
     */
    @Override
    public @Nullable String write(
            final String container, final String path, final Path content, final String mode) {
        state.ask("write " + container);
        final RecordingRuntime.Task task = HeldTasks.of(state, container);
        final String parent = path.substring(0, path.lastIndexOf('/'));
        for (String directory = parent;
                !directory.isEmpty();
                directory = directory.substring(0, directory.lastIndexOf('/'))) {
            if (task.files.containsKey(directory) || task.links.contains(directory)) {
                return "Could not create the directory for " + path + " in " + container;
            }
        }
        if (linked(task, path) || task.directories.contains(path)) {
            return "Could not write " + path + " in " + container;
        }
        final String text;
        try {
            text = Files.readString(content);
        } catch (final IOException ex) {
            return "Could not write " + path + " in " + container;
        }
        for (String directory = parent;
                !directory.isEmpty();
                directory = directory.substring(0, directory.lastIndexOf('/'))) {
            task.directories.add(directory);
        }
        task.files.put(path, text);
        task.owners.put(path, AGENT);
        task.modes.put(path, mode);
        return null;
    }

    /**
     * Puts the files there as root's. What the state refuses for {@code carryIn} is refused for the
     * target it names first, in the words behind it.
     */
    @Override
    public void carryIn(
            final String container,
            final Path source,
            final String target,
            final boolean again,
            final Duration limit) {
        state.ask("carryIn " + container + " " + target + (again ? " again" : ""));
        final RecordingRuntime.Task task = HeldTasks.of(state, container);
        final String refused = state.refusing.get("carryIn " + target);
        if (refused != null) {
            throw new ContainerException(refused);
        }
        task.files.keySet().removeIf(each -> (each + "/").startsWith(target + "/"));
        try (java.util.stream.Stream<Path> all = Files.walk(source)) {
            for (final Path each : all.toList()) {
                final String below = source.relativize(each).toString();
                final String to = below.isEmpty() ? target : target + "/" + below;
                if (Files.isDirectory(each)) {
                    task.directories.add(to);
                } else {
                    task.files.put(to, Files.readString(each));
                }
                task.owners.put(to, "root");
            }
        } catch (final IOException ex) {
            throw new ContainerException("Cannot read " + source, ex);
        }
    }

    @Override
    public void openFolder(final String container, final String target, final Duration limit) {
        state.ask("openFolder " + container + " " + target);
        HeldTasks.of(state, container).directories.add(target);
    }

    @Override
    public boolean archivesWhileRunning(final String container) {
        return state.archivesWhileRunning;
    }

    /** Archives a file of the task, or what the state says the archive of the path holds. */
    @Override
    public <T> T archive(
            final String container,
            final String path,
            final Duration limit,
            final OpenProgram.Answer<T> reader) {
        state.ask("archive " + container);
        final RecordingRuntime.Task task = HeldTasks.of(state, container);
        final Command command = Command.of("podman", "cp");
        final byte[] given = state.archives.get(path);
        final String content = task.files.get(path);
        if (given == null && content == null) {
            throw new CommandException(
                    command,
                    new CommandResult(
                            command,
                            125,
                            "",
                            "Error: \"" + path + "\" could not be found on container"));
        }
        try {
            return reader.read(
                    new ByteArrayInputStream(
                            given != null
                                    ? given
                                    : archived(content.getBytes(StandardCharsets.UTF_8))));
        } catch (final IOException ex) {
            throw new CommandException(command, ex);
        }
    }

    /** One plain file as a tar archive. */
    private static byte[] archived(final byte[] content) {
        final byte[] archive = new byte[512 + (content.length + 511) / 512 * 512 + 1024];
        put(archive, 0, "file");
        put(archive, 100, "0000644");
        put(archive, 108, "0000000");
        put(archive, 116, "0000000");
        put(archive, 124, String.format("%011o", content.length));
        put(archive, 136, "00000000000");
        put(archive, 148, "        ");
        put(archive, 156, "0");
        put(archive, 257, "ustar");
        put(archive, 263, "00");
        int sum = 0;
        for (int n = 0; n < 512; n++) {
            sum += archive[n] & 0xff;
        }
        put(archive, 148, String.format("%06o", sum));
        archive[154] = 0;
        System.arraycopy(content, 0, archive, 512, content.length);
        return archive;
    }

    private static void put(final byte[] archive, final int at, final String text) {
        final byte[] bytes = text.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(bytes, 0, archive, at, bytes.length);
    }

    @Override
    public TaskView view(final String container) {
        return new TaskView(HeldTasks.of(state, container).id, List.of("/proc", "/sys", "/dev"));
    }

    @Override
    public CommandResult beside(
            final List<String> program, final String input, final Duration limit) {
        state.ask("beside " + String.join(" ", program));
        final var beside = state.beside;
        if (beside == null) {
            throw new ContainerException("nothing runs beside the containers");
        }
        return beside.apply(input);
    }

    @Override
    public <T> T mounted(final String id, final Look<T> look, final Consumer<String> left)
            throws IOException {
        state.ask("mounted " + id);
        final Path root = state.roots.get(id);
        if (root == null) {
            throw new ContainerException("no such container " + id);
        }
        return look.at(root);
    }

    /** Tells whether a path is a link or leads through one. */
    private static boolean linked(final RecordingRuntime.Task task, final String path) {
        return task.links.stream()
                .anyMatch(link -> path.equals(link) || path.startsWith(link + "/"));
    }

    private static void write(final Path file, final byte[] bytes) {
        try {
            final Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.write(file, bytes);
        } catch (final IOException ex) {
            throw new ContainerException("Cannot write " + file, ex);
        }
    }
}
