package org.fuin.porelo.agent.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Tests for the record an agent answers a usage question with, and its shape on the wire. */
class AnswerUsageTest {

    private static AnswerUsage full() {
        return new AnswerUsage(
                "example-format",
                "asked-model",
                "answered-model",
                10L,
                20L,
                30L,
                40L,
                50L,
                AnswerUsage.KINDS,
                Map.of("read", 2L),
                Map.of("cost", "0.25"),
                "stop",
                true,
                false,
                null,
                null);
    }

    @Test
    void aRecordCrossesTheWireAndComesBackEqual() {
        assertThat(AnswerUsage.fromMap(full().asMap()))
                .as("what the adapter answers is what porelo reads")
                .isEqualTo(full());
    }

    @Test
    void aCountTheAnswerDoesNotCarryIsLeftOutAndComesBackNull() {
        final AnswerUsage none =
                new AnswerUsage(
                        "example-format",
                        null,
                        null,
                        null,
                        null,
                        null,
                        7L,
                        null,
                        List.of("output"),
                        Map.of(),
                        Map.of(),
                        null,
                        false,
                        true,
                        null,
                        null);

        assertThat(none.asMap())
                .as("a null member is absent on the wire, as the IDL's optional members are")
                .containsOnlyKeys(
                        "format",
                        "output",
                        "reported",
                        "tools",
                        "reportedCost",
                        "complete",
                        "error");
        assertThat(AnswerUsage.fromMap(none.asMap())).isEqualTo(none);
    }

