package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Keeps the programs that enforce a task's network block, {@code nsenter} and {@code nft}, spelled
 * only where the block is enforced: in the hooks and in shield.
 *
 * <p>Shield counts as the nft implementation because its package holds the ruleset, the live sets'
 * editor and the one way into a task's namespace behind the enforcement interface. Two more places
 * are allowed: the messaging helpers' transport fence, which fences a helper in its own pasta
 * namespace, and the rule of a build's network. Neither is a task's block. Everything else asks the
 * enforcement, so a new spelling elsewhere fails here.
 *
 * <p>A source scan of string literals, never of comments, since comments name the programs in many
 * files. A literal counts when it is exactly a program's name or begins with it and a space: a file
 * name such as {@code ruleset.nft}, a marker such as {@code porelo-hook-nft} and a message that
 * mentions a program are no hits.
 */
class NetworkProgramsPlaceTest {

    /** Where the programs may be spelled, each with why. */
    private static final List<String> ALLOWED =
            List.of(
                    // The hooks load the block into a task as its container starts.
                    "hooks/src/main/java/",
                    // The nft implementation of the enforcement.
                    "shield/src/main/java/org/fuin/porelo/shield/",
                    // A messaging helper's own fence in its own namespace, not a task's block.
                    "apps/app-messaging/src/main/java/org/fuin/porelo/app/messaging/"
                            + "TransportFence.java",
                    // The rule of a build's network, in the namespace podman's networks share: no
                    // task's block, and no process of a task is in it.
                    "containers/src/main/java/org/fuin/porelo/containers/PodmanEngine.java");

    private static final Pattern LITERAL = Pattern.compile("\"((?:[^\"\\\\]|\\\\.)*)\"");

    private static final Pattern PROGRAM = Pattern.compile("(nsenter|nft)( .*)?");

    @Test
    void noMainSourceOutsideTheBlocksPlacesSpellsItsPrograms() throws IOException {
        final Path root = RepositoryFiles.root();
        final List<String> found = new ArrayList<>();
        final List<String> allowed = new ArrayList<>();
        for (final Path source : sources(root)) {
            final String relative = root.relativize(source).toString();
            for (final String line : spelled(Files.readString(source, StandardCharsets.UTF_8))) {
                (ALLOWED.stream().anyMatch(relative::startsWith) ? allowed : found)
                        .add(relative + ": " + line);
            }
        }

        assertThat(allowed)
                .as("the scan sees the programs where they belong")
                .anyMatch(line -> line.startsWith("hooks/src/main/java/"))
                .anyMatch(line -> line.startsWith("shield/src/main/java/"));
        assertThat(found).as("the lines that spell nsenter or nft elsewhere").isEmpty();
    }

    @Test
    void theScanFindsAPlantedProgramAndLeavesProseFilesAndMarkersAlone() {
        assertThat(
                        spelled(
                                String.join(
                                        "\n",
                                        "runner.run(Command.of(\"nft\", \"list\", \"ruleset\"));",
                                        "binary(\"nsenter\", \"nsenter\", \"reason\"),",
                                        "final String line = \"nft add element netdev porelo\";",
                                        "state.resolve(\"ruleset.nft\")",
                                        "hooks.resolve(\"porelo-hook-nft\")",
                                        "\"a container comes up with no nft ruleset\"",
                                        "\"nftset\"",
                                        "// Command.of(\"nft\") in a comment",
                                        "/**\n * {@code \"nsenter\"} in Javadoc\n */",
                                        "String s = \"\"\"\n    /* no comment\n    \"\"\";",
                                        "/* Command.of(\"nft\") */ x(); // \"nsenter\"")))
                .containsExactly(
                        "runner.run(Command.of(\"nft\", \"list\", \"ruleset\"));",
                        "binary(\"nsenter\", \"nsenter\", \"reason\"),",
                        "final String line = \"nft add element netdev porelo\";");
    }

    /** The lines of a source's code that spell a program in a literal. */
    private static List<String> spelled(final String source) {
        final List<String> found = new ArrayList<>();
        for (final String each : JavaSource.withoutComments(source).split("\n", -1)) {
            final String line = each.strip();
            final Matcher literal = LITERAL.matcher(line);
            while (literal.find()) {
                if (PROGRAM.matcher(literal.group(1)).matches()) {
                    found.add(line);
                    break;
                }
            }
        }
        return found;
    }

    private static List<Path> sources(final Path root) throws IOException {
        final List<Path> sources =
                RepositoryFiles.of(root).stream()
                        .filter(path -> path.toString().endsWith(".java"))
                        .filter(path -> path.toString().contains("/src/main/java/"))
                        .toList();
        assertThat(sources)
                .as("every module's main sources")
                .contains(
                        root.resolve(
                                "apps/app/src/main/java/org/fuin/porelo/app/MachineReadiness.java"))
                .contains(root.resolve("hooks/src/main/java/org/fuin/porelo/hooks/NftHook.java"));
        return sources;
    }
}
