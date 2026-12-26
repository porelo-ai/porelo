package org.fuin.porelo.runtime;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.core.process.ProgramSpan;
import org.fuin.porelo.runtime.container.FileRead;
import org.fuin.porelo.runtime.container.TaskFiles;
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
                            .redirectOutput(target.toFile())
                            .redirectError(ProcessBuilder.Redirect.DISCARD)
                            .redirectInput(
                                    ProcessBuilder.Redirect.from(new java.io.File("/dev/null")));
            return ProgramSpan.around(
                    recorded,
                    container,
                    span -> {
                        final Process process = builder.start();
                        if (!process.waitFor(
                                Podman.READ_TIMEOUT.toMillis(),
                                java.util.concurrent.TimeUnit.MILLISECONDS)) {
                            process.destroyForcibly();
                            span.failed("TimedOut");
                            throw new RunTimedOut(Podman.READ_TIMEOUT);
                        }
                        return process.exitValue();
                    });
        } catch (IOException ex) {
            throw new ContainerException("Cannot read " + path + " in " + container, ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ContainerException("Interrupted while reading " + path, ex);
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
