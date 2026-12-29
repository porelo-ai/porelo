package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.kernel.AnswerSize;
import org.fuin.porelo.contracts.daemon.gate.ReviewAnswer;
import org.fuin.porelo.contracts.daemon.gate.ReviewCommit;
import org.fuin.porelo.contracts.daemon.gate.ReviewFile;
import org.fuin.porelo.contracts.daemon.gate.ReviewPageAnswer;
import org.fuin.porelo.contracts.http.ContractException;
import org.junit.jupiter.api.Test;

/**
 * Test for {@link ReviewPages}: a review larger than one message answers its first pages, and each
 * part is walked page by page to its end, nothing skipped or repeated, each page one message.
 */
class ReviewPagesTest {

    private static final int LIMIT = AnswerSize.MOST;

    private static final String BASE = "b".repeat(40);

    private static final List<String> COMMAND =
            List.of("porelo", "gate", "review", "-p", "p", "-r", "r", "--", "t");

    private static String part(String path, String line, int lines) {
        return "diff --git a/"
                + path
                + " b/"
                + path
                + "\n--- a/"
                + path
                + "\n+++ b/"
                + path
                + "\n@@ -0,0 +1,"
                + lines
                + " @@\n"
                + ("+" + line + "\n").repeat(lines);
    }

    private static ReviewFile file(int i) {
        return RecordOf.of(
                ReviewFile.class,
                Map.of(
                        "path",
                        "src/a-rather-long-directory-name/file-%06d.txt".formatted(i),
                        "status",
                        "A",
                        "added",
                        (long) i,
                        "rank",
                        "ORDINARY",
                        "reason",
                        "\u0001 escaped \"reason\" " + i));
    }

    private static ReviewCommit commit(int i) {
        return RecordOf.of(
                ReviewCommit.class,
                Map.of(
                        "commit",
                        "%040x".formatted(i),
                        "subject",
                        "commit " + i,
                        "author",
                        "A <a@example.com>",
                        "committer",
                        "A <a@example.com>",
                        "trailers",
                        List.of("Assisted-by: x"),
                        "message",
                        "commit " + i + "\n\n" + "\"".repeat(1_000)));
    }

    /** A review over the limit in every part: files, commits, log and an escape-heavy diff. */
    private static ReviewAnswer large() {
        final List<ReviewFile> files = new ArrayList<>();
        for (int i = 0; i < 40_000; i++) {
            files.add(file(i));
        }
        final List<ReviewCommit> commits = new ArrayList<>();
        for (int i = 0; i < 3_000; i++) {
            commits.add(commit(i));
        }
        final StringBuilder log = new StringBuilder();
        for (int i = 0; i < 120_000; i++) {
            log.append("%040x subject é \u0002 %d\n".formatted(i, i));
        }
        final StringBuilder diff = new StringBuilder();
        for (int i = 0; i < 300; i++) {
            diff.append(part("escaped-%03d.txt".formatted(i), "\u0001\"\\".repeat(20), 300));
        }
        return RecordOf.of(
                ReviewAnswer.class,
                Map.of(
                        "commit",
                        "f".repeat(40),
                        "base",
                        "",
                        "diff",
                        diff.toString(),
                        "log",
                        log.toString(),
                        "commits",
                        commits,
                        "files",
                        files,
                        "asked",
                        "what the task was asked"));
    }

    /** One page of a part, asked as the daemon asks it. */
    @SuppressWarnings("unchecked")
    private static ReviewPageAnswer page(final String part, final Object whole, final long from) {
        return switch (ReviewPages.Part.of(part)) {
            case FILES -> ReviewPages.files((List<ReviewFile>) whole, from);
            case COMMITS -> ReviewPages.commits((List<ReviewCommit>) whole, from);
            case LOG -> ReviewPages.log((String) whole, from);
            case DIFF -> ReviewPages.diff((String) whole, from);
        };
    }

    /** The reply's paged, keyed by name; {@code null} when it has none. */
    private static Map<String, Object> paged(Map<String, Object> reply) {
        if (!(reply.get("paged") instanceof Map<?, ?> paged)) {
            return null;
        }
        final Map<String, Object> named = new LinkedHashMap<>();
        paged.forEach((key, value) -> named.put(String.valueOf(key), value));
        return named;
    }

    private static long utf8(Object text) {
        return String.valueOf(text).getBytes(StandardCharsets.UTF_8).length;
    }

