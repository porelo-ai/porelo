package org.fuin.porelo.build.stub;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.build.api.Catalogs;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.InstalledReviewReader;
import org.fuin.porelo.build.api.PullRequestPage;
import org.fuin.porelo.build.api.PullRequestRow;
import org.fuin.porelo.build.api.ReviewFacts;
import org.fuin.porelo.contracts.base.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The review list through the stub's socket for a forge on this machine's loopback, which answers
 * http addresses, and the pages it is read in.
 */
class StubLoopbackListTest {

    private static final String TOKEN = "tok-4711-secret";

    private static final String UPSTREAM = "http://127.0.0.1:3000/owner/name.git";

    private static final String ORIGIN = "http://127.0.0.1:3000";

    private static final ForgeAccess LOOPBACK = new ForgeAccess(ORIGIN + "/", TOKEN);

    private static final String HEAD = "4e1d2c3b4a5f6e7d8c9b0a1f2e3d4c5b6a7f8e9d";

    @TempDir Path directory;

    @Test
    void aRowAtTheLentLoopbackOriginIsTakenAndAnyOtherIsRefused() throws IOException {
        for (final String url :
                List.of(
                        "http://127.0.0.1:3001/owner/name/pulls/1",
                        "http://localhost:3000/owner/name/pulls/1",
                        "https://127.0.0.1:3000/owner/name/pulls/1",
                        "http://user@127.0.0.1:3000/owner/name/pulls/1",
                        "http://127.0.0.1:3000/owner/name/pulls/1?x=1",
                        "http://127.0.0.1:3000/owner/name/pulls/1#x",
                        "http://127.0.0.1:30000/owner/name/pulls/1",
                        "http://127.0.0.1:3000@evil.example/owner/name/pulls/1")) {
            try (InstalledReviewReader reader =
                    reader(answers(Map.of(), List.of(row(url, 1, "open"))))) {
                assertThatThrownBy(
                                () ->
                                        reader.pullRequests(
                                                LOOPBACK,
                                                UPSTREAM,
                                                ReviewFacts.State.OPEN,
                                                null,
                                                null))
                        .as(url)
                        .isInstanceOf(BuildReaderException.class);
            }
        }
        try (InstalledReviewReader reader =
                reader(
                        answers(
                                Map.of(),
                                List.of(row(ORIGIN + "/owner/name/pulls/1", 1, "open"))))) {
            assertThat(
                            reader.pullRequests(
                                            LOOPBACK, UPSTREAM, ReviewFacts.State.OPEN, null, null)
                                    .pullRequests())
                    .extracting(PullRequestRow::url)
                    .containsExactly(ORIGIN + "/owner/name/pulls/1");
        }
    }

    @Test
    void anHttpsInstanceNeverTakesAnHttpRowAndAnHttpOneNeverAnHttpsRow() throws IOException {
        try (InstalledReviewReader reader =
                reader(
                        answers(
                                Map.of(),
                                List.of(row(ORIGIN + "/owner/name/pulls/1", 1, "open"))))) {
            assertThatThrownBy(
                            () ->
                                    reader.pullRequests(
                                            new ForgeAccess("https://127.0.0.1:3000/", TOKEN),
                                            UPSTREAM,
                                            ReviewFacts.State.OPEN,
                                            null,
                                            null))
                    .isInstanceOf(BuildReaderException.class);
        }
        try (InstalledReviewReader reader =
                reader(
                        answers(
                                Map.of(),
                                List.of(
                                        row(
                                                "https://127.0.0.1:3000/owner/name/pulls/1",
                                                1,
                                                "open"))))) {
            assertThatThrownBy(
                            () ->
                                    reader.pullRequests(
                                            LOOPBACK, UPSTREAM, ReviewFacts.State.OPEN, null, null))
                    .isInstanceOf(BuildReaderException.class);
        }
    }

    @Test
    void anHttpInstanceAnywhereButTheLoopbackIsRefusedBeforeAnyCall() throws IOException {
        try (InstalledReviewReader reader = reader(answers(Map.of(), List.of()))) {
            for (final String api :
                    List.of(
                            "http://forge.example/",
                            "http://forge.example:3000/",
                            "http://127.0.0.1/",
                            "http://127.0.0.1.evil.example:3000/",
                            "http://user@127.0.0.1:3000/")) {
                assertThatThrownBy(
                                () ->
                                        reader.pullRequests(
                                                new ForgeAccess(api, TOKEN),
                                                UPSTREAM,
                                                ReviewFacts.State.OPEN,
                                                null,
                                                null))
                        .as(api)
                        .isInstanceOf(IllegalArgumentException.class)
                        .hasMessageNotContaining(TOKEN);
            }
        }
    }

