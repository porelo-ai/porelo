package org.fuin.porelo.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Keeps the tests that read this tree's pages in this module, so that the run of the documents
 * alone runs every one of them.
 *
 * <p>A test that reads a page under {@code doc/}, {@code mkdocs.yml}, {@code AGENTS.md}, a {@code
 * README.md} or another Markdown file of the tree from another module would be left out of that
 * run, and the run would stay green while the page it checks is broken. So every test source
 * outside this module that names such a file in a string literal fails here, unless it is listed
 * below with the reason it may: most name a file of a repository or folder the test makes for
 * itself. Each is listed with the number of page literals it holds, so a page read added to a
 * listed file fails like one added to any other. A file listed that no longer names one, or whose
 * count changed, fails too.
 *
 * <p>What counts is a path-like literal: one with no white space that does not begin with {@code
 * /}. An absolute path names a file on a machine, such as {@code /usr/share/doc/porelo}, and a
 * literal with white space is prose, such as a license field; neither is a page of this tree.
 */
class PagesReadHereTest {

    /** A literal, its escapes kept. */
    private static final Pattern LITERAL = Pattern.compile("\"((?:[^\"\\\\]|\\\\.)*)\"");

    /** In a path-like literal: {@code doc} or {@code mkdocs.yml} as a part, or a Markdown file. */
    private static final Pattern PAGE = Pattern.compile("(^|/)(doc|mkdocs\\.yml)(/|$)|\\.md$");

    private static final Pattern NOT_A_PATH = Pattern.compile("^/|\\s");

    private static final String FIXTURE =
            "names a file of a repository or folder the test makes, not a page of this tree";

    /** The test sources outside this module that may name a page, each with why. */
    private static final Map<String, Allowed> MAY =
            Map.ofEntries(
                    fixture(
                            2,
                            "acceptance/kit/src/test/java/org/fuin/porelo/acceptance/ReviewStepGuardsTest.java"),
                    fixture(
                            6,
                            "agents/stub/src/test/java/org/fuin/porelo/agent/impl/stub/StubAgentTest.java"),
                    fixture(
                            3,
                            "apps/app/src/test/java/org/fuin/porelo/app/task/StartCheckTest.java"),
                    fixture(
                            2,
                            "apps/app/src/test/java/org/fuin/porelo/app/GateReviewCommandTest.java"),
                    Map.entry(
                            "apps/app/src/test/java/org/fuin/porelo/app/model/BuildStatusCommandTest.java",
                            new Allowed(
                                    1,
                                    "a page Porelo's own refusal names, read from the command's"
                                            + " output")),
                    fixture(
                            6,
                            "apps/app/src/test/java/org/fuin/porelo/app/model/UnhandedWorkTest.java"),
                    fixture(
                            18,
                            "apps/app/src/test/java/org/fuin/porelo/app/task/TaskWorkspaceTest.java"),
                    fixture(
                            10,
                            "apps/app/src/test/java/org/fuin/porelo/app/task/TaskRunCommandPlacesTest.java"),
                    fixture(
                            3,
                            "apps/app/src/test/java/org/fuin/porelo/app/task/TaskRunCommandSupport.java"),
                    fixture(2, "apps/app/src/test/java/org/fuin/porelo/app/LooseFilesTest.java"),
                    fixture(
                            2,
                            "apps/app/src/test/java/org/fuin/porelo/app/model/GateRejectCommandTest.java"),
                    fixture(26, "apps/app/src/test/java/org/fuin/porelo/app/TaskGivenTest.java"),
                    fixture(1, "apps/app/src/test/java/org/fuin/porelo/app/TaskRefreshTest.java"),
                    fixture(
                            1,
                            "apps/app/src/test/java/org/fuin/porelo/app/task/TaskGuideTest.java"),
                    fixture(
                            2,
                            "apps/app/src/test/java/org/fuin/porelo/app/gate/CheckoutApprovalTest.java"),
                    fixture(
                            3,
                            "daemon/src/test/java/org/fuin/porelo/daemon/McpTaskSocketsTest.java"),
                    fixture(
                            3,
                            "daemon/src/test/java/org/fuin/porelo/daemon/GateReviewCutTest.java"),
                    fixture(3, "daemon/src/test/java/org/fuin/porelo/daemon/PoreloDaemonTest.java"),
                    fixture(
                            2,
                            "gate/src/test/java/org/fuin/porelo/gate/SeveralRepositoriesTest.java"),
                    fixture(
                            4,
                            "gate/src/test/java/org/fuin/porelo/gate/PendingReviewReaderTest.java"),
                    fixture(3, "gate/src/test/java/org/fuin/porelo/gate/SecretScanTest.java"),
                    fixture(1, "gate/src/test/java/org/fuin/porelo/gate/ReviewRankingTest.java"),
                    fixture(
                            1,
                            "gate/src/test/java/org/fuin/porelo/gate/review/ReviewSarifTest.java"),
                    fixture(
                            1,
                            "organization/git-tree/src/test/java/org/fuin/porelo/organization/gittree/ProjectFileCheckoutTest.java"),
                    fixture(
                            1,
                            "organization/git-tree/src/test/java/org/fuin/porelo/organization/gittree/RepositoryFileJudgeTest.java"),
                    fixture(
                            10,
                            "host/src/test/java/org/fuin/porelo/host/HostProjectFollowCentralTest.java"),
                    fixture(
                            2,
                            "host/src/test/java/org/fuin/porelo/host/HostProjectAdvanceTest.java"),
                    fixture(2, "runtime/src/test/java/org/fuin/porelo/runtime/CommitHookTest.java"),
                    fixture(
                            4,
                            "acceptance/legs/src/test/java/org/fuin/porelo/legs/DeployTest.java"),
                    fixture(
                            20,
                            "architecture-tests/src/test/java/org/fuin/porelo/app/KeywordFreeTest.java"),
                    fixture(
                            29,
                            "architecture-tests/src/test/java/org/fuin/porelo/app/KeywordExceptions.java"),
                    fixture(
                            3,
                            "architecture-tests/src/test/java/org/fuin/porelo/app/WireHoldsNoHostListTest.java"),
                    Map.entry(
                            "ci-check/src/test/java/org/fuin/porelo/ci/WholeSuiteProfileTest.java",
                            new Allowed(
                                    1,
                                    "a scan of every page for a command that runs the probes"
                                            + " beside the whole suite, by the file's ending")));

