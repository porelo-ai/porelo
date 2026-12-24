package org.fuin.porelo.build.api;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Writes the executable a stand-in adapter is started by: a shell launcher that runs a main class
 * on this test's class path, with every value quoted for the shell, so a folder whose name holds a
 * quote works as any other.
 */
final class Launcher {

    private Launcher() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Writes an executable launcher that starts a main class on this test's class path.
     *
     * @param file The executable to write.
     * @param environment The variables set for the main class, by name.
     * @param main The main class.
     * @param arguments The arguments after those the launcher is called with.
     * @return The executable.
     * @throws IOException When it cannot be written.
     */
    static Path write(
            final Path file,
            final Map<String, String> environment,
            final Class<?> main,
            final String... arguments)
            throws IOException {
        return write(
                file,
                environment,
                System.getProperty("java.class.path"),
                main.getName(),
                arguments);
    }

    /**
     * Writes an executable launcher that starts a main class on a class path.
     *
     * @param file The executable to write.
     * @param environment The variables set for the main class, by name.
     * @param classPath The class path.
     * @param main The main class's name.
     * @param arguments The arguments after those the launcher is called with.
     * @return The executable.
     * @throws IOException When it cannot be written.
     */
    static Path write(
            final Path file,
            final Map<String, String> environment,
            final String classPath,
            final String main,
            final String... arguments)
            throws IOException {
        Files.writeString(
                file, "#!/bin/sh\n" + exec(environment, classPath, main, arguments) + "\n");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
        return file;
    }

    /**
     * Returns the shell line that starts a main class on this test's class path.
     *
     * @param environment The variables set for the main class, by name.
     * @param main The main class.
     * @param arguments The arguments after those the line's script is called with.
     * @return The line.
     */
    static String exec(
            final Map<String, String> environment, final Class<?> main, final String... arguments) {
        return exec(environment, System.getProperty("java.class.path"), main.getName(), arguments);
    }

    private static String exec(
            final Map<String, String> environment,
            final String classPath,
            final String main,
            final String... arguments) {
        return Stream.of(
                        environment.entrySet().stream()
                                .map(entry -> entry.getKey() + "=" + quoted(entry.getValue())),
                        Stream.of(
                                "exec",
                                quoted(
                                        Path.of(System.getProperty("java.home"), "bin", "java")
                                                .toString()),
                                // An adapter runs under a bound of memory a JVM's own heap would
                                // pass at once.
                                "-Xmx256m",
                                "-cp",
                                quoted(classPath),
                                quoted(main),
                                "\"$@\""),
                        Stream.of(arguments).map(Launcher::quoted))
                .flatMap(part -> part)
                .collect(Collectors.joining(" "));
    }

    /**
     * Returns a value as one word for the shell, whatever it holds.
     *
     * @param value The value.
     * @return The value between single quotes, each quote of its own written as a quoted one.
     */
    static String quoted(final String value) {
        return "'" + value.replace("'", "'\"'\"'") + "'";
    }
}
