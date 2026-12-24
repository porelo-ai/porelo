package org.fuin.porelo.app;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

/** The product's main source files as the scans of process starts read them. */
final class MainSources {

    /** The folder of a module's main sources, below the module. */
    static final String MAIN = "/src/main/java/";

    /** What starts a process or hands a command to a runner. */
    static final Pattern START =
            Pattern.compile(
                    "ProcessBuilder|CommandRunner|Command\\.of|\\.exec\\(|HostPrograms"
                            + "|SystemProgram|checked\\(|GitSubprocess|new Command"
                            + "|\\.run\\(|\\.command\\(|runner\\(");

    /** Folders whose main code is test or acceptance tooling, not the product. */
    private static final List<String> OUT_OF_SCOPE =
            List.of("acceptance/", "apps/app-test-support/");

    private MainSources() {}

    /** The main source files of the product below a folder. */
    static List<Path> of(final Path root) throws IOException {
        return RepositoryFiles.of(root).stream().filter(file -> isOne(root, file)).toList();
    }

    /** A file's path below the folder, as the lists name it. */
    static String name(final Path root, final Path file) {
        return root.relativize(file).toString().replace('\\', '/');
    }

    /** A file's code, its comments stripped. */
    static String code(final Path file) {
        try {
            return JavaSource.withoutComments(Files.readString(file, StandardCharsets.UTF_8));
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private static boolean isOne(final Path root, final Path file) {
        final String path = name(root, file);
        return Files.isRegularFile(file)
                && path.endsWith(".java")
                && ("/" + path).contains(MAIN)
                && OUT_OF_SCOPE.stream().noneMatch(path::startsWith);
    }
}