    private static Map.Entry<String, Allowed> fixture(final int literals, final String file) {
        return Map.entry(file, new Allowed(literals, FIXTURE));
    }

    /**
     * A test source that may name pages, and how many page literals it holds today, so that a page
     * read added to it fails like one added to a source not listed.
     */
    private record Allowed(int literals, String reason) {}

    @Test
    void noTestOutsideThisModuleReadsAPageUnlessListed() throws IOException {
        assertThat(deviations(scan(root()), MAY))
                .as(
                        "test sources outside docs-check whose page literals differ from the list:"
                                + " move the test here, or list it with its reason and count")
                .isEmpty();
    }

    @Test
    void aPageReadAddedToAListedSourceIsFoundLikeOneInAnyOther() {
        final Map<String, Allowed> may = Map.of("a/Listed.java", new Allowed(2, FIXTURE));

        assertThat(deviations(Map.of("a/Listed.java", List.of("1: doc", "1: x.md")), may))
                .as("a listed source with the literals it is listed with")
                .isEmpty();
        assertThat(
                        deviations(
                                Map.of("a/Listed.java", List.of("1: doc", "1: x.md", "9: y.md")),
                                may))
                .as("a listed source that gained a page literal")
                .containsOnlyKeys("a/Listed.java");
        assertThat(deviations(Map.of(), may))
                .as("a listed source that names no page any more")
                .containsOnlyKeys("a/Listed.java");
        assertThat(deviations(Map.of("b/Other.java", List.of("1: z.md")), may))
                .as("a source not listed")
                .containsOnlyKeys("a/Listed.java", "b/Other.java");
    }

    /** By file, what differs between the page literals found and the count the list allows. */
    private static Map<String, String> deviations(
            final Map<String, List<String>> found, final Map<String, Allowed> may) {
        final Map<String, String> deviations = new TreeMap<>();
        found.forEach(
                (file, literals) -> {
                    final Allowed allowed = may.get(file);
                    if (allowed == null) {
                        deviations.put(file, "not listed: " + literals);
                    } else if (allowed.literals() != literals.size()) {
                        deviations.put(
                                file,
                                "listed with "
                                        + allowed.literals()
                                        + " page literals, holds "
                                        + literals);
                    }
                });
        may.keySet().stream()
                .filter(file -> !found.containsKey(file))
                .forEach(file -> deviations.put(file, "listed, names no page"));
        return deviations;
    }

