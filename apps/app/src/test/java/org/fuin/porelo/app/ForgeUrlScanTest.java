package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Keeps a forge's address out of every new source file or resource of Porelo's modules.
 *
 * <p>A literal that names a forge's API ({@code api.github.com}, {@code /api/v1/}, {@code graphql})
 * is the mark of a forge call. The files that hold one today are named below, each with what it
 * does with it; a file that is not named fails, and a file named that no longer holds one fails
 * too, so the list only shrinks.
 */
class ForgeUrlScanTest {

    private static final List<String> MARKS = List.of("api.github.com", "/api/v1/", "graphql");

    private static final String MAIN = "/src/main/java/";

    /**
     * Every file of a source folder that holds a mark, with the marks it holds and what it does.
     */
    private static final Map<String, Known> KNOWN =
            Map.ofEntries(
                    forgeCall(
                            "apps/app-model" + MAIN + "org/fuin/porelo/app/HostPullRequests.java",
                            "/api/v1/"),
                    forgeCall(
                            "apps/app-model" + MAIN + "org/fuin/porelo/app/HostReviewHeads.java",
                            "/api/v1/"),
                    forgeCall(
                            "apps/app-model"
                                    + MAIN
                                    + "org/fuin/porelo/app/HostPullRequestReader.java",
                            "/api/v1/"),
                    forgeCall(
                            "apps/app-organization"
                                    + MAIN
                                    + "org/fuin/porelo/app/ForgeCardProposals.java",
                            "api.github.com",
                            "/api/v1/"),
                    forgeCall(
                            "apps/app-organization"
                                    + MAIN
                                    + "org/fuin/porelo/app/ForgeRepositoryMaker.java",
                            "api.github.com",
                            "/api/v1/"),
                    forgeCall(
                            "organization/git-tree"
                                    + MAIN
                                    + "org/fuin/porelo/organization/gittree/ForgeReadKey.java",
                            "api.github.com"),
                    forgeCall(
                            "organization/git-tree"
                                    + MAIN
                                    + "org/fuin/porelo/organization/gittree/HttpForgeAdmin.java",
                            "api.github.com"),
                    forgeCall(
                            "organization/git-tree"
                                    + MAIN
                                    + "org/fuin/porelo/organization/gittree/HttpForgeDirectory.java",
                            "api.github.com",
                            "/api/v1/"),
                    entry(
                            "host" + MAIN + "org/fuin/porelo/host/ProjectCentralCheck.java",
                            "a forge call through HttpForgeAdmin (the organization's repositories"
                                    + " by its API); the mark is in the words of a refusal",
                            "/api/v1/"),
                    entry(
                            "host" + MAIN + "org/fuin/porelo/host/ForgeRoutes.java",
                            "no call: the host's own routes to its local forge, paths it refuses to"
                                    + " pass",
                            "/api/v1/"),
                    entry(
                            "core" + MAIN + "org/fuin/porelo/core/project/Builds.java",
                            "no call: compares two hosts of an address",
                            "api.github.com"),
                    entry(
                            "builds/api/src/main/resources/org/fuin/porelo/build/api/"
                                    + "org.fuin.porelo.Review2.varlink",
                            "no call: the contract's documentation of the base a reader derives",
                            "api.github.com"),
                    entry(
                            "wire/src/main/resources/varlink/org.fuin.porelo.Tasks1/"
                                    + "35-gate.varlink",
                            "no call: the contract's documentation of the path a pull request page"
                                    + " asks",
                            "/api/v1/"));

    /** What a known file holds and what it does with it. */
    private record Known(List<String> marks, String reason) {}

    private static Map.Entry<String, Known> forgeCall(final String file, final String... marks) {
        return entry(file, "a forge call", marks);
    }

    private static Map.Entry<String, Known> entry(
            final String file, final String reason, final String... marks) {
        return Map.entry(file, new Known(List.of(marks), reason));
    }

    @Test
    void noSourceFileButTheKnownOnesHoldsAForgeAddress() {
        final Path root = root();

        final Map<String, List<String>> found = scan(root);

        assertThat(found)
                .as("the files of a source folder that hold a forge address, with their marks")
                .isEqualTo(
                        KNOWN.entrySet().stream()
                                .collect(
                                        Collectors.toMap(
                                                Map.Entry::getKey,
                                                entry -> entry.getValue().marks())));
    }

    @Test
    void theScanFindsAKnownHit() {
        final Map<String, List<String>> found = scan(root());

        assertThat(found)
                .as("the scan of this repository")
                .containsEntry(
                        "apps/app-model/src/main/java/org/fuin/porelo/app/HostPullRequests.java",
                        List.of("/api/v1/"));
    }

    @Test
    void theScanFindsAPlantedAddress(@TempDir final Path directory) throws IOException {
        final Path file = directory.resolve("module/src/main/java/Planted.java");
        Files.createDirectories(file.getParent());
        Files.writeString(
                file,
                "class Planted { String api = \"https://api.github.com/repos\"; }\n",
                StandardCharsets.UTF_8);

        assertThat(scan(directory))
                .as("the scan of a folder with a planted file")
                .containsOnlyKeys("module/src/main/java/Planted.java");
    }

    @Test
    void theScanFindsAPlantedAddressInAResourceAndEachMarkOfAFile(@TempDir final Path directory)
            throws IOException {
        final Path file = directory.resolve("module/src/main/resources/planted.yml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "a: api.github.com\nb: /api/v1/\n", StandardCharsets.UTF_8);

        assertThat(scan(directory))
                .as("the scan of a folder with a planted resource")
                .containsOnly(
                        Map.entry(
                                "module/src/main/resources/planted.yml",
                                List.of("api.github.com", "/api/v1/")));
    }

    @Test
    void theScanLeavesATestFolderAlone(@TempDir final Path directory) throws IOException {
        final Path file = directory.resolve("module/src/test/java/Planted.java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "class Planted { String api = \"/api/v1/\"; }\n");

        assertThat(scan(directory)).as("the scan of a folder with a test file").isEmpty();
    }

    /** The repository's root: two levels up from this module, which is {@code apps/app}. */
    private static Path root() {
        return Path.of("").toAbsolutePath().getParent().getParent();
    }

    private static Map<String, List<String>> scan(final Path root) {
        try (Stream<Path> files = Files.walk(root)) {
            return files
                    .filter(ForgeUrlScanTest::isCoreSource)
                    .filter(file -> !isOutside(root, file))
                    .collect(
                            Collectors.toMap(
                                    file -> root.relativize(file).toString(),
                                    ForgeUrlScanTest::marks))
                    .entrySet()
                    .stream()
                    .filter(entry -> !entry.getValue().isEmpty())
                    .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private static boolean isCoreSource(final Path file) {
        final String path = file.toString().replace('\\', '/');
        return Files.isRegularFile(file)
                && ((path.endsWith(".java") && path.contains("/src/main/java/"))
                        || path.contains("/src/main/resources/"));
    }

    /** Built output and other checkouts under the root are not this repository's sources. */
    private static boolean isOutside(final Path root, final Path file) {
        for (final Path part : root.relativize(file)) {
            final String name = part.toString();
            if (name.equals("target") || name.equals(".claude") || name.equals(".git")) {
                return true;
            }
        }
        return false;
    }

    private static List<String> marks(final Path file) {
        final String text;
        try {
            text =
                    new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1)
                            .toLowerCase(Locale.ROOT);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        return MARKS.stream().filter(text::contains).toList();
    }
}
