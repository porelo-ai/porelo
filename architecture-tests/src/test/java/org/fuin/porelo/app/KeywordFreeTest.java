package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Keeps the names of trackers, planners, forges, transports, filters and providers out of Porelo: a
 * file's path and every line of its text are split into words, and a word that is one of the twenty
 * below is a hit. Porelo does not know what sits behind the services it starts.
 *
 * <p>A text is split at every character that is not a letter and at each change from lower to upper
 * case, so {@code IssueOrder}, {@code ForgejoScratch}, {@code GITHUB_TOKEN} and {@code github.com}
 * each yield the word, while {@code history}, {@code compile} and {@code issued} do not. Words are
 * compared whole, ignoring case.
 *
 * <p>Left out: {@code host/}, the agents' working files, Porelo's own CI, {@code agents/}, the
 * released changelog, Porelo's own addresses and the third-party download addresses of {@code
 * downloads.yml} and {@code pins/}. An exception names a file and the words it tolerates there, and
 * the reason; an exception that tolerates nothing fails the test, so the list only shrinks.
 */
class KeywordFreeTest {

    /** The words, lower case. */
    static final Set<String> WORDS =
            Set.of(
                    "issue",
                    "issues",
                    "board",
                    "tracker",
                    "story",
                    "sprint",
                    "milestone",
                    "planner",
                    "github",
                    "gitlab",
                    "bitbucket",
                    "forgejo",
                    "matrix",
                    "sluice",
                    "frontend",
                    "claude",
                    "anthropic",
                    "codex",
                    "gemini",
                    "omp");

    /** The paths, relative to the root, a directory or file of which this test does not read. */
    private static final List<String> EXEMPT_PATHS =
            List.of(
                    "host/",
                    "AGENTS.md",
                    "CLAUDE.md",
                    "agents/",
                    "CHANGELOG.md",
                    "changelog/v",
                    // This test and its list of exceptions name the words.
                    "architecture-tests/src/test/java/org/fuin/porelo/app/KeywordFreeTest.java",
                    "architecture-tests/src/test/java/org/fuin/porelo/app/KeywordExceptions.java");

    /** Files whose third-party download addresses are not read, as whole addresses. */
    private static final List<String> ADDRESS_FILES = List.of("downloads.yml", "pins/");

    private static final Pattern OWN_ADDRESS =
            Pattern.compile("(?:github\\.com[/:]porelo-ai|porelo-ai\\.github\\.io)[^\\s\"'<>)]*");

    private static final Pattern ADDRESS = Pattern.compile("https?://[^\\s\"'<>)]+");

    private static final Pattern WORD = Pattern.compile("[A-Z]+(?![a-z])|[A-Z]?[a-z]+");

    private static final String HOST_FORGE = "host forge part, leaves with the host forge's move";

    /** One file's tolerated words and why. */
    record Tolerated(String section, String path, Set<String> words, String reason) {}

    private static Tolerated host(final String path, final String reason, final String... words) {
        return new Tolerated(HOST_FORGE, path, Set.of(words), reason);
    }

    /** The files of the host forge part outside {@code host/} that hold one of the words. */
    static final List<Tolerated> HOST_FORGE_FILES =
            List.of(
                    host(
                            "apps/app-model/src/main/java/org/fuin/porelo/app/model/HostForgeSettings.java",
                            "the host forge's adapter name",
                            "forgejo"),
                    host(
                            "apps/app-model/src/main/java/org/fuin/porelo/app/model/HostPullRequests.java",
                            "its Javadoc names the host's forge",
                            "forgejo"),
                    host(
                            "apps/app-vault/src/main/java/org/fuin/porelo/app/vault/HostForgeTokenCommand.java",
                            "'forge issue-token', the issuing of the person's host forge token",
                            "issue"),
                    host(
                            "apps/app/src/test/java/org/fuin/porelo/app/HostForgeSettingsTest.java",
                            "the host forge's adapter name",
                            "forgejo"),
                    host(
                            "apps/app/src/test/java/org/fuin/porelo/app/model/BuildsNeedTest.java",
                            "the host forge's builds credential",
                            "forgejo"),
                    host(
                            "apps/app/src/test/java/org/fuin/porelo/app/model/HostPullRequestReaderTest.java",
                            "the host forge's adapter name",
                            "forgejo"),
                    host(
                            "apps/app/src/test/java/org/fuin/porelo/app/project/HostGatherCommandTest.java",
                            "the host adapter's description and 'forge issue-token'",
                            "forgejo",
                            "issue"),
                    host(
                            "apps/app/src/test/java/org/fuin/porelo/app/project/HostGatherPushTest.java",
                            "the host adapter's description and 'forge issue-token'",
                            "forgejo",
                            "issue"),
                    host(
                            "apps/app/src/test/java/org/fuin/porelo/app/task/BuildTargetTest.java",
                            "the host forge's own builds",
                            "forgejo"),
                    host(
                            "apps/app/src/test/java/org/fuin/porelo/app/vault/HostForgeTokenCommandTest.java",
                            "the host adapter and 'forge issue-token'",
                            "forgejo",
                            "issue"),
                    host(
                            "daemon/src/test/java/org/fuin/porelo/daemon/PoreloDaemonTest.java",
                            "the host builds credential cases that write forge.conf",
                            "forgejo"),
                    host(
                            "daemon/src/test/java/org/fuin/porelo/daemon/PullRequestMethodsTest.java",
                            "the host forge's instance on the pull request pages",
                            "forgejo"),
                    host(
                            "doc/hosts.md",
                            "'porelo-host forge issue-token' and the host forge's commit display",
                            "issue",
                            "forgejo"),
                    host(
                            "doc/commands-details.md",
                            "'porelo-host forge issue-token' in the 'porelo host forge-token' section",
                            "issue"));

