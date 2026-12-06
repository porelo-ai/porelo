package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.model.StartStep;
import org.fuin.porelo.app.model.StartSteps;
import org.junit.jupiter.api.Test;

/**
 * Tests for {@link LaunchReporter}: a refusal line lost, merged or reordered reaches a person, and
 * the daemon's start steps, as something the start did not say.
 */
class LaunchReporterTest {

    /** A writer that keeps each {@code println} call and each flush, in order. */
    private static final class Recording extends PrintWriter {

        private final List<String> calls = new ArrayList<>();

        Recording() {
            super(new StringWriter());
        }

        /**
         * Whether a {@code println(String)} is running, which ends its line with {@code println()}.
         */
        private boolean inLine;

        @Override
        public void println(final String line) {
            calls.add("println:" + line);
            inLine = true;
            try {
                super.println(line);
            } finally {
                inLine = false;
            }
        }

        @Override
        public void println() {
            if (!inLine) {
                calls.add("println");
            }
            super.println();
        }

        @Override
        public void flush() {
            calls.add("flush");
            super.flush();
        }
    }

    /** A reporter whose notices are printed to the two writers, which it also hands on. */
    private static LaunchReporter printing(final PrintWriter out, final PrintWriter err) {
        return new LaunchReporter(new PrintedNotices(out, err), out, err);
    }

    @Test
    void aRefusalIsAValueThatSaysNothingUntilItsLinesAreMade() {
        final Recording out = new Recording();
        final Recording err = new Recording();

        final StartResult.Refused refused =
                printing(out, err).refuse(StartRefusal.WRONG_USE, true, "marker");

        assertThat(refused.exitCode()).isEqualTo(64);
        assertThat(refused.reason()).isEqualTo(StartRefusal.WRONG_USE);
        assertThat(StartLines.lines(refused))
                .containsExactly("porelo: marker", "porelo: nothing was created");
        assertThat(err.calls).as("the launch prints a refusal once it ends with it").isEmpty();
        assertThat(out.calls).isEmpty();
    }

    @Test
    void aRefusalWithACodeOfItsOwnPrintsEachLineOnItsOwnThenFlushesAndAnswersItsCode() {
        final Recording out = new Recording();
        final Recording err = new Recording();

        final int code =
                printing(out, err).refuse(64, "porelo: marker", LaunchReporter.NOTHING_CREATED);

        assertThat(code).isEqualTo(64);
        assertThat(err.calls)
                .containsExactly(
                        "println:porelo: marker", "println:porelo: nothing was created", "flush");
        assertThat(out.calls)
                .as("a refusal says nothing on the output")
                .noneMatch(call -> call.startsWith("println"));
    }

    @Test
    void aWarningPrintsEachLineAndFlushes() {
        final Recording out = new Recording();
        final Recording err = new Recording();

        printing(out, err).warn("porelo: first", "porelo: second");

        assertThat(err.calls)
                .containsExactly("println:porelo: first", "println:porelo: second", "flush");
        assertThat(out.calls).noneMatch(call -> call.startsWith("println"));
    }

    @Test
    void progressIsSaidWithoutAFlushUntilOneIsAsked() {
        final Recording out = new Recording();
        final Recording err = new Recording();
        final LaunchReporter reporter = printing(out, err);

        reporter.say("task           marker");
        reporter.blank();
        assertThat(out.calls).containsExactly("println:task           marker", "println");

        reporter.flushSaid();
        assertThat(out.calls).last().isEqualTo("flush");
        assertThat(err.calls).noneMatch(call -> call.startsWith("println"));
    }

    @Test
    void theWritersHandedOnAreTheOnesItWasGiven() {
        final Recording out = new Recording();
        final Recording err = new Recording();

        final LaunchReporter reporter = printing(out, err);

        assertThat(reporter.out()).isSameAs(out);
        assertThat(reporter.err()).isSameAs(err);
    }

    @Test
    void textACalleeBeganOnTheOutputComesBeforeTheNextLineSaid() {
        final List<Notice> said = new ArrayList<>();
        final StartNotices notices =
                new StartNotices() {
                    @Override
                    public void notice(final Notice notice) {
                        said.add(notice);
                    }

                    @Override
                    public void ended(final StartResult result) {}
                };
        final NoticeWriter out = NoticeWriter.of(notices, Notice.Stream.OUT);
        final LaunchReporter reporter =
                new LaunchReporter(notices, out, NoticeWriter.of(notices, Notice.Stream.ERR));

        out.print("marker begun ");
        reporter.say("task           marker");

        assertThat(said)
                .containsExactly(
                        Notice.printed(Notice.Stream.OUT, "marker begun "),
                        Notice.said("task           marker"));
    }

    @Test
    void aLineACalleePrintsThroughTheReportedWriterReachesTheStartSteps() {
        final List<StartStep> published = new ArrayList<>();
        final StartSteps steps =
                new StartSteps(published::add, new PrintWriter(new StringWriter(), true));
        final StringWriter printed = new StringWriter();
        final PrintWriter out = new PrintWriter(new StringWriter());
        final PrintWriter err = LaunchReporter.reported(new PrintWriter(printed), steps);
        final LaunchReporter reporter = printing(out, err);
        steps.started(StartStep.Step.CHECKS);

        // As a callee handed the reporter's error writer prints, not through the reporter.
        reporter.err().println("porelo: marker refused");
        steps.finish(64);

        assertThat(printed.toString()).isEqualTo("porelo: marker refused" + System.lineSeparator());
        assertThat(published)
                .as("the stage fails with the line the callee printed")
                .last()
                .satisfies(
                        step -> {
                            assertThat(step.state()).isEqualTo(StartStep.State.FAILED);
                            assertThat(step.cause()).contains("marker refused");
                        });
    }
}
