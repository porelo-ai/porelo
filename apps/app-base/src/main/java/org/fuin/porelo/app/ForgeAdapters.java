package org.fuin.porelo.app;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.build.api.ForgeContracts;
import org.fuin.porelo.build.api.InstalledBuildReader;
import org.fuin.porelo.wire.Json;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.AdapterRefused;
import org.jspecify.annotations.Nullable;

/**
 * The forge adapters installed on this machine, found where a task's builds find their reader: the
 * account's own first, then the packaged ones.
 */
public final class ForgeAdapters {

    private final List<Path> directories;

    /**
     * Looks in the given directories.
     *
     * @param directories Where adapters are installed, in the order they are looked for.
     */
    public ForgeAdapters(final List<Path> directories) {
        this.directories = List.copyOf(directories);
    }

    /**
     * Returns the adapters of this account and of the packages.
     *
     * @param context The machine.
     * @return Them.
     */
    public static ForgeAdapters of(final PoreloContext context) {
        return new ForgeAdapters(
                List.of(
                        context.paths().xdg().data().resolve("builds"),
                        InstalledBuildReader.PACKAGED));
    }

    /**
     * Returns where adapters are looked for.
     *
     * @return The directories, in the order they are looked in.
     */
    public List<Path> directories() {
        return directories;
    }

    /**
     * Returns whether an adapter of that name is installed.
     *
     * @param name The adapter's name, which is the forge kind it serves.
     * @return Whether one is found.
     */
    public boolean installed(final String name) {
        try {
            InstalledBuildReader.find(name, directories);
            return true;
        } catch (BuildReaderException ex) {
            return false;
        }
    }

    /**
     * Returns every adapter installed, each name once.
     *
     * @return The names, sorted.
     */
    public List<String> names() {
        final TreeSet<String> names = new TreeSet<>();
        for (final Path directory : directories) {
            if (!Files.isDirectory(directory)) {
                continue;
            }
            try (Stream<Path> listed = Files.list(directory)) {
                listed.map(path -> path.getFileName().toString())
                        .filter(this::installed)
                        .forEach(names::add);
            } catch (IOException ex) {
                // A directory that cannot be listed holds no adapter this account can start.
            }
        }
        return List.copyOf(names);
    }

    /** The most bytes of a describe Porelo reads. */
    static final int MOST_DESCRIBE_BYTES = 64 * 1024;

    /**
     * Returns every adapter with what it describes: Porelo's built-in {@code git} and {@code
     * packages} first, then each installed one by name, a refused one with its refusal in place of
     * a describe.
     *
     * @param wait How long one adapter may take to describe itself.
     * @return Them.
     */
    public List<Described> described(final Duration wait) {
        final List<Described> all = new ArrayList<>();
        all.add(new Described(ForgeContracts.BUILT_IN_GIT, true, ForgeContracts.GIT, null));
        all.add(
                new Described(
                        ForgeContracts.BUILT_IN_PACKAGES, true, ForgeContracts.PACKAGES, null));
        for (final String name : names()) {
            try {
                all.add(new Described(name, false, describe(name, wait), null));
            } catch (AdapterRefused | BuildReaderException ex) {
                all.add(new Described(name, false, null, String.valueOf(ex.getMessage())));
            }
        }
        return all;
    }