    /** Every exception: the host forge part, the outside products and the other senses. */
    static final List<Tolerated> EXCEPTIONS =
            java.util.stream.Stream.of(
                            HOST_FORGE_FILES,
                            KeywordExceptions.OUTSIDE_PRODUCTS,
                            KeywordExceptions.OTHER)
                    .flatMap(List::stream)
                    .toList();

    /** One hit: where, and which word. */
    record Hit(String path, int line, String word) {}

    @Test
    void noFileOutsideTheExemptOnesNamesATrackerPlannerForgeTransportFilterOrProvider()
            throws IOException {
        final Path root = RepositoryFiles.root();

        final Result result = scan(root, RepositoryFiles.of(root), EXCEPTIONS);

        assertThat(result.unused())
                .as("exceptions that tolerate nothing, which are taken out")
                .isEmpty();
        assertThat(result.hits())
                .as(
                        "words in files, by word: %s; by file, first 40: %s; the host forge part"
                                + " holds %s exceptions",
                        byWord(result.hits()), byFile(result.hits()), EXCEPTIONS.size())
                .isEmpty();
    }

    @Test
    void aPlantedWordInASourceFileFailsNamingFileLineAndWord(@TempDir final Path dir)
            throws IOException {
        write(dir, "core/src/main/java/A.java", "class A {\n    // see the tracker\n}\n");

        final Result result = scan(dir, RepositoryFiles.of(dir), List.of());

        assertThat(result.hits())
                .containsExactly(new Hit("core/src/main/java/A.java", 2, "tracker"));
    }

    @Test
    void aWordIsWholeAndSplitAtCaseChangesAndNonLetters(@TempDir final Path dir)
            throws IOException {
        write(
                dir,
                "a/B.java",
                "history compile dashboard issued issuer omphalos\n"
                        + "IssueOrder ForgejoScratch GITHUB_TOKEN github.com OMP GitHubReport\n");

        final Result result = scan(dir, RepositoryFiles.of(dir), List.of());

        assertThat(result.hits())
                .extracting(Hit::word)
                .containsExactly("issue", "forgejo", "github", "github", "omp", "github");
    }

    @Test
    void aPathIsReadToo(@TempDir final Path dir) throws IOException {
        write(dir, "x/GitHubScratch.java", "class X {}\n");

        assertThat(scan(dir, RepositoryFiles.of(dir), List.of()).hits())
                .containsExactly(new Hit("x/GitHubScratch.java", 0, "github"));
    }

    @Test
    void theExemptPathsAndAddressesAreNotRead(@TempDir final Path dir) throws IOException {
        for (final String exempt :
                List.of("host/A.java", "agents/README.md", "AGENTS.md", "CLAUDE.md")) {
            write(dir, exempt, "github claude issue\n");
        }
        write(dir, "changelog/v0.5.0/a.yml", "title: github\n");
        write(dir, ".github/workflows/b.yml", "github\n");
        write(dir, ".agents/skills/s.md", "github\n");
        write(
                dir,
                "doc/own.md",
                "see https://github.com/porelo-ai/porelo and porelo-ai.github.io\n");
        write(dir, "doc/ssh.md", "origin git@github.com:porelo-ai/porelo.git\n");
        write(dir, "downloads.yml", "url: https://github.com/someone/tool/releases/x\n");
        write(dir, "pins/shfmt/downloads.yml", "url: https://github.com/mvdan/sh/x\n");

        assertThat(scan(dir, RepositoryFiles.of(dir), List.of()).hits()).isEmpty();

        write(dir, "doc/other.md", "see https://github.com/someone/tool\n");
        write(dir, "doc/ssh-other.md", "origin git@github.com:someone/tool.git\n");
        write(dir, "core/src/main/java/Z.java", "// github\n");
        assertThat(scan(dir, RepositoryFiles.of(dir), List.of()).hits())
                .extracting(Hit::path)
                .containsExactlyInAnyOrder(
                        "doc/other.md", "doc/ssh-other.md", "core/src/main/java/Z.java");
    }

