package org.fuin.porelo.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The account's usage limit records: keyed, cleared, ended and read as List names them. */
class UsageLimitsTest {

    private static final Instant AT = Instant.parse("2026-12-11T06:00:00Z");

    private static final UsageLimits.Key ONE = new UsageLimits.Key("agent", "provider", "key-one");

    private static final UsageLimits.Key OTHER =
            new UsageLimits.Key("agent", "provider", "key-two");

    @TempDir Path dir;

    private final List<String> skipped = new ArrayList<>();

    private UsageLimits limits() {
        return new UsageLimits(dir.resolve("usage-limits"));
    }

    private List<UsageLimits.Limit> standing(Instant now) {
        return limits().standing(now, skipped::add).orElseThrow();
    }

    @Test
    void aFreshAccountHasNoLimitAndNoDirectory() {
        assertThat(standing(AT)).isEmpty();
        assertThat(dir.resolve("usage-limits")).doesNotExist();
    }

    @Test
    void aReachedLimitStandsUntilItsResetAndKeepsItsFirstSince() throws Exception {
        limits().reached(ONE, "model", AT, "2026-12-11T08:00:00Z");
        limits().reached(ONE, "model", AT.plusSeconds(60), "2026-12-11T08:00:00Z");

        final UsageLimits.Limit limit = standing(AT.plusSeconds(120)).getFirst();
        assertThat(limit.since()).as("the earlier since, while it stood").isEqualTo(AT);
        assertThat(limit.asMap())
                .containsEntry("agent", "agent")
                .containsEntry("provider", "provider")
                .containsEntry("until", "2026-12-11T08:00:00Z")
                .doesNotContainKey("credential");
        assertThat(standing(Instant.parse("2026-12-11T08:00:00Z")))
                .as("ended at its reset")
                .isEmpty();
    }

    @Test
    void aLimitWithoutResetEndsAfterTheFixedHourAndAFarResetIsCapped() throws Exception {
        limits().reached(ONE, "model", AT, null);
        limits().reached(OTHER, "model", AT, "not a time");

        assertThat(standing(AT.plus(UsageLimits.WITHOUT_UNTIL).minusSeconds(1))).hasSize(1);
        assertThat(standing(AT.plus(UsageLimits.WITHOUT_UNTIL))).isEmpty();

        limits().reached(ONE, "model", AT, "2027-12-11T06:00:00Z");
        assertThat(standing(AT).getFirst().asMap())
                .containsEntry("until", AT.plus(UsageLimits.MOST_AHEAD).toString());
    }

    @Test
    void onlyAPositiveAnswerOfTheSameKeyAndModelBegunAfterTheRecordClearsIt() throws Exception {
        limits().reached(ONE, "model", AT, "2026-12-11T08:00:00Z");

        limits().answered(OTHER, "model", AT.plusSeconds(1));
        limits().answered(ONE, "another-model", AT.plusSeconds(1));
        limits().answered(ONE, "model", AT.minusSeconds(1));
        assertThat(standing(AT.plusSeconds(2)))
                .as("another credential, another model and a success begun before the limit")
                .hasSize(1);

        limits().answered(ONE, "model", AT.plusSeconds(1));
        assertThat(standing(AT.plusSeconds(2))).isEmpty();
    }

    @Test
    void oneCredentialsLimitIsListedOncePerAgentAndProvider() throws Exception {
        limits().reached(ONE, "model", AT, "2026-12-11T07:00:00Z");
        limits().reached(OTHER, "model", AT.plusSeconds(30), "2026-12-11T09:00:00Z");

        final List<UsageLimits.Limit> listed = standing(AT.plusSeconds(60));
        assertThat(listed).hasSize(1);
        assertThat(listed.getFirst().since()).isEqualTo(AT);
        assertThat(listed.getFirst().asMap()).containsEntry("until", "2026-12-11T09:00:00Z");
    }

    @Test
    void namesThatLookLikePathsStayInsideTheDirectory() throws Exception {
        final UsageLimits.Key odd = new UsageLimits.Key("../agent", "pro/vider", "--key");
        limits().reached(odd, null, AT, null);

        try (var files = Files.list(dir.resolve("usage-limits"))) {
            assertThat(files.map(f -> f.getFileName().toString()).toList())
                    .allMatch(name -> name.matches("[0-9a-f]{64}\\.(json|lock)"));
        }
        assertThat(standing(AT).getFirst().agent()).isEqualTo("../agent");
        assertThatThrownBy(() -> new UsageLimits.Key("agent", "provider", "bad\nname"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aRecordThatDoesNotReadIsSkippedAndAnUnreadableDirectoryAnswersNothing() throws Exception {
        limits().reached(ONE, "model", AT, null);
        Files.writeString(dir.resolve("usage-limits").resolve("broken.json"), "{");

        assertThat(standing(AT)).hasSize(1);
        assertThat(skipped).singleElement().asString().contains("broken.json");

        final Path notADirectory = dir.resolve("file");
        Files.writeString(notADirectory, "x");
        assertThat(new UsageLimits(notADirectory).standing(AT, skipped::add)).isEmpty();
    }

    @Test
    void writersOfManyTasksLeaveOneRecord() throws Exception {
        try (var pool = Executors.newFixedThreadPool(8)) {
            final List<Future<?>> done = new ArrayList<>();
            for (int i = 0; i < 64; i++) {
                final Instant at = AT.plus(Duration.ofMillis(i));
                done.add(
                        pool.submit(
                                () -> {
                                    limits().reached(ONE, "model", at, null);
                                    return null;
                                }));
            }
            for (final Future<?> each : done) {
                each.get();
            }
        }
        try (var files = Files.list(dir.resolve("usage-limits"))) {
            assertThat(files.filter(f -> f.toString().endsWith(".json")).count()).isEqualTo(1);
        }
        assertThat(skipped).isEmpty();
        assertThat(standing(AT.plusSeconds(1))).hasSize(1);
    }

    @Test
    void aRecordThatDoesNotReadNeverKeepsALimitOutAndAPositiveAnswerClearsIt() throws Exception {
        limits().reached(ONE, "model", AT, null);
        final Path record;
        try (var files = Files.list(dir.resolve("usage-limits"))) {
            record = files.filter(f -> f.toString().endsWith(".json")).findFirst().orElseThrow();
        }
        Files.writeString(record, "{");

        limits().reached(ONE, "model", AT.plusSeconds(1), null);
        assertThat(standing(AT.plusSeconds(2))).as("written over").hasSize(1);

        Files.writeString(record, "{");
        limits().answered(ONE, "model", AT.plusSeconds(3));
        assertThat(record).doesNotExist();
    }
}
