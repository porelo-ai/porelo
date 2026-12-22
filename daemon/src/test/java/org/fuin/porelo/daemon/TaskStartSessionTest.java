package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.task.Notice;
import org.fuin.porelo.app.task.StartNotices;
import org.fuin.porelo.app.task.StartRefusal;
import org.fuin.porelo.app.task.StartResult;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartRequest;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * What a new attended start does with its session once its task stands: started when the start asks
 * for it, answered as the session start answered, and left alone otherwise.
 *
 * <p>The harm guarded: a session started that nobody asked for, a refusal answered as a start, or
 * its end said twice or not at all.
 */
class TaskStartSessionTest {

    private static final String CONTAINER = "porelo-uc_t1";

    /** Keeps each end said. */
    private static final class Ends implements StartNotices {
        final List<StartResult> ended = new ArrayList<>();

        @Override
        public void notice(final Notice notice) {
            // Only the ends are counted.
        }

        @Override
        public void ended(final StartResult result) {
            ended.add(result);
        }
    }

    /** Records each session start and answers as told. */
    private static final class Opener implements TaskStart.SessionOpener {
        final List<String> opened = new ArrayList<>();
        private final StartResult.@Nullable Failed answer;

        Opener(final StartResult.@Nullable Failed answer) {
            this.answer = answer;
        }

        @Override
        public StartResult.@Nullable Failed open(
                final PoreloContext context,
                final String container,
                final String project,
                final @Nullable String opening,
                final StartNotices notices) {
            opened.add(container + " " + project + " " + opening);
            return answer;
        }
    }

    private static @Nullable Integer opened(
            final Map<String, Object> asked,
            final Opener opener,
            final Ends ends,
            final List<StartRefusal> why) {
        return TaskStart.openedAtOnce(
                PoreloContext.UNSET,
                ContractCalls.read(StartRequest::read, asked),
                CONTAINER,
                "uc",
                "say hello",
                ends,
                opener,
                why::add);
    }

    @Test
    void aStartThatAsksForItsSessionStartsItAndAnswersStarted() {
        final Opener opener = new Opener(null);
        final Ends ends = new Ends();
        final List<StartRefusal> why = new ArrayList<>();

        final Integer code =
                opened(Map.of("mode", "AGENT", "openSession", true), opener, ends, why);

        assertThat(code).isZero();
        assertThat(opener.opened).containsExactly(CONTAINER + " uc say hello");
        assertThat(ends.ended).as("a start that stands says no end here").isEmpty();
        assertThat(why).isEmpty();
    }

    @Test
    void aRefusedSessionAnswersItsReasonAndCodeAndSaysItsEndOnce() {
        final StartResult.Failed refused =
                new StartResult.Failed(
                        StartRefusal.BINARY_REFUSED, List.of("the agent stub is not started"));
        final Opener opener = new Opener(refused);
        final Ends ends = new Ends();
        final List<StartRefusal> why = new ArrayList<>();

        final Integer code =
                opened(Map.of("mode", "AGENT", "openSession", true), opener, ends, why);

        assertThat(code).isEqualTo(StartRefusal.BINARY_REFUSED.exitCode());
        assertThat(why).containsExactly(StartRefusal.BINARY_REFUSED);
        assertThat(ends.ended).containsExactly(refused);
    }

    @Test
    void aStartThatDoesNotAskStartsNoSession() {
        for (final Map<String, Object> asked :
                List.<Map<String, Object>>of(
                        Map.of("mode", "AGENT"), Map.of("mode", "AGENT", "openSession", false))) {
            final Opener opener = new Opener(null);
            final Ends ends = new Ends();

            assertThat(opened(asked, opener, ends, new ArrayList<>())).as("%s", asked).isNull();
            assertThat(opener.opened).as("%s", asked).isEmpty();
            assertThat(ends.ended).isEmpty();
        }
    }
}