    @Test
    void aRefusedRowNeverShowsTheTokenItsAddressCarried() throws IOException {
        try (InstalledReviewReader reader =
                reader(
                        answers(
                                Map.of(),
                                List.of(
                                        row(
                                                ORIGIN + "/owner/name/pulls/1?t=" + TOKEN,
                                                1,
                                                "open"))))) {
            assertThatThrownBy(
                            () ->
                                    reader.pullRequests(
                                            LOOPBACK, UPSTREAM, ReviewFacts.State.OPEN, null, null))
                    .isInstanceOf(BuildReaderException.class)
                    .hasMessageNotContaining(TOKEN);
        }
    }

    @Test
    void rowsComePageByPageWithTheNextOffsetAsCursor() throws IOException {
        final List<Map<String, Object>> rows = new ArrayList<>();
        for (int number = 1; number <= 5; number++) {
            rows.add(row(ORIGIN + "/owner/name/pulls/" + number, number, "open"));
        }
        try (InstalledReviewReader reader = reader(answers(Map.of("pageSize", 2), rows))) {
            final PullRequestPage first =
                    reader.pullRequests(LOOPBACK, UPSTREAM, ReviewFacts.State.OPEN, null, null);
            final PullRequestPage second =
                    reader.pullRequests(
                            LOOPBACK, UPSTREAM, ReviewFacts.State.OPEN, null, first.cursor());
            final PullRequestPage third =
                    reader.pullRequests(
                            LOOPBACK, UPSTREAM, ReviewFacts.State.OPEN, null, second.cursor());

            assertThat(first.pullRequests())
                    .extracting(PullRequestRow::number)
                    .containsExactly(1L, 2L);
            assertThat(second.pullRequests())
                    .extracting(PullRequestRow::number)
                    .containsExactly(3L, 4L);
            assertThat(third.pullRequests()).extracting(PullRequestRow::number).containsExactly(5L);
            assertThat(third.cursor()).as("after the last page").isNull();
        }
    }

    @Test
    void aBrokenAdapterThatRepeatsItsCursorIsHeardAsRepeatingIt() throws IOException {
        final List<Map<String, Object>> rows = new ArrayList<>();
        for (int number = 1; number <= 3; number++) {
            rows.add(row(ORIGIN + "/owner/name/pulls/" + number, number, "open"));
        }
        try (InstalledReviewReader reader =
                reader(answers(Map.of("pageSize", 1, "loopCursor", true), rows))) {
            final PullRequestPage first =
                    reader.pullRequests(LOOPBACK, UPSTREAM, ReviewFacts.State.OPEN, null, null);
            final PullRequestPage second =
                    reader.pullRequests(
                            LOOPBACK, UPSTREAM, ReviewFacts.State.OPEN, null, first.cursor());

            assertThat(second.cursor()).isEqualTo(first.cursor());
        }
    }

    private static Map<String, Object> row(
            final String url, final long number, final String state) {
        final Map<String, Object> row = new LinkedHashMap<>();
        row.put("url", url);
        row.put("number", number);
        row.put("title", "Title " + number);
        row.put("head", HEAD);
        row.put("state", state);
        return row;
    }

    private Path answers(final Map<String, Object> more, final List<Map<String, Object>> rows)
            throws IOException {
        final Map<String, Object> answers = new LinkedHashMap<>();
        answers.put("token", TOKEN);
        answers.put("pullRequests", Map.of(UPSTREAM, rows));
        answers.putAll(more);
        final Path file = directory.resolve("answers.json");
        Files.writeString(file, Json.write(answers), StandardCharsets.UTF_8);
        return file;
    }

    private InstalledReviewReader reader(final Path answers) throws IOException {
        final Path file = directory.resolve(StubReader.FORGE);
        Files.writeString(
                file,
                "#!/bin/sh\n"
                        + StubReader.ANSWERS
                        + "='"
                        + answers
                        + "' exec '"
                        + Path.of(System.getProperty("java.home"), "bin", "java")
                        + "' -Xmx256m -cp '"
                        + System.getProperty("java.class.path")
                        + "' '"
                        + StubReader.class.getName()
                        + "' \"$@\"\n");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
        return new InstalledReviewReader(
                StubReader.FORGE,
                Catalogs.of(file, StubReader.FORGE),
                directory.resolve("r.sock"),
                address -> () -> {});
    }
}
