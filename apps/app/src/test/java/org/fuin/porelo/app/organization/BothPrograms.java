package org.fuin.porelo.app.organization;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.contracts.base.Json;
import org.jspecify.annotations.Nullable;

/**
 * Starts {@code porelo} and {@code porelo-client} as processes of their own on one account's
 * folders, as a window does, and puts those folders back between the two.
 */
final class BothPrograms implements AutoCloseable {

    private static final int LIMIT_SECONDS = 60;

    /** What a program may change of the account and of the organization's repository. */
    private static final List<String> STATE =
            List.of("config", "data", "state", "organization", "repositories");

    private final Path dir;

    /** Holds the sockets: below {@link #dir} their paths are longer than a socket takes. */
    private final Path run;

    private final Map<String, String> variables = new HashMap<>();

    private boolean startsItself;

    /**
     * What a program answered: its exit code and its two outputs, its own name made one, the age of
     * the kept state, which grows between two starts, taken out, and the day it ran on, which may
     * end between them, said as {@code today}.
     *
     * @param exit The exit code.
     * @param out What it said on standard output.
     * @param err What it said on standard error.
     */
    record Answer(int exit, String out, String err) {

        /** The answer read as JSON. */
        Map<String, @Nullable Object> fields() {
            final Map<String, @Nullable Object> fields = new LinkedHashMap<>();
            ((Map<?, ?>) Json.parse(out.strip()))
                    .forEach((name, value) -> fields.put(String.valueOf(name), value));
            return fields;
        }
    }

    /**
     * Constructor.
     *
     * @param dir Where the account's folders lie, as {@code RegistryCheckout} lays them out.
     */
    BothPrograms(final Path dir) throws IOException {
        this.dir = dir;
        this.run = Files.createTempDirectory("p");
    }

    /**
     * Sets a variable of the programs' environment.
     *
     * @param name Its name.
     * @param value Its value.
     */
    void variable(final String name, final String value) {
        variables.put(name, value);
    }

    /**
     * Lets a program start itself, as git's helper and as what reads the organization anew behind
     * an answer; without it both start nothing, so no program outlives its answer.
     */
    void startThemselves() {
        startsItself = true;
    }

    /**
     * Writes the program as one file, which it names to git as its own.
     *
     * @param program Its main class.
     * @return The file.
     */
    Path binary(final Class<?> program) throws IOException {
        final Path binary = dir.resolve("binary");
        Files.writeString(
                binary,
                "#!/bin/sh\nexec '"
                        + Path.of(System.getProperty("java.home"), "bin/java")
                        + "' -XX:TieredStopAtLevel=1 -XX:+UseSerialGC"
                        + " --enable-native-access=ALL-UNNAMED -cp '"
                        + System.getProperty("java.class.path")
                        + "' "
                        + program.getName()
                        + " \"$@\"\n");
        Files.setPosixFilePermissions(binary, PosixFilePermissions.fromString("rwx------"));
        return binary;
    }

    @Override
    public void close() throws IOException {
        delete(run);
    }

    /** Keeps the account and the organization as they are now. */
    void keep() throws IOException {
        copy(dir, Files.createDirectory(dir.resolve("kept")));
    }

    /** Puts back what {@link #keep()} kept. */
    void restore() throws IOException {
        for (final String each : STATE) {
            delete(dir.resolve(each));
        }
        copy(dir.resolve("kept"), dir);
    }

