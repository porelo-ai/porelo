package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.app.task.Notice;
import org.fuin.porelo.app.task.StartRefusal;
import org.fuin.porelo.app.task.StartResult;
import org.junit.jupiter.api.Test;

/** The lines of one start's answer, in the order its notices came, streamed or kept. */
class StartAnswerTest {

    @Test
    void bothStreamsGoIntoOneAnswerInTheOrderTheyWereSaid() {
        final StartAnswer answer = StartAnswer.collected();

        answer.notice(Notice.said("porelo: making acme"));
        answer.notice(Notice.warning("porelo: the image is old"));
        answer.notice(Notice.blank());
        answer.notice(Notice.printed(Notice.Stream.OUT, "built\n"));
        answer.ended(new StartResult.Refused(StartRefusal.WRONG_USE, List.of("short: no"), true));

        assertThat(answer.output())
                .containsExactly(
                        "porelo: making acme",
                        "porelo: the image is old",
                        "",
                        "built",
                        "porelo: short: no",
                        "porelo: nothing was created",
                        "");
        assertThat(answer.lines())
                .containsExactly(
                        "porelo: making acme",
                        "porelo: the image is old",
                        "",
                        "built",
                        "porelo: short: no",
                        "porelo: nothing was created");
    }

    @Test
    void textBegunOnOneStreamIsEndedBeforeTheNextLineOfTheOther() {
        final StartAnswer answer = StartAnswer.collected();

        answer.notice(Notice.printed(Notice.Stream.OUT, "pulling "));
        answer.notice(Notice.printed(Notice.Stream.OUT, "acme"));
        answer.notice(Notice.printed(Notice.Stream.ERR, " failed\n"));
        answer.writer().print("left");

        assertThat(answer.output()).containsExactly("pulling acme failed", "left");
        assertThat(answer.lines()).containsExactly("pulling acme failed", "left");
    }

    @Test
    void aStreamedAnswerSendsEachLineOnceItEndsAndKeepsNone() {
        final List<String> sent = new ArrayList<>();
        final StartAnswer answer = StartAnswer.streamed(sent::add);

        answer.notice(Notice.printed(Notice.Stream.ERR, "half"));
        assertThat(sent).isEmpty();
        answer.writer().println(" a line");
        answer.notice(Notice.said("porelo: next"));

        assertThat(sent).containsExactly("half a line", "porelo: next");
        assertThat(answer.output()).isEmpty();
        assertThat(answer.lines()).isEmpty();
    }

    @Test
    void aStreamedRefusalAndAFailureSendTheirLines() {
        final List<String> sent = new ArrayList<>();
        final StartAnswer refused = StartAnswer.streamed(sent::add);
        refused.ended(new StartResult.Refused(StartRefusal.WRONG_USE, List.of("short: no"), true));
        assertThat(sent).containsExactly("porelo: short: no", "porelo: nothing was created");

        final List<String> failed = new ArrayList<>();
        final StartAnswer failing = StartAnswer.streamed(failed::add);
        failing.ended(new StartResult.Failed(StartRefusal.WRONG_USE, List.of("it broke")));
        assertThat(failed).containsExactly("porelo: it broke");
    }

    @Test
    void aResultThatIsNoRefusalPrintsNothing() {
        final StartAnswer answer = StartAnswer.collected();

        answer.ended(new StartResult.Started(0));

        assertThat(answer.lines()).isEmpty();
        assertThat(answer.output()).containsExactly("");
    }

    @Test
    void anEmptyAnswerHasOnlyTheEmptyEndInItsOutput() {
        final StartAnswer answer = StartAnswer.collected();

        assertThat(answer.output()).containsExactly("");
        assertThat(answer.lines()).isEmpty();
    }

    @Test
    void aPrintedNoticeOfTwoLinesIsTwoLines() {
        final StartAnswer answer = StartAnswer.collected();

        answer.notice(Notice.printed(Notice.Stream.OUT, "a\nb\n"));

        assertThat(answer.lines()).containsExactly("a", "b");
        assertThat(answer.output()).containsExactly("a", "b", "");
    }

    @Test
    void theListsTakenAreNotChangedByLaterWork() {
        final StartAnswer answer = StartAnswer.collected();
        answer.notice(Notice.said("one"));
        final List<String> taken = answer.lines();

        assertThatThrownBy(() -> taken.add("x")).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> answer.output().add("x"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void twoThreadsSayingLinesAtOnceLoseNoLineAndSplitNone() throws Exception {
        final int each = 2000;
        final StartAnswer collected = StartAnswer.collected();
        final List<String> sent = new CopyOnWriteArrayList<>();
        final StartAnswer streamed = StartAnswer.streamed(sent::add);

        for (final StartAnswer answer : List.of(collected, streamed)) {
            final CountDownLatch go = new CountDownLatch(1);
            final Thread notices =
                    new Thread(
                            () ->
                                    say(
                                            go,
                                            each,
                                            i -> {
                                                answer.notice(Notice.said("n" + i));
                                            }));
            final Thread writes =
                    new Thread(
                            () ->
                                    say(
                                            go,
                                            each,
                                            i -> {
                                                answer.writer().println("w" + i);
                                            }));
            notices.start();
            writes.start();
            go.countDown();
            notices.join(TimeUnit.SECONDS.toMillis(30));
            writes.join(TimeUnit.SECONDS.toMillis(30));
        }

        final List<String> expected = new ArrayList<>();
        for (int i = 0; i < each; i++) {
            expected.add("n" + i);
            expected.add("w" + i);
        }
        final List<String> got = collected.lines();
        assertThat(got).hasSize(2 * each).containsExactlyInAnyOrderElementsOf(expected);
        assertThat(sent).hasSize(2 * each).containsExactlyInAnyOrderElementsOf(expected);
        // Each thread's own lines keep their order.
        assertThat(got.stream().filter(line -> line.startsWith("w")).toList())
                .isEqualTo(expected.stream().filter(line -> line.startsWith("w")).toList());
    }

    @Test
    void aNoticeAfterTheReplyWasTakenIsNotStreamed() {
        final List<String> sent = new ArrayList<>();
        final StartAnswer answer = StartAnswer.streamed(sent::add);
        answer.notice(Notice.said("before"));

        assertThat(answer.output()).isEmpty();
        answer.notice(Notice.said("late"));
        answer.writer().println("later");

        assertThat(sent).containsExactly("before");
    }

    @Test
    void aNoticeAfterCloseIsDroppedInBothModes() {
        final List<String> sent = new ArrayList<>();
        final StartAnswer streamed = StartAnswer.streamed(sent::add);
        final StartAnswer collected = StartAnswer.collected();
        for (final StartAnswer answer : List.of(streamed, collected)) {
            answer.notice(Notice.said("before"));
            answer.close();
            answer.notice(Notice.said("late"));
        }

        assertThat(sent).containsExactly("before");
        assertThat(collected.lines()).containsExactly("before");
    }

    private static void say(
            final CountDownLatch go, final int times, final java.util.function.IntConsumer saying) {
        try {
            go.await();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return;
        }
        for (int i = 0; i < times; i++) {
            saying.accept(i);
        }
    }
}
