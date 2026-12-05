package org.fuin.porelo.app;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;

/** Architecture scans never enter build output or another checkout kept in a hidden directory. */
final class RepositoryFiles {

    /** A file that lies at one place in this repository: this module's pom, below the root. */
    static final String MARKER = "architecture-tests/pom.xml";

    private RepositoryFiles() {}

    /**
     * The repository's root, one level up from this module, refused unless this module's pom lies
     * below it: a scan of the wrong folder finds nothing and passes.
     *
     * @return The root.
     */
    static Path root() {
        // Surefire runs with the module directory as the working directory.
        final Path root = Path.of("").toAbsolutePath().getParent();
        if (root == null || !Files.isRegularFile(root.resolve(MARKER))) {
            throw new IllegalStateException(
                    "Not this repository's root, no " + MARKER + " below it: " + root);
        }
        return root;
    }

    static List<Path> of(Path root) throws IOException {
        final List<Path> files = new ArrayList<>();
        Files.walkFileTree(
                root,
                new SimpleFileVisitor<>() {
                    @Override
                    public FileVisitResult preVisitDirectory(
                            Path directory, BasicFileAttributes attributes) {
                        final String name = directory.getFileName().toString();
                        return !directory.equals(root)
                                        && (name.equals("target") || name.startsWith("."))
                                ? FileVisitResult.SKIP_SUBTREE
                                : FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                        files.add(file);
                        return FileVisitResult.CONTINUE;
                    }
                });
        return List.copyOf(files);
    }
}
