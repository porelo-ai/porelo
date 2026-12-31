package org.fuin.porelo.runtime;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.OpenProgram;
import org.fuin.porelo.core.process.ProgramSpan;
import org.fuin.porelo.core.project.TaskRuntime;
import org.fuin.porelo.runtime.container.FileRead;
import org.fuin.porelo.runtime.container.TaskFiles;
import org.fuin.porelo.runtime.container.TaskView;
import org.jspecify.annotations.Nullable;

/** Reads and writes files in a task's container through podman. */
final class PodmanFiles implements TaskFiles {

    /** No file at the path. */
    static final int READ_MISSING = 3;

    /** A link on the way to the file, or the file a link. */
    static final int READ_LINKED = 4;

    /** Something there, but no regular file. */
    static final int READ_NOT_A_FILE = 5;

    /**
     * The script {@link #read} runs: the path and the count are its arguments, never its text. The
     * file is opened once and what is read is that open file, checked to be a regular file: a file
     * swapped for another kind after the checks by name is never read. Opening a FIFO swapped in
     * between the checks and the open waits for a writer; {@link Podman#READ_TIMEOUT} bounds that
     * wait on the host, as no other script here runs under {@code timeout}.
     */
    static final String READ_SCRIPT =
            "p=$1; n=$2; [ -L \"$p\" ] && exit 4; r=$(realpath -e -- \"$p\") || exit 3;"
                    + " [ \"$r\" = \"$p\" ] || exit 4; [ -f \"$p\" ] || exit 5;"
                    + " exec 3< \"$p\" || exit 1; [ -f /proc/self/fd/3 ] || exit 5;"
                    + " exec head -c \"$n\" <&3";

    /** What podman puts into every container itself and names in no answer. */
    private static final List<String> ALWAYS_COVERED =
            List.of(
                    "/proc",
                    "/sys",
                    "/dev",
                    "/etc/hosts",
                    "/etc/hostname",
                    "/etc/resolv.conf",
                    "/run/.containerenv");

    /** What {@link #read} answers for podman ended at the bound: no exit code of a program. */
    private static final int READ_CUT = -1;

    /** Asks for the place of every volume, folder of this machine and folder in memory. */
    private static final String MOUNTED_AT =
            "{{range .Mounts}}{{json .Destination}}\n{{end}}"
                    + "{{range $at, $options := .HostConfig.Tmpfs}}{{json $at}}\n{{end}}";

    private final PodmanSettings settings;

    /**
     * Constructor with the settings of the runtime it acts for.
     *
     * @param settings The runtime's settings.
     */
    PodmanFiles(final PodmanSettings settings) {
        this.settings = settings;
    }

    /**
     * Reads one file of a container's workspace as the agent's user, writing at most {@code most}
     * bytes of it to a file on this machine: what a task shows its person.
     *
     * <p>As the agent's user, so it reads nothing the agent could not read itself, and only a
     * regular file reached by no link at all: {@code realpath} of the path must be the path itself.
     * The path is an argument of a fixed script, never text in it. Podman's own start rather than
     * the runner's: it streams to the file, under {@link Podman#READ_TIMEOUT}.
     *
     * <p>The bound is kept here too, whatever the script in the container does: it runs as the
     * agent's user, whose other programs may reach what it writes to. Whatever comes beyond the
     * bound ends podman, and the read has failed.
     *
     * @param container The task's container.
     * @param path An absolute, normalized path under {@code /workspace}.
     * @param most The most bytes to read; one more than a bound tells a larger file apart.
     * @param target The file on this machine its bytes are written to.
     * @return How the read ended.
     * @throws ContainerException If it cannot be started or does not end in time.
     */
    @Override
    public FileRead read(
            final String container, final String path, final long most, final Path target) {
        final int exit = readFile(container, path, most, target);
        return switch (exit) {
            case 0 -> new FileRead(FileRead.Outcome.READ, exit);
            case READ_MISSING -> new FileRead(FileRead.Outcome.MISSING, exit);
            case READ_LINKED -> new FileRead(FileRead.Outcome.LINKED, exit);
            case READ_NOT_A_FILE -> new FileRead(FileRead.Outcome.NOT_A_FILE, exit);
            default -> new FileRead(FileRead.Outcome.FAILED, exit);
        };
    }