    @Test
    void aNegativeCountIsRefused() {
        assertThatThrownBy(
                        () ->
                                new AnswerUsage(
                                        "example-format",
                                        null,
                                        null,
                                        -1L,
                                        null,
                                        null,
                                        null,
                                        null,
                                        List.of(),
                                        Map.of(),
                                        Map.of(),
                                        null,
                                        true,
                                        false,
                                        null,
                                        null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("input");
    }

    @Test
    void aPartOutOfShapeIsRefused() {
        final Map<String, Object> good = full().asMap();
        final Map<String, Map<String, Object>> bad = new LinkedHashMap<>();
        bad.put("format with a blank", with(good, "format", "a b"));
        bad.put("an empty format", with(good, "format", ""));
        bad.put("a kind of count that is none", with(good, "reported", List.of("total")));
        bad.put("a kind twice", with(good, "reported", List.of("input", "input")));
        bad.put("a tool called no time", with(good, "tools", Map.of("read", 0L)));
        bad.put("a cost that is no decimal", with(good, "reportedCost", Map.of("cost", "1e3")));
        bad.put("a cost with a sign", with(good, "reportedCost", Map.of("cost", "-1")));
        bad.put("a count that is text", with(good, "output", "many"));
        bad.put("a fractional count", with(good, "output", 1.5));
        bad.put("a missing flag", without(good, "complete"));
        bad.put("a missing format", without(good, "format"));
        bad.forEach(
                (what, said) ->
                        assertThatThrownBy(() -> AnswerUsage.fromMap(said))
                                .as(what)
                                .isInstanceOf(IllegalArgumentException.class));
    }

    @Test
    void theNumberOfToolsAndTheirNamesAreBounded() {
        final Map<String, Long> many = new LinkedHashMap<>();
        for (int i = 0; i <= AnswerUsage.MOST_TOOLS; i++) {
            many.put("tool" + i, 1L);
        }
        assertThatThrownBy(() -> AnswerUsage.fromMap(with(full().asMap(), "tools", many)))
                .as("a bound on what an adapter can make porelo hold")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(
                        () ->
                                AnswerUsage.fromMap(
                                        with(
                                                full().asMap(),
                                                "tools",
                                                Map.of(
                                                        "x".repeat(AnswerUsage.MOST_TOOL_NAME + 1),
                                                        1L))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void modelNamesAndTheFinishReasonAreBoundedAndToolNamesHaveNoControlCharacter() {
        for (final String key : List.of("modelAsked", "modelAnswered", "finishReason")) {
            assertThatThrownBy(
                            () ->
                                    AnswerUsage.fromMap(
                                            with(
                                                    full().asMap(),
                                                    key,
                                                    "x".repeat(AnswerUsage.MOST_TEXT + 1))))
                    .as(key + " too long")
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> AnswerUsage.fromMap(with(full().asMap(), key, "a\nb")))
                    .as(key + " with a control character")
                    .isInstanceOf(IllegalArgumentException.class);
            assertThat(
                            AnswerUsage.fromMap(
                                    with(full().asMap(), key, "x".repeat(AnswerUsage.MOST_TEXT))))
                    .as(key + " at the bound")
                    .isNotNull();
        }
        assertThatThrownBy(
                        () ->
                                AnswerUsage.fromMap(
                                        with(full().asMap(), "tools", Map.of("a\u0007b", 1L))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static Map<String, Object> with(Map<String, Object> base, String key, Object value) {
        final Map<String, Object> copy = new LinkedHashMap<>(base);
        copy.put(key, value);
        return copy;
    }

    private static Map<String, Object> without(Map<String, Object> base, String key) {
        final Map<String, Object> copy = new LinkedHashMap<>(base);
        copy.remove(key);
        return copy;
    }

    @Test
    void theNumberOfCostsAndTheirNamesAreBounded() {
        final Map<String, String> many = new LinkedHashMap<>();
        for (int i = 0; i <= AnswerUsage.MOST_COSTS; i++) {
            many.put("cost" + i, "1");
        }
        assertThatThrownBy(() -> AnswerUsage.fromMap(with(full().asMap(), "reportedCost", many)))
                .as("more than the most costs")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(
                        () ->
                                AnswerUsage.fromMap(
                                        with(
                                                full().asMap(),
                                                "reportedCost",
                                                Map.of(
                                                        "x".repeat(AnswerUsage.MOST_COST_NAME + 1),
                                                        "1"))))
                .as("a name over the longest")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(
                        () ->
                                AnswerUsage.fromMap(
                                        with(full().asMap(), "reportedCost", Map.of("", "1"))))
                .as("an empty name")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(
                        () ->
                                AnswerUsage.fromMap(
                                        with(full().asMap(), "reportedCost", Map.of("a\nb", "1"))))
                .as("a name with a control character")
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theMostCostsAndTheLongestNameAreKept() {
        final Map<String, String> most = new LinkedHashMap<>();
        for (int i = 0; i < AnswerUsage.MOST_COSTS - 1; i++) {
            most.put("cost" + i, "1.5");
        }
        most.put("x".repeat(AnswerUsage.MOST_COST_NAME), "0");

        assertThat(AnswerUsage.fromMap(with(full().asMap(), "reportedCost", most)).reportedCost())
                .hasSize(AnswerUsage.MOST_COSTS);
    }

    private static AnswerUsage limited(Boolean reached, String resets) {
        return new AnswerUsage(
                "example-format",
                "asked-model",
                null,
                null,
                null,
                null,
                null,
                null,
                List.of(),
                Map.of(),
                Map.of(),
                null,
                true,
                true,
                reached,
                resets);
    }

    @Test
    void aLimitReachedAndItsResetCrossTheWireAndComeBackEqual() {
        final AnswerUsage limit = limited(Boolean.TRUE, "2026-12-11T06:00:00.250Z");

        assertThat(limit.asMap())
                .containsEntry("limitReached", Boolean.TRUE)
                .containsEntry("limitResets", "2026-12-11T06:00:00.250Z");
        assertThat(AnswerUsage.fromMap(limit.asMap())).isEqualTo(limit);
        assertThat(AnswerUsage.fromMap(limited(Boolean.TRUE, null).asMap()).limitResets())
                .as("a spent balance names no reset")
                .isNull();
    }

    @Test
    void aLimitIsTrueOrAbsentNeverFalse() {
        assertThatThrownBy(() -> limited(Boolean.FALSE, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("never false");
        assertThat(full().asMap()).doesNotContainKeys("limitReached", "limitResets");
    }

    @Test
    void aResetIsUtcAndOnlyWithALimit() {
        for (final String bad :
                List.of(
                        "2026-12-11T06:00:00+01:00",
                        "2026-12-11",
                        "tomorrow",
                        "2026-13-11T06:00:00Z")) {
            assertThatThrownBy(() -> limited(Boolean.TRUE, bad))
                    .as(bad)
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> limited(null, "2026-12-11T06:00:00Z"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("only with limitReached");
    }
}
