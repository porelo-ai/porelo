package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.fuin.porelo.contracts.daemon.gate.ReviewAnswer;
import org.fuin.porelo.contracts.daemon.gate.ReviewFile;
import org.fuin.porelo.contracts.http.ContractException;
import org.junit.jupiter.api.Test;

/** Test for {@link ReviewCut}: a review fitted to a bound, at file boundaries, or refused. */
class ReviewCutTest {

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

    private static ReviewAnswer reply(String diff) {
        return RecordOf.of(
                ReviewAnswer.class,
                Map.of(
                        "base",
                        "",
                        "diff",
                        diff,
                        "log",
                        "abc first\n",
                        "files",
                        List.of(file("a.txt"), file("b.txt"))));
    }

    private static ReviewFile file(final String path) {
        return RecordOf.of(ReviewFile.class, Map.of("path", path));
    }

    @Test
    void aReplyThatFitsIsSentAsItIs() {
        final ReviewAnswer reply = reply(part("a.txt", "x", 3));

        assertThat(ReviewCut.fitted(reply, "t", BASE, COMMAND, 1_000_000)).isSameAs(reply);
    }

    @Test
    void everyLimitGetsAReplyWithinItCutAtAFileBoundaryPagedOrARefusal() {
        // Escapes in the content and in a path: the size is the JSON's, not the text's.
        final String a = part("a.txt", "\u0001\"\\ quoted", 20);
        final String b = part("b é.txt", "plain", 20);
        final String c = part("c.txt", "\t", 20);
        final String whole = a + b + c;
        final ReviewAnswer reply = reply(whole);
        final int full = ReviewCut.bytes(reply);
        int refused = 0;
        int cut = 0;
        int paged = 0;
        for (int limit = 100; limit < full; limit += 7) {
            final Map<String, Object> fitted;
            try {
                fitted = ReviewCut.fitted(reply, "t", BASE, COMMAND, limit).toDocument();
            } catch (ContractException ex) {
                assertThat(ex.error()).isEqualTo("ReviewTooLarge");
                assertThat(ex.parameters())
                        .containsEntry("limit", (long) limit)
                        .containsEntry("command", COMMAND);
                assertThat((long) ex.parameters().get("bytes")).isGreaterThan(limit);
                refused++;
                continue;
            }
            assertThat(ReviewCut.bytes(fitted)).as("within %d", limit).isLessThanOrEqualTo(limit);
            final String diff = String.valueOf(fitted.get("diff"));
            assertThat(List.of("", a, a + b)).as("whole files only").contains(diff);
            assertThat(fitted).as("what is not whole is paged").containsKey("paged");
            if (!(fitted.get("cut") instanceof Map<?, ?> said)) {
                paged++;
                continue;
            }
            cut++;
            final int shown = Math.toIntExact((long) said.get("shownFiles"));
            assertThat(said.get("omittedFiles")).isEqualTo(3L - shown);
            assertThat(said.get("omitted"))
                    .isEqualTo(List.of("a.txt", "b é.txt", "c.txt").subList(shown, 3));
            assertThat(said.get("command")).isEqualTo(COMMAND);
            assertThat(fitted.get("files"))
                    .as("beside a cut, the list is never shortened")
                    .isEqualTo(reply.toDocument().get("files"));
            assertThat(fitted.get("log")).isEqualTo(reply.log());
        }
        assertThat(refused)
                .as("the smallest limits cannot hold the reply's own fields")
                .isPositive();
        assertThat(cut).isPositive();
        assertThat(paged).isPositive();
        assertThat(ReviewCut.fitted(reply, "t", BASE, COMMAND, full).toDocument())
                .doesNotContainKeys("cut", "paged");
    }

    @Test
    void aSingleFileLargerThanTheLimitIsCutWithNoneShown() {
        final ReviewAnswer reply = reply(part("a.txt", "x".repeat(100), 100));

        final Map<String, Object> fitted =
                ReviewCut.fitted(reply, "t", BASE, COMMAND, 2_000).toDocument();

        assertThat(fitted.get("diff")).isEqualTo("");
        assertThat(fitted.get("cut"))
                .isEqualTo(
                        Map.of(
                                "shownFiles",
                                0L,
                                "omittedFiles",
                                1L,
                                "omitted",
                                List.of("a.txt"),
                                "command",
                                COMMAND));
    }

    @Test
    void aLogThatDoesNotFitBesideTheListIsPagedNotRefused() {
        final ReviewAnswer reply =
                reply(part("a.txt", "x", 3)).toBuilder().log("y\n".repeat(2_500)).build();

        final Map<String, Object> fitted =
                ReviewCut.fitted(reply, "t", BASE, COMMAND, 2_000).toDocument();

        assertThat(ReviewCut.bytes(fitted)).isLessThanOrEqualTo(2_000);
        assertThat(fitted).containsKey("paged").doesNotContainKey("cut");
    }

    @Test
    void whatDoesNotFitWithEveryPartEmptyIsRefusedByName() {
        final ReviewAnswer reply =
                reply(part("a.txt", "x", 3)).toBuilder().asked("y".repeat(5_000)).build();

        assertThatThrownBy(() -> ReviewCut.fitted(reply, "t", BASE, COMMAND, 2_000))
                .isInstanceOfSatisfying(
                        ContractException.class,
                        ex -> {
                            assertThat(ex.error()).isEqualTo("ReviewTooLarge");
                            assertThat(ex.parameters()).containsEntry("name", "t");
                        });
    }
}
