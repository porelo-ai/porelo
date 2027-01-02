package org.fuin.porelo.host;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Git fixtures confined to JUnit's temporary trees; never the checkout or another repository. */
final class ProjectTestGit {
    private ProjectTestGit() {}

    /** Commits a file of bytes no packing makes smaller onto a bare repository's branch. */
    static void large(Path bare, String branch, int bytes) throws IOException {
        final byte[] content = new byte[bytes];
        new java.util.Random(7).nextBytes(content);
        final Path file = Files.write(bare.resolveSibling(bare.getFileName() + ".large"), content);
        final String blob = git(bare, "hash-object", "-w", file.toString());
        git(bare, "read-tree", "--empty");
        git(bare, "update-index", "--add", "--cacheinfo", "100644," + blob + ",large");
        final String made =
                git(bare, "commit-tree", git(bare, "write-tree"), "-p", branch, "-m", "large");
        git(bare, "update-ref", branch, made);
    }

    /** Gives a bare repository so many branches more, all at one commit. */
    static void branches(Path bare, String commit, int count) throws IOException {
        git(bare, "pack-refs", "--all");
        final var packed = new StringBuilder();
        for (int i = 0; i < count; i++) {
            packed.append(commit).append(" refs/heads/many/%07d\n".formatted(i));
        }
        // Without the line that calls them sorted, git sorts them itself.
        final Path file = bare.resolve("packed-refs");
        final String before =
                Files.readAllLines(file).stream()
                        .filter(line -> !line.startsWith("#") && !line.contains("refs/heads/many/"))
                        .collect(java.util.stream.Collectors.joining("\n"));
        Files.writeString(file, packed + before + "\n");
    }

    static String git(Path path, String... arguments) throws IOException {
        final var argv = new ArrayList<>(List.of("/usr/bin/git", "-C", path.toString()));
        argv.addAll(List.of(arguments));
        final var result =
                new HostPrograms(Duration.ofSeconds(30), 1024 * 1024, Path::of)
                        .run(
                                argv,
                                new byte[0],
                                Map.of(
                                        "PATH",
                                        "/usr/bin:/bin",
                                        "LC_ALL",
                                        "C",
                                        "GIT_CONFIG_GLOBAL",
                                        "/dev/null",
                                        "GIT_CONFIG_NOSYSTEM",
                                        "1",
                                        "GIT_AUTHOR_NAME",
                                        "test",
                                        "GIT_AUTHOR_EMAIL",
                                        "test@example.org",
                                        "GIT_COMMITTER_NAME",
                                        "test",
                                        "GIT_COMMITTER_EMAIL",
                                        "test@example.org"));
        if (result.exitCode() != 0) {
            throw new AssertionError("Fixture Git failed: " + List.of(arguments));
        }
        return result.output().strip();
    }
}