    private static Object typed(final ReviewAnswer reply, final String part) {
        return switch (ReviewPages.Part.of(part)) {
            case FILES -> reply.files();
            case COMMITS -> reply.commits();
            case LOG -> reply.log();
            case DIFF -> reply.diff();
        };
    }

    /** Walks one part from a position to its end, each page within one message. */
    private static Object walk(String part, Object whole, Object first, Number from) {
        final List<Object> entries = new ArrayList<>();
        final StringBuilder text = new StringBuilder();
        if (first instanceof List<?> list) {
            entries.addAll(list);
        } else {
            text.append(first);
        }
        Integer next = from == null ? null : from.intValue();
        int pages = 0;
        while (next != null) {
            final Map<String, Object> page = page(part, whole, next).toDocument();
            assertThat(ReviewCut.bytes(page))
                    .as("page %d of %s", pages, part)
                    .isLessThanOrEqualTo(LIMIT);
            final Object content = page.get(whole instanceof List<?> ? part : "text");
            assertThat(content).as("page %d of %s has content", pages, part).isNotNull();
            if (content instanceof List<?> list) {
                assertThat(list).as("a page moves on").isNotEmpty();
                entries.addAll(list);
            } else {
                assertThat(String.valueOf(content)).as("a page moves on").isNotEmpty();
                text.append(content);
            }
            final Object said = page.get("next");
            if (said != null) {
                assertThat(((Number) said).intValue()).as("forward").isGreaterThan(next);
            }
            next = said == null ? null : ((Number) said).intValue();
            pages++;
        }
        return whole instanceof List<?> ? entries : text.toString();
    }

    @Test
    void aReviewLargerThanOneMessageAnswersItsFirstPagesAndEachPartWalksToItsEnd() {
        final ReviewAnswer reply = large();

        final Map<String, Object> fitted =
                ReviewCut.fitted(reply, "t", BASE, COMMAND, LIMIT).toDocument();

        final Map<String, Object> whole = reply.toDocument();
        assertThat(ReviewCut.bytes(fitted)).isLessThanOrEqualTo(LIMIT);
        assertThat(fitted).containsEntry("commit", reply.commit());
        assertThat(fitted).containsEntry("asked", reply.asked());
        final Map<String, Object> paged = paged(fitted);
        assertThat(paged).as("paged says how much there is").isNotNull();
        assertThat(paged.get("files")).isEqualTo(40_000L);
        assertThat(paged.get("commits")).isEqualTo(3_000L);
        assertThat(paged.get("logBytes")).isEqualTo(utf8(reply.log()));
        assertThat(paged.get("diffBytes")).isEqualTo(utf8(reply.diff()));
        assertThat(paged.get("base")).as("the base the pages are read against").isEqualTo(BASE);
        for (final String part : List.of("files", "commits", "log", "diff")) {
            final String key =
                    switch (part) {
                        case "log" -> "logNext";
                        case "diff" -> "diffNext";
                        default -> part + "Next";
                    };
            assertThat(paged.get(key)).as("%s is paged", part).isNotNull();
            assertThat(walk(part, typed(reply, part), fitted.get(part), (Number) paged.get(key)))
                    .as("%s put together is the whole, nothing skipped or repeated", part)
                    .isEqualTo(whole.get(part));
        }
    }

    @Test
    void aPartThatFitsItsShareIsSentWholeWithoutANextPosition() {
        final ReviewAnswer reply = large().toBuilder().commits(List.of(commit(1))).build();

        final Map<String, Object> fitted =
                ReviewCut.fitted(reply, "t", BASE, COMMAND, LIMIT).toDocument();

        final Map<String, Object> paged = paged(fitted);
        assertThat(paged).containsEntry("commits", 1L).doesNotContainKey("commitsNext");
        assertThat(fitted.get("commits")).isEqualTo(List.of(commit(1).toDocument()));
    }

