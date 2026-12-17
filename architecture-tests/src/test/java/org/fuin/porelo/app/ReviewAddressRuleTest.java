package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Keeps the rule of a review address's origin in one place: {@code ReviewAddress} in the build API
 * says which scheme, host and port a repository or pull request the review reads, pins and answers
 * may have, and no other class of the review path states the https prefix in a literal of its own,
 * which would refuse the one plain http exception, this machine's forge, again.
 */
class ReviewAddressRuleTest {

    private static final String MAIN = "/src/main/java/org/fuin/porelo/";

    /** Every class of the review path that checks an address's scheme, through the rule. */
    private static final List<String> REVIEW_PATH =
            List.of(
                    "builds/api" + MAIN + "build/api/ReviewFacts.java",
                    "builds/api" + MAIN + "build/api/InstalledReviewReader.java",
                    "builds/api" + MAIN + "build/api/review/ProfileCheck.java",
                    "gate" + MAIN + "gate/review/PullRequestFacts.java",
                    "gate" + MAIN + "gate/review/PullRequestRef.java",
                    "gate" + MAIN + "gate/review/ScannerTarget.java",
                    "apps/app-model" + MAIN + "app/model/RunPlace.java",
                    "apps/app-gate" + MAIN + "app/gate/RunPlaceCheck.java",
                    "apps/app-gate" + MAIN + "app/gate/WaitingPushPlace.java",
                    "apps/app-gate" + MAIN + "app/gate/RecordedTaskRights.java",
                    "apps/app-gate" + MAIN + "app/gate/AdapterForgeReview.java",
                    "apps/app-task" + MAIN + "app/task/PullRequestPins.java");

    /** Where the rule is stated, which the scan must find. */
    private static final String RULE = "builds/api" + MAIN + "build/api/ReviewAddress.java";

    // A string literal that starts with the https scheme and its colon, as a prefix or a pattern
    // does, or the scheme alone compared; a message that names https in its words is none.
    private static final Pattern PREFIX =
            Pattern.compile("\"\\^?https:[^\"\\n]*\"|\"https\"\\s*\\.");

    @Test
    void noClassOfTheReviewPathStatesTheHttpsPrefixOfItsOwn() {
        final Path root = RepositoryFiles.root();
        final Map<String, List<String>> found = new LinkedHashMap<>();
        for (final String file : REVIEW_PATH) {
            final Path path = root.resolve(file);
            assertThat(path).as("a class of the review path").isRegularFile();
            final List<String> hits = prefixes(path);
            if (!hits.isEmpty()) {
                found.put(file, hits);
            }
        }

        assertThat(found)
                .as(
                        "the review path's literals holding the https prefix; ask ReviewAddress instead")
                .isEmpty();
    }

    @Test
    void theScanFindsTheRuleItself() {
        assertThat(prefixes(RepositoryFiles.root().resolve(RULE)))
                .as("the rule's own https prefix")
                .isNotEmpty();
    }

    @Test
    void theScanFindsAPlantedPrefixAndAComparedScheme(@TempDir final Path directory)
            throws IOException {
        final Path file = directory.resolve("Planted.java");
        Files.writeString(
                file,
                "class Planted {\n"
                        + "  boolean a(String s) { return s.startsWith(\"https://\"); }\n"
                        + "  boolean b(java.net.URI u) { return \"https\".equals(u.getScheme()); }\n"
                        + "  // https://a.comment.example/ is no literal\n"
                        + "}\n",
                StandardCharsets.UTF_8);

        assertThat(prefixes(file))
                .as("the planted literals, the comment left alone")
                .containsExactly("\"https://\"", "\"https\".");
    }

    private static List<String> prefixes(final Path file) {
        final String text;
        try {
            text = Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        final List<String> hits = new ArrayList<>();
        for (final String line : text.split("\n", -1)) {
            final String code = line.strip();
            if (code.startsWith("*") || code.startsWith("//") || code.startsWith("/*")) {
                continue;
            }
            final Matcher matcher = PREFIX.matcher(line);
            while (matcher.find()) {
                hits.add(matcher.group());
            }
        }
        return hits;
    }
}