    @Test
    void theScanReadsEveryModulesTestsButThisOne() throws IOException {
        final Path root = root();
        final List<Path> sources = sources(root);
        assertThat(sources)
                .as("the test sources found under %s", root)
                .isNotEmpty()
                .contains(
                        root.resolve(
                                "apps/app/src/test/java/org/fuin/porelo/app/model/BuildStatusCommandTest.java"))
                .noneMatch(path -> root.relativize(path).startsWith("docs-check"));
    }

    @Test
    void theScanFindsAPlantedReadAndLeavesProseAndMachinesAlone(@TempDir final Path root)
            throws IOException {
        final Path planted = root.resolve("module/src/test/java/Planted.java");
        Files.createDirectories(planted.getParent());
        Files.writeString(
                planted,
                String.join(
                        "\n",
                        "class Planted {",
                        "  String a = read(Path.of(\"..\", \"doc\", \"page.md\"));",
                        "  String b = read(Path.of(\"../AGENTS.md\"));",
                        "  String c = read(Path.of(\"mkdocs.yml\"));",
                        "  String d = \"/usr/share/doc/porelo/copyright\";",
                        "  String e = \"SEE LICENSE IN README.md\";",
                        "  // read(Path.of(\"../doc/page.md\"));",
                        "}"));

        assertThat(scan(root))
                .containsOnlyKeys("module/src/test/java/Planted.java")
                .extractingByKey("module/src/test/java/Planted.java")
                .asList()
                .containsExactly("2: doc", "2: page.md", "3: ../AGENTS.md", "4: mkdocs.yml");
    }

    /** The tree's root, refused unless this module lies below it. */
    private static Path root() {
        final Path root = Path.of("").toAbsolutePath().getParent();
        assertThat(root.resolve("docs-check/pom.xml"))
                .as("this module below the root")
                .isRegularFile();
        return root;
    }

    /** By file, each literal that names a page, with its line number. */
    private static Map<String, List<String>> scan(final Path root) throws IOException {
        final Map<String, List<String>> found = new TreeMap<>();
        for (final Path source : sources(root)) {
            final List<String> lines = Files.readAllLines(source, StandardCharsets.UTF_8);
            final List<String> naming = new ArrayList<>();
            for (int i = 0; i < lines.size(); i++) {
                final String line = lines.get(i).strip();
                if (line.startsWith("*") || line.startsWith("//") || line.startsWith("/*")) {
                    continue;
                }
                final Matcher literal = LITERAL.matcher(line);
                while (literal.find()) {
                    final String text = literal.group(1);
                    if (!NOT_A_PATH.matcher(text).find() && PAGE.matcher(text).find()) {
                        naming.add((i + 1) + ": " + text);
                    }
                }
            }
            if (!naming.isEmpty()) {
                found.put(root.relativize(source).toString(), naming);
            }
        }
        return found;
    }

    /**
     * Every test source of the tree but this module's, none in a build's output or a hidden folder.
     */
    private static List<Path> sources(final Path root) throws IOException {
        final List<Path> sources = new ArrayList<>();
        Files.walkFileTree(
                root,
                new SimpleFileVisitor<>() {
                    @Override
                    public FileVisitResult preVisitDirectory(
                            final Path directory, final BasicFileAttributes attributes) {
                        final String name = directory.getFileName().toString();
                        return !directory.equals(root)
                                        && (name.equals("target")
                                                || name.startsWith(".")
                                                || name.equals("node_modules")
                                                || directory.equals(root.resolve("docs-check")))
                                ? FileVisitResult.SKIP_SUBTREE
                                : FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFile(
                            final Path file, final BasicFileAttributes attributes) {
                        final String name = root.relativize(file).toString();
                        if (name.endsWith(".java") && name.contains("src/test/java/")) {
                            sources.add(file);
                        }
                        return FileVisitResult.CONTINUE;
                    }
                });
        return sources;
    }
}