    @Test
    void aDiffCutAtAFileBoundaryNamesWhereItsNextPageStarts() {
        final String a = part("a.txt", "x".repeat(100), 20_000);
        final String b = part("b.txt", "\u0001".repeat(100), 20_000);
        final ReviewAnswer reply =
                RecordOf.of(
                        ReviewAnswer.class,
                        Map.of(
                                "base",
                                "",
                                "diff",
                                a + b,
                                "log",
                                "abc first\n",
                                "files",
                                List.of(file(1), file(2))));

        final Map<String, Object> fitted =
                ReviewCut.fitted(reply, "t", BASE, COMMAND, LIMIT).toDocument();

        assertThat(fitted.get("diff")).isEqualTo(a);
        assertThat(fitted.get("cut")).as("the cut is still said").isNotNull();
        final Map<String, Object> paged = paged(fitted);
        assertThat(paged.get("diffNext")).isEqualTo(utf8(a));
        assertThat(paged.get("base")).isEqualTo(BASE);
        assertThat(paged).doesNotContainKeys("filesNext", "commitsNext", "logNext");
        assertThat(walk("diff", a + b, a, (Number) paged.get("diffNext"))).isEqualTo(a + b);
    }

    @Test
    void aReviewThatFitsSendsNoPaged() {
        final ReviewAnswer reply =
                RecordOf.of(
                        ReviewAnswer.class,
                        Map.of(
                                "base",
                                "",
                                "diff",
                                part("a.txt", "x", 3),
                                "log",
                                "abc first\n",
                                "files",
                                List.of(file(1))));

        assertThat(ReviewCut.fitted(reply, "t", BASE, COMMAND, LIMIT)).isSameAs(reply);
        assertThat(reply.toDocument()).doesNotContainKeys("paged", "cut");
    }

    @Test
    void oneFileLargerThanAPageIsPagedByLinesAndOneLineByCodePoints() {
        // Neither fits a page alone: one file of many lines, and one line of control characters
        // that escape to six bytes each.
        final String big = part("big.txt", "\u0001".repeat(1_000), 2_000);
        final String line = "+" + "\u0001é".repeat(LIMIT / 4) + "\n";
        final String long_ = "diff --git a/l b/l\n--- a/l\n+++ b/l\n@@ -0,0 +1 @@\n" + line;
        final String diff = part("a.txt", "x", 2) + big + long_ + part("z.txt", "z", 2);

        assertThat(walk("diff", diff, "", 0)).isEqualTo(diff);
        assertThat(walk("log", line + line, "", 0)).isEqualTo(line + line);
    }

    private static void refusedNaming(String parameter, String part, Object whole, int from) {
        assertThatThrownBy(() -> page(part, whole, from))
                .as("%s from %d", part, from)
                .isInstanceOfSatisfying(
                        ContractException.class,
                        ex -> {
                            assertThat(ex.error()).isEqualTo("InvalidParameter");
                            assertThat(ex.parameters()).containsEntry("parameter", parameter);
                        });
    }

    @Test
    void aPositionNoPageGaveIsRefusedNamingFrom() {
        final String diff = part("a.txt", "x", 3) + part("b.txt", "y", 3);
        final String log = "abc first\ndef second\n";
        final List<ReviewFile> files = List.of(file(0), file(1));

        refusedNaming("from", "diff", diff, part("a.txt", "x", 3).length() - 2);
        refusedNaming("from", "diff", diff, "diff --git a/a.txt".length() + 1);
        refusedNaming("from", "diff", diff, diff.length());
        refusedNaming("from", "log", log, 3);
        refusedNaming("from", "log", log, log.length());
        refusedNaming("from", "log", log, -1);
        refusedNaming("from", "files", files, 2);
        refusedNaming("from", "commits", List.of(), 0);
        refusedNaming("from", "files", files, -1);
        // A line start inside a file that fits a page is not where a page of diff begins.
        refusedNaming("from", "diff", diff, diff.indexOf("--- a/b.txt"));
        // A code point inside a line that fits is not where a page of log begins.
        refusedNaming("from", "log", "é\n", 1);
    }

    @Test
    void aPartThatDoesNotExistIsRefusedNamingPart() {
        refusedNaming("part", "patch", "", 0);
    }

    @Test
    void positionsAtAnEntryALineOrAFileAreAnswered() {
        final String diff = part("a.txt", "x", 3) + part("b.txt", "y", 3);
        final String log = "abc first\ndef second\n";

        assertThat(page("diff", diff, part("a.txt", "x", 3).length()).toDocument())
                .containsEntry("text", part("b.txt", "y", 3))
                .doesNotContainKey("next");
        assertThat(page("log", log, 10).toDocument())
                .containsEntry("text", "def second\n")
                .doesNotContainKey("next");
        assertThat(page("files", List.of(file(0), file(1)), 1).toDocument())
                .containsEntry("files", List.of(file(1).toDocument()))
                .doesNotContainKey("next");
    }
}
