package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.contracts.daemon.taskreports.DoneRequest;
import org.fuin.porelo.contracts.daemon.taskreports.Operation;
import org.fuin.porelo.contracts.http.InvalidParameter;
import org.junit.jupiter.api.Test;

/**
 * What the calls of a task are held to beyond their contract's types.
 *
 * <p>The harm guarded: a number cut to another one, a task named by a path, and a field nobody
 * reads taken without a word.
 */
class TaskCallChecksTest {

    private static void refused(final String field, final Runnable check) {
        assertThatThrownBy(check::run)
                .isInstanceOfSatisfying(
                        InvalidParameter.class,
                        bad -> assertThat(bad.parameter()).isEqualTo(field));
    }

    @Test
    void aNumberTooLargeOrBelowItsStartIsRefusedNamingItsField() {
        refused("from", () -> TaskCallChecks.whole("from", 1L << 32));
        assertThat(TaskCallChecks.whole("from", 7)).isEqualTo(7);
        refused("after", () -> TaskCallChecks.fromZero("after", -1L));
        assertThat(TaskCallChecks.fromZero("after", null)).as("left out").isZero();
        refused("lines", () -> TaskCallChecks.lines(0));
        refused("lines", () -> TaskCallChecks.lines(TaskCallChecks.MOST_LINES + 1L));
        refused("lines", () -> TaskCallChecks.lines((1L << 32) + 5));
        assertThat(TaskCallChecks.lines(TaskCallChecks.MOST_LINES)).isEqualTo(1000);
    }

    @Test
    void aTaskNamedByAPathIsRefused() {
        refused("task", () -> TaskCallChecks.taskNamed("porelo-uc/../other"));
        assertThat(TaskCallChecks.taskNamed("porelo-uc-work")).isEqualTo("porelo-uc-work");
    }

    @Test
    void aFieldTheContractDoesNotHaveIsRefusedNamingTheFirstEvenWhenItIsNull() {
        final Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("task", "porelo-uc-work");
        fields.put("zeta", 1);
        fields.put("note", null);
        refused(
                "note",
                () ->
                        TaskCallChecks.onlyKnown(
                                ContractCalls.call(Callers.PERSON, DoneRequest::read, fields),
                                Operation.DONE));
    }

    // Harm: a build whose reader left is stopped, or its output reaches a reader in pieces.
    @Test
    void linesAreSentWholeAndAReaderThatLeftEndsTheSendingAlone() {
        final List<String> sent = new ArrayList<>();
        final AnswerLines lines =
                new AnswerLines(
                        line -> {
                            if (sent.size() == 2) {
                                throw new IOException("gone");
                            }
                            sent.add(line);
                        });
        for (final String part : List.of("one\ntw", "o\n", "three\n", "four\nfi")) {
            lines.write(part.toCharArray(), 0, part.length());
        }
        assertThat(sent).containsExactly("one", "two");
    }
}
