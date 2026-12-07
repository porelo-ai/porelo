package org.fuin.porelo.testing;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The Maven executions this tree's poms declare: a check of what an execution runs and a check of
 * what the documents tell a person to run read them alike.
 */
public final class PomExecutions {

    /** An execution of a pom: its id as group 1, its body as group 2. */
    public static final Pattern EXECUTION =
            Pattern.compile("<execution>\\s*<id>([^<]+)</id>(.*?)</execution>", Pattern.DOTALL);

    private PomExecutions() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Returns every pom under the root, none from a build's output or a node module.
     *
     * @param root The tree's root.
     * @return The poms.
     * @throws IOException If the tree cannot be walked.
     */
    public static List<Path> poms(final Path root) throws IOException {
        // A build's output is never entered: tests of other modules make and delete folders there
        // while this walk runs, and a folder gone between listing and entering would fail it.
        final List<Path> found = new ArrayList<>();
        Files.walkFileTree(
                root,
                new SimpleFileVisitor<>() {
                    @Override
                    public FileVisitResult preVisitDirectory(
                            final Path dir, final BasicFileAttributes attributes) {
                        final Path name = dir.getFileName();
                        return name != null
                                        && (name.toString().equals("target")
                                                || name.toString().equals("node_modules"))
                                ? FileVisitResult.SKIP_SUBTREE
                                : FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFile(
                            final Path file, final BasicFileAttributes attributes) {
                        if (file.endsWith("pom.xml")) {
                            found.add(file);
                        }
                        return FileVisitResult.CONTINUE;
                    }
                });
        return List.copyOf(found);
    }
}
