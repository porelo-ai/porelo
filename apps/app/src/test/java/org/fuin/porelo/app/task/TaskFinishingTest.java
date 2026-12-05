package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.base.PoreloPaths;
import org.fuin.porelo.app.base.TaskDone;
import org.fuin.porelo.core.config.XdgPaths;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Completion cannot be forged or capture a result before its declaration is stored. */
class TaskFinishingTest {
    @TempDir Path dir;

    @Test
    void ownershipPrecedesInvalidParametersAndAllWrites() {
        final List<String> effects = new ArrayList<>();
        final var service =
                new TaskFinishing(
                        task -> true,
                        request -> effects.add("record"),
                        task -> effects.add("take"));
        assertThatThrownBy(
                        () ->
                                service.finish(
                                        new TaskFinishing.Request(
                                                "own",
                                                "other",
                                                TaskDone.Outcome.DONE,
                                                "",
                                                "outcome")))
                .as("a sibling cannot learn parameter refusals or finish another task")
                .isInstanceOf(TaskFinishing.NotItsOwn.class);
        assertThat(effects).as("an unauthorized declaration changes nothing").isEmpty();
    }

    @Test
    void aMissingIdentityCannotFinishEvenForTheNamedCaller() {
        final var service =
                new TaskFinishing(
                        task -> false,
                        request -> {
                            throw new AssertionError("write");
                        },
                        task -> {
                            throw new AssertionError("take");
                        });
        assertThatThrownBy(
                        () ->
                                service.finish(
                                        new TaskFinishing.Request(
                                                "own", "own", TaskDone.Outcome.DONE, "", null)))
                .as("socket names do not replace verified identities")
                .isInstanceOf(TaskFinishing.NotItsOwn.class);
    }

    @Test
    void recordingPrecedesResultCaptureAndFailurePreventsCapture() throws Exception {
        final List<String> effects = new ArrayList<>();
        final var request =
                new TaskFinishing.Request("own", "own", TaskDone.Outcome.BLOCKED, "review", null);
        new TaskFinishing(
                        task -> true,
                        value -> effects.add(value.why()),
                        task -> effects.add("take"))
                .finish(request);
        assertThat(effects)
                .as("a blocker is stored before its handback is taken")
                .containsExactly("review", "take");
        effects.clear();
        assertThatThrownBy(
                        () ->
                                new TaskFinishing(
                                                task -> true,
                                                value -> {
                                                    throw new IOException("write failed");
                                                },
                                                task -> effects.add("take"))
                                        .finish(request))
                .as("storage failures propagate")
                .isInstanceOf(IOException.class);
        assertThat(effects).as("a failed declaration does not take the handback").isEmpty();
    }

    @Test
    void onlyRecordValidationIsMappedToAnInvalidReason() {
        final var request =
                new TaskFinishing.Request("own", "own", TaskDone.Outcome.DONE, "", null);
        assertThatThrownBy(
                        () ->
                                new TaskFinishing(
                                                task -> true,
                                                value -> {
                                                    throw new IllegalArgumentException("reason");
                                                },
                                                task -> {})
                                        .finish(request))
                .as("record validation identifies why")
                .isInstanceOfSatisfying(
                        TaskFinishing.InvalidParameter.class,
                        ex -> assertThat(ex.parameter()).as("invalid field").isEqualTo("why"));
        assertThatThrownBy(
                        () ->
                                new TaskFinishing(
                                                task -> true,
                                                value -> {},
                                                task -> {
                                                    throw new IllegalArgumentException("capture");
                                                })
                                        .finish(request))
                .as("capture failures are not disguised as invalid input")
                .isExactlyInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void invalidParametersAreReportedOnlyForAnOwnedTaskAndNeverWrite() {
        final var service =
                new TaskFinishing(
                        task -> true,
                        request -> {
                            throw new AssertionError("record");
                        },
                        task -> {
                            throw new AssertionError("take");
                        });
        assertThatThrownBy(
                        () ->
                                service.finish(
                                        new TaskFinishing.Request(
                                                "own",
                                                "own",
                                                TaskDone.Outcome.DONE,
                                                "",
                                                "outcome")))
                .as("validated ownership does not turn invalid input into a default completion")
                .isInstanceOfSatisfying(
                        TaskFinishing.InvalidParameter.class,
                        ex ->
                                assertThat(ex.parameter())
                                        .as("invalid outcome")
                                        .isEqualTo("outcome"));
    }

    @Test
    void theRealRecordsRefusalOfItsTextIsMappedOnlyToWhy() {
        final var paths = new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin"));
        for (final var request :
                List.of(
                        new TaskFinishing.Request(
                                "own", "own", TaskDone.Outcome.DONE, "two\nlines", null),
                        new TaskFinishing.Request(
                                "own", "own", TaskDone.Outcome.BLOCKED, " ", null))) {
            assertThatThrownBy(
                            () ->
                                    new TaskFinishing(
                                                    task -> true,
                                                    value ->
                                                            new TaskDone(paths)
                                                                    .record(
                                                                            value.task(),
                                                                            value.outcome(),
                                                                            value.why()),
                                                    task -> {
                                                        throw new AssertionError("take");
                                                    })
                                            .finish(request))
                    .as("TaskDone.Declared's refusal of the text names why and nothing else")
                    .isInstanceOfSatisfying(
                            TaskFinishing.InvalidParameter.class,
                            ex -> assertThat(ex.parameter()).as("invalid field").isEqualTo("why"));
        }
    }
}
