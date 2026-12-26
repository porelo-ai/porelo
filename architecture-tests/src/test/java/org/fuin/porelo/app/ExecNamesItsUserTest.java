package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Keeps every {@code podman exec} in {@code Podman.exec}, which always names the user it runs as.
 *
 * <p>A task's container is created as root, so an exec that named no user would run as root with
 * the two capabilities it adds back. Every exec goes through {@code Podman.exec}; a new exec
 * spelled anywhere else in the runtime's or the apps' main code fails here. A source scan, since
 * what it looks for is a string literal, which no class file rule sees.
 */
class ExecNamesItsUserTest {

    /** The one line that spells an exec, by its file and its text. */
    private static final String THE_ONE_EXEC =
            "runtime/src/main/java/org/fuin/porelo/runtime/Podman.java:"
                    + " new ArrayList<>(List.of(\"exec\", \"--user\","
                    + " named ? user : ROOT_USER));";

    private static final Pattern SPELLED = Pattern.compile("\"exec\"|\"podman exec");

    @Test
    void noExecInPodmanOrTheAppsLeavesItsUserToTheContainer() throws IOException {
        final Path root = RepositoryFiles.root();
        final List<Path> sources = sources(root);
        assertThat(sources)
                .as("the runtime's and the apps' main sources")
                .contains(root.resolve("runtime/src/main/java/org/fuin/porelo/runtime/Podman.java"))
                .contains(
                        root.resolve("apps/app/src/main/java/org/fuin/porelo/app/PoreloCli.java"));
        final List<String> found = new ArrayList<>();
        for (final Path source : sources) {
            for (final String line : spelled(Files.readString(source, StandardCharsets.UTF_8))) {
                found.add(root.relativize(source) + ": " + line);
            }
        }

        assertThat(found).as("the lines that spell an exec").containsExactly(THE_ONE_EXEC);
    }

    @Test
    void theScanFindsAPlantedExecAndLeavesProseAlone() {
        assertThat(
                        spelled(
                                String.join(
                                        "\n",
                                        "runner.run(Command.of(\"podman\", \"exec\", name));",
                                        "\"podman exec \" + name",
                                        "// \"exec\" in a comment",
                                        "/**\n * \"podman exec\" in Javadoc\n */",
                                        "/* \"exec\" */ String s = \"/*\"; // \"podman exec\"",
                                        "String t = \"\"\"\n    /* no comment\n    \"\"\";",
                                        "/* old */ run(\"exec\");")))
                .containsExactly(
                        "runner.run(Command.of(\"podman\", \"exec\", name));",
                        "\"podman exec \" + name",
                        "run(\"exec\");");
    }

    /** The lines of a source's code that spell an exec. */
    private static List<String> spelled(final String source) {
        final List<String> found = new ArrayList<>();
        for (final String each : JavaSource.withoutComments(source).split("\n", -1)) {
            final String line = each.strip();
            if (SPELLED.matcher(line).find()) {
                found.add(line);
            }
        }
        return found;
    }

    private static List<Path> sources(final Path root) throws IOException {
        final List<Path> sources = new ArrayList<>();
        for (final String module : List.of("runtime", "apps")) {
            try (Stream<Path> walk = Files.walk(root.resolve(module))) {
                walk.filter(path -> path.toString().endsWith(".java"))
                        .filter(path -> path.toString().contains("/src/main/java/"))
                        .filter(path -> !path.toString().contains("/target/"))
                        .forEach(sources::add);
            }
        }
        return sources;
    }
}
