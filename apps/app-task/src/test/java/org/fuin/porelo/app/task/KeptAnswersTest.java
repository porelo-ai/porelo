package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * How long a check before a start stands on what a repository answered. Harm: an answer outlives
 * the access it was given for.
 */
class KeptAnswersTest {

    @TempDir Path dir;

    private final AtomicLong nanos = new AtomicLong();

    private final AtomicLong millis = new AtomicLong(1_000_000);

    private final AtomicInteger asked = new AtomicInteger();

    private final KeptAnswers kept = new KeptAnswers(nanos::get, millis::get);

    private @Nullable AccessStamp now;

    private LimitFactors limits = LimitFactors.DEFAULT;

    @BeforeEach
    void machine() throws Exception {
        now = stamp("one");
    }

    /** The stamp of this machine once a file of the project says something. */
    private AccessStamp stamp(final String said) throws Exception {
        final Path file = Files.writeString(dir.resolve("project.yml"), said);
        final AccessStamp stamp =
                AccessStamp.of(
                        AccessStamp.Parts.of(
                                new PoreloContext(
                                        new FakeCommandRunner(),
                                        new PoreloPaths(
                                                XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                                        arguments -> 0)),
                        "p",
                        file);
        assertThat(stamp).isNotNull();
        return stamp;
    }

    private void passes(final long milliseconds) {
        nanos.addAndGet(TimeUnit.MILLISECONDS.toNanos(milliseconds));
        millis.addAndGet(milliseconds);
    }

    private String ask(final Object question, final boolean good) {
        return ask(question, good, () -> {});
    }

    private String ask(final Object question, final boolean good, final Runnable meanwhile) {
        return kept.reading(() -> now, limits)
                .of(
                        question,
                        String.class,
                        () -> {
                            meanwhile.run();
                            return new KeptAnswers.Heard<>(
                                    "answer " + asked.incrementAndGet(), good);
                        });
    }

    @Test
    void anAnswerIsTakenOverForThirtySecondsFromTheMomentItCameHoweverOftenItIsUsed() {
        assertThat(ask("q", true, () -> passes(20_000))).isEqualTo("answer 1");
        passes(29_999);
        assertThat(ask("q", true)).isEqualTo("answer 1");
        passes(1);
        assertThat(ask("q", true)).as("thirty seconds after it came").isEqualTo("answer 2");
    }

    @Test
    void howLongAnAnswerIsTakenOverFollowsThePollingFactor() {
        limits = new LimitFactors(BigDecimal.ONE, BigDecimal.ONE, BigDecimal.TWO, BigDecimal.ONE);
        ask("q", true);
        passes(59_999);
        assertThat(ask("q", true)).as("twice thirty seconds").isEqualTo("answer 1");
        passes(1);
        assertThat(ask("q", true)).as("once they passed").isEqualTo("answer 2");
    }

    @Test
    void anAnswerFromBeforeTheMachineSleptOrItsClockWasSetIsNotTakenOver() {
        ask("q", true);
        millis.addAndGet(30_000);
        assertThat(ask("q", true)).as("the machine slept").isEqualTo("answer 2");
        millis.addAndGet(-1);
        assertThat(ask("q", true)).as("the clock went back").isEqualTo("answer 3");
    }

    @Test
    void anotherQuestionIsAsked() {
        ask("q", true);
        assertThat(ask("r", true)).isEqualTo("answer 2");
        assertThat(ask("q", true)).isEqualTo("answer 1");
    }

    @Test
    void aRefusalIsAskedAgain() {
        ask("q", false);
        assertThat(ask("q", true)).isEqualTo("answer 2");
    }

    // Harm: a slow answer from before the access was taken away covers the refusal after it.
    @Test
    void aRefusalOutlivesAnOlderQuestionThatIsStillUnderWay() {
        ask("q", true, () -> ask("q", false));
        assertThat(ask("q", true)).isEqualTo("answer 3");
    }

    @Test
    void anyChangeEndsEveryAnswerAlsoOnceItIsTakenBack() throws Exception {
        final AccessStamp before = now;
        ask("q", true);
        ask("r", true);
        now = stamp("another");
        assertThat(ask("q", true)).isEqualTo("answer 3");
        now = before;
        assertThat(ask("r", true)).isEqualTo("answer 4");
    }

    // Harm: the access changes while the question is out, and the old answer counts as the new's.
    @Test
    void aChangeWhileItIsAskedIsAChange() {
        ask(
                "q",
                true,
                () -> {
                    try {
                        now = stamp("another");
                    } catch (final Exception ex) {
                        throw new IllegalStateException(ex);
                    }
                });
        assertThat(ask("q", true)).isEqualTo("answer 2");
    }

    @Test
    void withoutAStampNothingIsKeptAndWhatWasIsGone() {
        final AccessStamp before = now;
        ask("q", true);
        now = null;
        assertThat(ask("q", true)).isEqualTo("answer 2");
        assertThat(ask("q", true)).isEqualTo("answer 3");
        now = before;
        assertThat(ask("q", true)).isEqualTo("answer 4");
    }

    @Test
    void anAnswerThatCameAsItsCallWasCalledOffIsNotKept() {
        try {
            ask("q", true, () -> Thread.currentThread().interrupt());
        } finally {
            Thread.interrupted();
        }
        assertThat(ask("q", true)).isEqualTo("answer 2");
    }

    @Test
    void theOldestGoesFirst() {
        for (int each = 0; each <= KeptAnswers.MOST; each++) {
            ask(each, true);
        }
        final int all = asked.get();
        ask(1, true);
        ask(KeptAnswers.MOST, true);
        assertThat(asked).as("the second and the newest are kept").hasValue(all);
        ask(0, true);
        assertThat(asked).as("the first is gone").hasValue(all + 1);
    }
}
