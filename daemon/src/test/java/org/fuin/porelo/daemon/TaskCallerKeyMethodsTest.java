package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.junit.jupiter.api.Test;

/**
 * A start carries its caller's own key, refused before anything starts when no listing holds it.
 */
class TaskCallerKeyMethodsTest {

    @Test
    void aStartWithoutAKeyHasNone() {
        assertThat(StartCalls.callerKey(Map.of())).as("callerKey is optional").isNull();
    }

    @Test
    void aStartsKeyIsTakenAsGiven() {
        // Opaque: neither trimmed nor judged, so the caller finds exactly what it gave.
        final String key = " offer 17/a:" + "x".repeat(188);
        assertThat(StartCalls.callerKey(Map.of("callerKey", key))).isEqualTo(key);
    }

    @Test
    void aKeyTooLongWithAControlCharacterOrNotAStringIsRefused() {
        for (final Object given : List.of("k".repeat(201), "a\nb", "a\u0000b", "\u007f", 17)) {
            assertThatThrownBy(() -> StartCalls.callerKey(Map.of("callerKey", given)))
                    .as("%s", given)
                    .isInstanceOf(VarlinkException.class)
                    .hasMessageContaining("InvalidParameter");
        }
    }

    @Test
    void aKeyATaskHoldsIsTheContractsErrorNamingThatTask() {
        assertThatThrownBy(
                        () ->
                                TaskStart.callerKeyRefused(
                                        new org.fuin.porelo.app.task.CallerKeyClaims.Used(
                                                "porelo-p_work", "2026-11-12T10:00:00Z", true)))
                .isInstanceOfSatisfying(
                        VarlinkException.class,
                        refused -> {
                            assertThat(refused.getErrorName())
                                    .isEqualTo("org.fuin.porelo.Tasks1.CallerKeyUsed");
                            assertThat(refused.getParameters())
                                    .containsOnly(
                                            Map.entry("task", "porelo-p_work"),
                                            Map.entry("startedAt", "2026-11-12T10:00:00Z"),
                                            Map.entry("ended", true));
                        });
    }

    @Test
    void aStartDrawingFromAStockNeedsACallerKeyAndNoTaskName() {
        assertThat(StartCalls.certifiedAheadRefused(Map.of())).as("not asked for").isNull();
        assertThat(StartCalls.certifiedAheadRefused(Map.of("certifiedAhead", "")))
                .as("empty is none")
                .isNull();
        assertThat(
                        StartCalls.certifiedAheadRefused(
                                Map.of("certifiedAhead", "nightly", "callerKey", "k")))
                .isNull();
        assertThat(StartCalls.certifiedAheadRefused(Map.of("certifiedAhead", "nightly")))
                .contains("needs a caller key");
        assertThat(
                        StartCalls.certifiedAheadRefused(
                                Map.of(
                                        "certifiedAhead",
                                        "nightly",
                                        "callerKey",
                                        "k",
                                        "task",
                                        "work")))
                .contains("takes no task name");
        assertThatThrownBy(() -> StartCalls.certifiedAhead(Map.of("certifiedAhead", 3)))
                .isInstanceOf(VarlinkException.class)
                .hasMessageContaining("InvalidParameter");
    }

    @Test
    void aPurposeWithNoKeyLeftIsTheContractsErrorNamingProjectAndPurpose() {
        assertThatThrownBy(
                        () ->
                                TaskStart.noCertifiedKeyRefused(
                                        new org.fuin.porelo.app.task.TaskLaunch.NoCertifiedKey(
                                                "p", "nightly")))
                .isInstanceOfSatisfying(
                        VarlinkException.class,
                        refused -> {
                            assertThat(refused.getErrorName())
                                    .isEqualTo("org.fuin.porelo.Tasks1.NoCertifiedKey");
                            assertThat(refused.getParameters())
                                    .containsOnly(
                                            Map.entry("project", "p"),
                                            Map.entry("purpose", "nightly"));
                        });
        TaskStart.noCertifiedKeyRefused(null);
    }

    @Test
    void aStockReleasedForOtherRepositoriesIsTheContractsErrorNamingTheRepository() {
        assertThatThrownBy(
                        () ->
                                TaskStart.notReleasedRefused(
                                        new org.fuin.porelo.app.task.TaskLaunch.NotReleased(
                                                "p", "nightly", "web")))
                .isInstanceOfSatisfying(
                        VarlinkException.class,
                        refused -> {
                            assertThat(refused.getErrorName())
                                    .isEqualTo("org.fuin.porelo.Tasks1.NotReleased");
                            assertThat(refused.getParameters())
                                    .containsOnly(
                                            Map.entry("project", "p"),
                                            Map.entry("purpose", "nightly"),
                                            Map.entry("repository", "web"));
                        });
        assertThatThrownBy(
                        () ->
                                TaskStart.notReleasedRefused(
                                        new org.fuin.porelo.app.task.TaskLaunch.NotReleased(
                                                "p", "nightly", null)))
                .as("a start that reads the whole project names no repository")
                .isInstanceOfSatisfying(
                        VarlinkException.class,
                        refused ->
                                assertThat(refused.getParameters())
                                        .containsOnly(
                                                Map.entry("project", "p"),
                                                Map.entry("purpose", "nightly")));
        assertThat(TaskStart.word(org.fuin.porelo.app.task.StartRefusal.NOT_RELEASED))
                .isEqualTo("not_released");
        assertThat(org.fuin.porelo.app.task.StartRefusal.NOT_RELEASED.exitCode()).isEqualTo(69);
        TaskStart.notReleasedRefused(null);
    }

    @Test
    void aStartNoTaskHoldsTheKeyOfRefusesNothing() {
        TaskStart.callerKeyRefused(null);
    }
}