    @Test
    void anExceptionToleratesOnlyItsWordsInItsFileAndOneThatMatchesNothingFails(
            @TempDir final Path dir) throws IOException {
        write(dir, "doc/h.md", "forgejo and issue and github\n");
        final Tolerated tolerated =
                new Tolerated("section", "doc/h.md", Set.of("forgejo", "issue"), "a reason");
        final Tolerated stale =
                new Tolerated("section", "doc/gone.md", Set.of("forgejo"), "a reason");
        final Tolerated wrongWord =
                new Tolerated("section", "doc/h.md", Set.of("claude"), "a reason");

        final Result result =
                scan(dir, RepositoryFiles.of(dir), List.of(tolerated, stale, wrongWord));

        assertThat(result.hits()).containsExactly(new Hit("doc/h.md", 1, "github"));
        assertThat(result.unused()).containsExactlyInAnyOrder(stale, wrongWord);
    }

    @Test
    void theHostForgeSectionHoldsItsFourteenEntriesEachOnAFileWithAWord() {
        assertThat(HOST_FORGE_FILES).hasSize(14);
        assertThat(EXCEPTIONS).allSatisfy(each -> assertThat(each.words()).isNotEmpty());
        assertThat(HOST_FORGE_FILES).extracting(Tolerated::path).doesNotHaveDuplicates();
        assertThat(KeywordExceptions.OUTSIDE_PRODUCTS)
                .extracting(Tolerated::path)
                .doesNotHaveDuplicates();
    }

    /**
     * What a scan found: the hits no exception tolerates and the exceptions that tolerated none.
     */
    record Result(List<Hit> hits, List<Tolerated> unused) {}

    static Result scan(final Path root, final List<Path> files, final List<Tolerated> exceptions)
            throws IOException {
        final List<Hit> hits = new ArrayList<>();
        final Set<Tolerated> used = new java.util.HashSet<>();
        for (final Path file : files) {
            final String path = root.relativize(file).toString().replace('\\', '/');
            if (exempt(path)) {
                continue;
            }
            for (final Hit hit : hitsIn(path, file)) {
                final Tolerated tolerated =
                        exceptions.stream()
                                .filter(
                                        e ->
                                                e.path().equals(path)
                                                        && e.words().contains(hit.word()))
                                .findFirst()
                                .orElse(null);
                if (tolerated == null) {
                    hits.add(hit);
                } else {
                    used.add(tolerated);
                }
            }
        }
        return new Result(
                List.copyOf(hits), exceptions.stream().filter(e -> !used.contains(e)).toList());
    }

    private static boolean exempt(final String path) {
        // A flattened pom is written by the build beside each pom and is never tracked.
        return path.endsWith(".flattened-pom.xml")
                || EXEMPT_PATHS.stream()
                        .anyMatch(each -> path.equals(each) || path.startsWith(each));
    }

    private static List<Hit> hitsIn(final String path, final Path file) throws IOException {
        final List<Hit> hits = new ArrayList<>();
        words(path).forEach(word -> hits.add(new Hit(path, 0, word)));
        final String text = text(file);
        if (text == null) {
            return hits;
        }
        final boolean addresses = ADDRESS_FILES.stream().anyMatch(path::startsWith);
        int number = 0;
        for (final String raw : text.split("\n", -1)) {
            number++;
            String line = OWN_ADDRESS.matcher(raw).replaceAll(" ");
            if (addresses) {
                line = ADDRESS.matcher(line).replaceAll(" ");
            }
            for (final String word : words(line)) {
                hits.add(new Hit(path, number, word));
            }
        }
        return hits;
    }

    /** The text of a file, or {@code null} for one that is not UTF-8 text. */
    private static String text(final Path file) throws IOException {
        final byte[] bytes = Files.readAllBytes(file);
        for (final byte each : bytes) {
            if (each == 0) {
                return null;
            }
        }
        try {
            return StandardCharsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException ex) {
            return null;
        }
    }

    /** The words of a text that are among {@link #WORDS}, in order, lower case. */
    static List<String> words(final String text) {
        final List<String> found = new ArrayList<>();
        for (final String piece : text.split("[^\\p{L}]+")) {
            final List<String> parts = new ArrayList<>();
            final Matcher matcher = WORD.matcher(piece);
            while (matcher.find()) {
                parts.add(matcher.group().toLowerCase(Locale.ROOT));
            }
            for (int i = 0; i < parts.size(); i++) {
                // Two parts that spell a word, as GitHub does, count as that word.
                if (i + 1 < parts.size() && WORDS.contains(parts.get(i) + parts.get(i + 1))) {
                    found.add(parts.get(i) + parts.get(i + 1));
                    i++;
                } else if (WORDS.contains(parts.get(i))) {
                    found.add(parts.get(i));
                }
            }
        }
        return found;
    }

    private static Map<String, Integer> byWord(final List<Hit> hits) {
        final Map<String, Integer> counts = new TreeMap<>();
        hits.forEach(hit -> counts.merge(hit.word(), 1, Integer::sum));
        return counts;
    }

    private static List<String> byFile(final List<Hit> hits) {
        final Map<String, Integer> counts = new TreeMap<>();
        hits.forEach(hit -> counts.merge(hit.path(), 1, Integer::sum));
        return counts.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                .limit(40)
                .map(e -> e.getValue() + " " + e.getKey())
                .toList();
    }

    private static void write(final Path root, final String path, final String text)
            throws IOException {
        final Path file = root.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }
}
