package org.fuin.porelo.testing;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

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
        try (Stream<Path> files = Files.walk(root)) {
            return files.filter(path -> path.endsWith("pom.xml"))
                    .filter(path -> !root.relativize(path).toString().contains("target/"))
                    .filter(path -> !root.relativize(path).toString().contains("node_modules/"))
                    .toList();
        }
    }
}
