package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.fuin.porelo.app.model.StartStep;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartAnswer;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Guards the progress part of Start's reply without running a machine. */
class StartRepliesTest {
    @ParameterizedTest
    @CsvSource({"true,true", "true,false", "false,true", "false,false"})
    void aStartPreservesTheExactReplySequenceForOptedInLegacyAndCollectedClients(
            boolean streaming, boolean steps) throws java.io.IOException {
        // An unsolicited step-only reply breaks clients that require a line on each continuation.
        final ContractCalls.Sent<StartAnswer> replies = new ContractCalls.Sent<>(streaming);
        final StartReplies progress =
                steps ? new StartReplies(replies, true) : new StartReplies(replies);
        final List<String> collected = new ArrayList<>();
        final Consumer<String> lines =
                line -> {
                    if (streaming) {
                        progress.send(StartAnswer.builder().line(line).build());
                    } else {
                        collected.add(line);
                    }
                };
        final List<StartStep> events =
                List.of(
                        new StartStep(
                                StartStep.Step.SOURCE,
                                StartStep.State.STARTED,
                                "Reading the source",
                                "",
                                ""),
                        new StartStep(
                                StartStep.Step.SOURCE,
                                StartStep.State.DONE,
                                "Reading the source",
                                "",
                                ""),
                        new StartStep(
                                StartStep.Step.IMAGE,
                                StartStep.State.STARTED,
                                "Preparing the image",
                                "",
                                ""),
                        new StartStep(
                                StartStep.Step.IMAGE,
                                StartStep.State.WAITING,
                                "Preparing the image",
                                "podman build",
                                ""));
        lines.accept("first line");
        progress.accept(events.get(0));
        lines.accept("second line");
        progress.accept(events.get(1));
        progress.accept(events.get(2));
        lines.accept("third line");
        progress.accept(events.get(3));
        final StartAnswer.Builder last = StartAnswer.builder().exitCode(0L).output(collected);
        progress.finish(last);
        replies.last(last.build());
        final List<Map<String, Object>> expected = new ArrayList<>();
        if (streaming) {
            expected.add(Map.of("line", "first line"));
            if (steps) {
                expected.add(Map.of("step", events.get(0).asMap()));
            }
            expected.add(Map.of("line", "second line"));
            if (steps) {
                expected.add(Map.of("step", events.get(1).asMap()));
                expected.add(Map.of("step", events.get(2).asMap()));
            }
            expected.add(Map.of("line", "third line"));
            if (steps) {
                expected.add(Map.of("step", events.get(3).asMap()));
            }
            expected.add(Map.of("exitCode", 0L, "output", List.of()));
        } else {
            expected.add(
                    Map.of(
                            "exitCode",
                            0L,
                            "output",
                            List.of("first line", "second line", "third line"),
                            "steps",
                            events.stream().map(StartStep::asMap).toList()));
        }
        assertThat(replies.documents())
                .as("reply order and shape must preserve legacy lines and opt-in steps exactly")
                .containsExactlyElementsOf(expected);
    }
}
