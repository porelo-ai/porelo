package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import org.fuin.porelo.contracts.base.Json;
import org.junit.jupiter.api.Test;

/**
 * Tests for {@link StartAnswer} and the answer {@link PrintedNotices} gives under {@code --json}:
 * one object alone, whose detail is the refusal's own lines or the refusal said just before it.
 */
class StartAnswerTest {

    private final StringWriter out = new StringWriter();

    private final StartAnswer answer = new StartAnswer(new PrintWriter(out), null);

    private final PrintedNotices notices =
            new PrintedNotices(
                    new PrintWriter(new StringWriter()),
                    new PrintWriter(new StringWriter()),
                    answer);

    private Map<?, ?> answered() {
        assertThat(out.toString().lines().toList()).as("one line alone").hasSize(1);
        return (Map<?, ?>) Json.parseExact(out.toString().strip());
    }

    @Test
    void aRefusalSaidBeforeABlankNoticeIsNotTheDetailOfOneSaidAfterIt() {
        notices.notice(Notice.warning("porelo: an earlier warning"));
        notices.notice(Notice.blank());
        notices.notice(Notice.warning("porelo: refused now"));

        notices.ended(new StartResult.Refused(StartRefusal.NAME_TAKEN, List.of(), false));

        assertThat(answered().get("detail")).as("detail").isEqualTo(List.of("refused now"));
    }

    @Test
    void theDetailOfARefusalSaidBeforeItsEndHoldsAtMostFiftyLines() {
        for (int i = 0; i < 60; i++) {
            notices.notice(Notice.warning("porelo: line " + i));
        }

        notices.ended(new StartResult.Refused(StartRefusal.NAME_TAKEN, List.of(), false));

        final List<?> detail = (List<?>) answered().get("detail");
        assertThat(detail).as("detail").hasSize(50);
        assertThat(detail.getLast()).as("the last line said").isEqualTo("line 59");
    }

    @Test
    void aRefusalsOwnLinesAreItsDetailWhateverWasSaidBefore() {
        notices.notice(Notice.warning("porelo: an earlier warning"));

        notices.ended(
                new StartResult.Refused(StartRefusal.NAME_TAKEN, List.of("its own line"), false));

        assertThat(answered().get("detail")).as("detail").isEqualTo(List.of("its own line"));
    }

    @Test
    void aRunThatEndedBadlyNamesItsTaskAndNoOtherRefusalDoes() {
        answer.ranBadly("porelo-uc_fix", 70, List.of("the agent's run ended otherwise than well"));

        final Map<?, ?> answer = answered();
        assertThat(answer.get("refused")).as("refused").isEqualTo("COMMAND_FAILED");
        assertThat(answer.get("exit")).as("exit").isEqualTo(70L);
        assertThat(answer.get("task")).as("task").isEqualTo("porelo-uc_fix");
        assertThat(StartAnswer.refusal(StartRefusal.COMMAND_FAILED, 70, List.of(), null))
                .as("no task in any other refusal")
                .doesNotContainKey("task");
    }

    @Test
    void manyThreadsAnsweringAtOnceGiveOneAnswer() throws Exception {
        for (int round = 0; round < 200; round++) {
            final StringWriter written = new StringWriter();
            final StartAnswer once = new StartAnswer(new PrintWriter(written), null);
            final CountDownLatch go = new CountDownLatch(1);
            final List<Thread> threads =
                    java.util.stream.IntStream.range(0, 8)
                            .mapToObj(
                                    i ->
                                            Thread.ofPlatform()
                                                    .start(
                                                            () -> {
                                                                try {
                                                                    go.await();
                                                                } catch (InterruptedException ex) {
                                                                    Thread.currentThread()
                                                                            .interrupt();
                                                                }
                                                                once.passed("{\"n\":" + i + "}");
                                                            }))
                            .toList();
            go.countDown();
            for (final Thread each : threads) {
                each.join();
            }
            assertThat(written.toString().lines().toList()).as("round %d", round).hasSize(1);
        }
    }
}