    private static void copy(final Path from, final Path to) throws IOException {
        for (final String each : STATE) {
            final Path root = from.resolve(each);
            if (!Files.exists(root)) {
                continue;
            }
            Files.walkFileTree(
                    root,
                    new SimpleFileVisitor<>() {
                        @Override
                        public FileVisitResult preVisitDirectory(
                                final Path folder, final BasicFileAttributes attributes)
                                throws IOException {
                            Files.copy(
                                    folder,
                                    to.resolve(from.relativize(folder)),
                                    StandardCopyOption.COPY_ATTRIBUTES);
                            return FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult visitFile(
                                final Path file, final BasicFileAttributes attributes)
                                throws IOException {
                            Files.copy(
                                    file,
                                    to.resolve(from.relativize(file)),
                                    java.nio.file.LinkOption.NOFOLLOW_LINKS,
                                    StandardCopyOption.COPY_ATTRIBUTES);
                            return FileVisitResult.CONTINUE;
                        }
                    });
        }
    }

    private static void delete(final Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        Files.walkFileTree(
                root,
                new SimpleFileVisitor<>() {
                    @Override
                    public FileVisitResult visitFile(
                            final Path file, final BasicFileAttributes attributes)
                            throws IOException {
                        Files.delete(file);
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult postVisitDirectory(
                            final Path folder, final @Nullable IOException failure)
                            throws IOException {
                        Files.delete(folder);
                        return FileVisitResult.CONTINUE;
                    }
                });
    }

    /**
     * Starts a program and waits for its answer.
     *
     * @param program Its main class.
     * @param arguments Its arguments.
     * @return What it answered.
     */
    Answer ask(final Class<?> program, final String... arguments) throws Exception {
        return askWith("", program, arguments);
    }

    /**
     * Starts a program with something on its standard input and waits for its answer.
     *
     * @param input What it reads there.
     * @param program Its main class.
     * @param arguments Its arguments.
     * @return What it answered.
     */
    Answer askWith(final String input, final Class<?> program, final String... arguments)
            throws Exception {
        final List<String> command =
                new ArrayList<>(
                        List.of(
                                Path.of(System.getProperty("java.home"), "bin/java").toString(),
                                "-XX:TieredStopAtLevel=1",
                                "-XX:+UseSerialGC",
                                "--enable-native-access=ALL-UNNAMED",
                                "-Dporelo.binary=" + (startsItself ? binary(program) : "/bin/true"),
                                "-Dporelo.packaged.root=" + dir.resolve("packaged"),
                                "-cp",
                                System.getProperty("java.class.path"),
                                program.getName()));
        command.addAll(List.of(arguments));
        final Path out = Files.createTempFile(dir, "out", ".txt");
        final Path err = Files.createTempFile(dir, "err", ".txt");
        final ProcessBuilder start =
                new ProcessBuilder(command)
                        .redirectOutput(out.toFile())
                        .redirectError(err.toFile());
        start.environment().clear();
        start.environment()
                .putAll(
                        Map.of(
                                "HOME", dir.toString(),
                                "PATH", dir.resolve("path") + ":/usr/bin:/bin",
                                "XDG_CONFIG_HOME", dir.resolve("config").toString(),
                                "XDG_DATA_HOME", dir.resolve("data").toString(),
                                "XDG_STATE_HOME", dir.resolve("state").toString(),
                                "XDG_RUNTIME_DIR", run.toString()));
        start.environment().putAll(variables);
        final LocalDate began = LocalDate.now(ZoneOffset.UTC);
        final Process process = start.start();
        try (OutputStream given = process.getOutputStream()) {
            given.write(input.getBytes(StandardCharsets.UTF_8));
        }
        if (!process.waitFor(LIMIT_SECONDS, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new AssertionError(program.getSimpleName() + " did not end");
        }
        return answer(
                process.exitValue(),
                Files.readString(out),
                Files.readString(err),
                began,
                LocalDate.now(ZoneOffset.UTC));
    }

    /** What a program that ran from one day to the same or the next one answered. */
    static Answer answer(
            final int exit,
            final String out,
            final String err,
            final LocalDate began,
            final LocalDate ended) {
        return new Answer(
                exit,
                settled(out, began, ended).replaceAll("\"age_seconds\":[0-9]+,?", ""),
                settled(err, began, ended));
    }

    private static String settled(final String said, final LocalDate began, final LocalDate ended) {
        // A day of its own, never the one a moment or a change's id begins with.
        return said.replace("porelo-client", "porelo")
                .replaceAll("(?<![-\\w])(" + began + "|" + ended + ")(?![-\\w])", "today");
    }
}