    private int readFile(
            final String container, final String path, final long most, final Path target) {
        final List<String> arguments = new ArrayList<>(List.of(settings.executable()));
        arguments.addAll(readFileArguments(container, path, most));
        final List<String> recorded = List.copyOf(arguments);
        final String named = System.getProperty(Podman.NAMED);
        if (named != null && !named.isBlank()) {
            arguments.set(0, named);
        }
        try {
            final ProcessBuilder builder =
                    new ProcessBuilder(arguments)
                            .redirectError(ProcessBuilder.Redirect.DISCARD)
                            .redirectInput(
                                    ProcessBuilder.Redirect.from(new java.io.File("/dev/null")));
            return ProgramSpan.around(
                    recorded,
                    container,
                    span -> {
                        final long until = System.nanoTime() + Podman.READ_TIMEOUT.toNanos();
                        final Process process = builder.start();
                        final Bounded bounded = new Bounded(process, most, target);
                        final Thread copying =
                                Thread.ofPlatform().daemon().name("task-file-read").start(bounded);
                        try {
                            if (!process.waitFor(
                                            until - System.nanoTime(),
                                            java.util.concurrent.TimeUnit.NANOSECONDS)
                                    || !copying.join(
                                            Duration.ofNanos(
                                                    Math.max(1, until - System.nanoTime())))) {
                                span.failed("TimedOut");
                                throw new RunTimedOut(Podman.READ_TIMEOUT);
                            }
                        } finally {
                            bounded.stop();
                            process.destroyForcibly();
                        }
                        return bounded.end(process.exitValue());
                    });
        } catch (IOException ex) {
            throw new ContainerException("Cannot read " + path + " in " + container, ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ContainerException("Interrupted while reading " + path, ex);
        }
    }

    /**
     * Copies what podman writes into a file, up to a bound, and ends podman at the first byte more.
     */
    private static final class Bounded implements Runnable {

        private final Process podman;

        private final long most;

        private final Path target;

        private volatile boolean stopped;

        private volatile boolean cut;

        private volatile @Nullable IOException failed;

        Bounded(final Process podman, final long most, final Path target) {
            this.podman = podman;
            this.most = most;
            this.target = target;
        }

        @Override
        public void run() {
            try (InputStream in = podman.getInputStream();
                    OutputStream out = Files.newOutputStream(target)) {
                final byte[] buffer = new byte[64 * 1024];
                long left = most;
                for (int read = in.read(buffer); read >= 0 && !stopped; read = in.read(buffer)) {
                    out.write(buffer, 0, (int) Math.min(read, left));
                    if (read > left) {
                        cut = true;
                        podman.destroyForcibly();
                        return;
                    }
                    left -= read;
                }
            } catch (final IOException ex) {
                failed = ex;
                podman.destroyForcibly();
            }
        }

        /** Has nothing more written, once nobody waits for the file any longer. */
        void stop() {
            stopped = true;
        }

        /**
         * Returns how the read ended.
         *
         * @param exit Podman's exit code.
         * @return It, or {@link #READ_CUT} where more came than was asked for.
         * @throws IOException When the file could not be written.
         */
        int end(final int exit) throws IOException {
            final IOException ex = failed;
            if (ex != null) {
                throw ex;
            }
            return cut ? READ_CUT : exit;
        }
    }

    /**
     * Returns the arguments {@link #read} runs podman with, without the executable.
     *
     * @param container The task's container.
     * @param path The path in it.
     * @param most The most bytes.
     * @return Arguments.
     */
    List<String> readFileArguments(final String container, final String path, final long most) {
        return settings.exec(
                Podman.AGENT_USER,
                List.of(),
                settings.target(container),
                List.of("sh", "-c", READ_SCRIPT, "sh", path, Long.toString(most)));
    }

    /**
     * Copies a path out of a container onto this machine.
     *
     * <p>Used to collect what a login left behind, so the credential is read by the same extractor
     * that reads one from a directory on the node - rather than by a second implementation that
     * would eventually disagree with the first about where an agent keeps things.
     *
     * @param container Container to copy from.
     * @param source Path inside it.
     * @param target Directory on this machine.
     */
    @Override
    public void copyOut(final String container, final String source, final Path target) {
        settings.runner()
                .runOrFail(
                        settings.podman(
                                "cp",
                                settings.target(container) + ":" + source,
                                target.toString()));
    }

    @Override
    public @Nullable String write(
            final String container, final String path, final Path content, final String mode) {
        // Three calls rather than one shell script, so the path is only ever an argument.
        if (settings.started(makeParentArguments(container, path), null) != 0) {
            return "Could not create the directory for " + path + " in " + container;
        }
        if (settings.started(writeFileArguments(container, path), content) != 0) {
            return "Could not write " + path + " in " + container;
        }
        if (settings.started(setModeArguments(container, path, mode), null) != 0) {
            return "Could not set the permissions of " + path + " in " + container;
        }
        return null;
    }

    @Override
    public boolean archivesWhileRunning(final String container) {
        // Podman looks for a running container's files where only the host's kernel has them.
        return GvisorContainer.madeFor(settings, settings.target(container)) != TaskRuntime.GVISOR;
    }

    @Override
    public <T> T archive(
            final String container,
            final String path,
            final Duration limit,
            final OpenProgram.Answer<T> reader) {
        final Command command =
                settings.podman("cp", settings.target(container) + ":" + literal(path), "-")
                        .withLimitInstead(limit);
        try (OpenProgram podman = settings.runner().open(command)) {
            final T read = podman.ask(new byte[0], reader);
            final CommandResult ended = podman.finish();
            if (!ended.successful()) {
                throw new CommandException(command, ended);
            }
            return read;
        }
    }

    /**
     * Returns a path as podman takes it for itself: podman reads it as a pattern, so that a name
     * such as {@code [id].ts} would find another file.
     *
     * <p>Podman finds no {@code *}, marked or not, but any one character for a {@code ?}. So a name
     * with a {@code *} may find another file, which {@link TaskFiles#archive} says.
     *
     * @param path The path.
     * @return It, each character of a pattern marked as itself, and a {@code ?} for a {@code *}.
     * @throws ContainerException When this machine cannot hand the path to a program: what it would
     *     put in a character's place names another file. Also when a folder's name holds a {@code
     *     *}, since nothing tells which folder was found.
     */
    static String literal(final String path) {
        if (path.lastIndexOf('/') > path.indexOf('*') && path.indexOf('*') >= 0) {
            throw new ContainerException(
                    "a folder in the path has a '*' in its name, for which podman may find another"
                            + " folder; rename the folder in the task or move the file");
        }
        final String encoding = System.getProperty("sun.jnu.encoding");
        final Charset arguments =
                encoding != null && Charset.isSupported(encoding)
                        ? Charset.forName(encoding)
                        : StandardCharsets.US_ASCII;
        if (!arguments.newEncoder().canEncode(path)) {
            throw new ContainerException(
                    "the path holds a character that this machine's language setting ("
                            + arguments.name()
                            + ") cannot hand to podman; set LANG to a UTF-8 one");
        }
        return path.replaceAll("[\\\\?\\[]", "\\\\$0").replace('*', '?');
    }

    @Override
    public TaskView view(final String container) {
        final String id = settings.target(container);
        final List<String> covered = new ArrayList<>(ALWAYS_COVERED);
        settings.runner()
                .runOrFail(settings.podman("container", "inspect", "--format", MOUNTED_AT, id))
                .standardOutput()
                .lines()
                .filter(line -> !line.isBlank())
                .forEach(line -> covered.add(String.valueOf(Json.parse(line))));
        return new TaskView(id, covered);
    }

    @Override
    public CommandResult beside(
            final List<String> program, final String input, final Duration limit) {
        final List<String> arguments = new ArrayList<>(List.of("unshare"));
        arguments.addAll(program);
        return settings.runner()
                .run(
                        settings.podman(arguments.toArray(String[]::new))
                                .withInput(input)
                                .withLimitInstead(limit));
    }

    @Override
    public <T> T mounted(final String id, final Look<T> look, final Consumer<String> left)
            throws IOException {
        final String root =
                settings.runner().runOrFail(settings.podman("mount", id)).trimmedOutput();
        try {
            if (!root.startsWith("/") || root.indexOf('\n') >= 0) {
                throw new ContainerException("podman names no folder for the container's files");
            }
            return look.at(Path.of(root));
        } finally {
            // Podman counts who has them mounted, so a running container keeps its own.
            final CommandResult ended = settings.runner().run(settings.podman("unmount", id));
            if (!ended.successful()) {
                left.accept(ended.standardError().strip());
            }
        }
    }

    /**
     * Returns the arguments that write a file inside a container, reading it from standard input.
     *
     * <p>Over standard input rather than as an argument: one of these files carries the task's
     * token, and a command line is readable by every process on the host.
     *
     * @param container Container name.
     * @param path Absolute path inside the container.
     * @return Arguments.
     */
    List<String> writeFileArguments(final String container, final String path) {
        // 'tee', so the path is an ARGUMENT rather than text in a script. This was one 'sh -c' with
        // the path concatenated into single quotes three times over, and a path containing a quote
        // ended the quoting and turned the rest into commands - executed in the container as the
        // agent user. The path comes from the agent's own answer, which makes that a command
        // injection across an API boundary rather than a formatting slip.
        //
        // Nothing here needs a shell: the content arrives on standard input and tee writes it,
        // which is the whole of what the removed script did apart from mkdir and chmod - and those
        // are their own calls now, for the same reason.
        final List<String> arguments = new ArrayList<>(List.of(settings.executable()));
        arguments.addAll(
                settings.exec(
                        Podman.AGENT_USER,
                        List.of("--interactive"),
                        settings.target(container),
                        List.of("tee", path)));
        return List.copyOf(arguments);
    }

    /**
     * Returns the arguments that create the directory a file is about to be written into.
     *
     * @param container Container name.
     * @param path Absolute path of the file itself.
     * @return Arguments.
     */
    List<String> makeParentArguments(final String container, final String path) {
        final List<String> arguments = new ArrayList<>(List.of(settings.executable()));
        arguments.addAll(
                settings.exec(
                        Podman.AGENT_USER,
                        List.of(),
                        settings.target(container),
                        List.of("mkdir", "-p", path.substring(0, path.lastIndexOf('/')))));
        return List.copyOf(arguments);
    }

    /**
     * Returns the arguments that set a written file's permissions.
     *
     * @param container Container name.
     * @param path Absolute path inside the container.
     * @param mode Octal permissions.
     * @return Arguments.
     */
    List<String> setModeArguments(final String container, final String path, final String mode) {
        final List<String> arguments = new ArrayList<>(List.of(settings.executable()));
        arguments.addAll(
                settings.exec(
                        Podman.AGENT_USER,
                        List.of(),
                        settings.target(container),
                        List.of("chmod", mode, path)));
        return List.copyOf(arguments);
    }
}