    /**
     * Asks one installed adapter for its describe through its {@code describe} mode, and checks it.
     *
     * @param name The adapter's name.
     * @param wait How long it may take.
     * @return The checked describe.
     * @throws AdapterRefused When the describe is one Porelo refuses.
     * @throws BuildReaderException When the adapter is not found, does not answer in time, fails or
     *     describes another adapter.
     */
    public AdapterDescription describe(final String name, final Duration wait) {
        final Path executable = InstalledBuildReader.find(name, directories);
        final Process process;
        try {
            process =
                    new ProcessBuilder(inOwnSession(executable.toString(), "describe"))
                            .redirectError(ProcessBuilder.Redirect.DISCARD)
                            .redirectInput(
                                    ProcessBuilder.Redirect.from(Path.of("/dev/null").toFile()))
                            .start();
        } catch (IOException ex) {
            throw new BuildReaderException(executable + " does not start: " + ex.getMessage(), ex);
        }
        final Set<ProcessHandle> started = new LinkedHashSet<>();
        boolean ended = false;
        final long deadline = System.nanoTime() + wait.toNanos();
        final CompletableFuture<byte[]> reading = new CompletableFuture<>();
        // Read apart, so an adapter that never closes its output is given up on at the deadline.
        Thread.ofVirtual()
                .start(
                        () -> {
                            try (InputStream in = process.getInputStream()) {
                                reading.complete(in.readNBytes(MOST_DESCRIBE_BYTES + 1));
                            } catch (IOException ex) {
                                reading.completeExceptionally(ex);
                            }
                        });
        try {
            byte[] read = null;
            while (read == null) {
                // What it forks is noted while it runs: a child that holds the output outlives it.
                process.descendants().forEach(started::add);
                final long left = deadline - System.nanoTime();
                if (left <= 0) {
                    throw new BuildReaderException(executable + " did not describe itself in time");
                }
                try {
                    read =
                            reading.get(
                                    Math.min(left, TimeUnit.MILLISECONDS.toNanos(50)),
                                    TimeUnit.NANOSECONDS);
                } catch (TimeoutException ex) {
                    // Looked at again.
                }
            }
            if (read.length > MOST_DESCRIBE_BYTES) {
                throw new BuildReaderException(
                        executable
                                + " described itself with more than "
                                + MOST_DESCRIBE_BYTES
                                + " bytes: too large");
            }
            if (!process.waitFor(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS)) {
                throw new BuildReaderException(executable + " did not describe itself in time");
            }
            if (process.exitValue() != 0) {
                throw new BuildReaderException(
                        executable + " did not describe itself (exit " + process.exitValue() + ")");
            }
            final Object parsed = Json.parseExact(new String(read, StandardCharsets.UTF_8).strip());
            if (!(parsed instanceof Map<?, ?> answer)) {
                throw new BuildReaderException(
                        executable + " described itself with no JSON object");
            }
            final AdapterDescription description =
                    AdapterDescription.parse(answer, executable.toString())
                            .checked(ForgeContracts.KNOWN);
            if (!name.equals(description.adapter())) {
                throw new BuildReaderException(
                        executable
                                + " is the adapter '"
                                + description.adapter()
                                + "', not '"
                                + name
                                + "'");
            }
            ended = true;
            return description;
        } catch (ExecutionException ex) {
            throw new BuildReaderException(
                    executable + " did not describe itself: " + String.valueOf(ex.getCause()), ex);
        } catch (AdapterRefused | BuildReaderException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw new BuildReaderException(
                    executable + " did not describe itself: " + ex.getMessage(), ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new BuildReaderException(executable + " was not waited for", ex);
        } finally {
            process.descendants().forEach(started::add);
            started.forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
            if (!ended) {
                endSession(process.pid());
            }
            try {
                process.getInputStream().close();
            } catch (IOException ex) {
                // Closed to free the reader; the process is gone either way.
            }
        }
    }

    /**
     * Returns the command that runs a program as the leader of a session of its own, so that
     * everything it forks can be ended together; the program itself where there is no {@code
     * setsid}.
     */
    static List<String> inOwnSession(final String... command) {
        final Path setsid = Path.of("/usr/bin/setsid");
        final List<String> all = new ArrayList<>();
        if (Files.isExecutable(setsid)) {
            all.add(setsid.toString());
        }
        all.addAll(List.of(command));
        return all;
    }

    /**
     * Ends what a program started in its own session left running, a child that outlived it too.
     */
    private static void endSession(final long leader) {
        try {
            new ProcessBuilder("kill", "-KILL", "--", "-" + leader)
                    .redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .start()
                    .waitFor(2, TimeUnit.SECONDS);
        } catch (IOException ex) {
            // Nothing more can be done; the process itself was ended.
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * One adapter as the listing shows it.
     *
     * @param name Its name.
     * @param builtIn Whether it is Porelo's own, with no executable.
     * @param description What it describes; {@code null} when it was refused.
     * @param refused Why it was refused; {@code null} when it was not.
     */
    public record Described(
            String name,
            boolean builtIn,
            @Nullable AdapterDescription description,
            @Nullable String refused) {}
}
