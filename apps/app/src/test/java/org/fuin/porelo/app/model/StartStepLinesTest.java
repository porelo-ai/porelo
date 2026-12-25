package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.core.process.StepLog;
import org.fuin.porelo.runtime.container.ImageCache;
import org.fuin.porelo.runtime.container.ImagePart;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Tests what the steps of a start write to the step log. Harm: a step without its end is taken for
 * one that was cut off, a wrong result sends the search to the wrong step, and a directory or a
 * cause in a line tells others what a person works on.
 */
class StartStepLinesTest {

    private final List<String> lines = new ArrayList<>();

    private final StepLog.Installed installed =
            StepLog.install(StepLog.of("porelo", line -> lines.add(told(line))));

    private final StartSteps steps = new StartSteps(step -> {});

    /** A line without what differs in each run: its time, the process and the duration. */
    static String told(final String line) {
        return line.replaceAll("^\\S+ porelo\\[\\d+\\] ", "").replaceAll(" ms=\\d+$", "");
    }

    @AfterEach
    void putBack() {
        installed.close();
        Thread.interrupted();
    }

    private void logged() {
        steps.logged(() -> "t");
    }

    // Harm: a reader who waits for the end of a start waits for ever, or goes on before its task is
    // up, and time before the first step or before the helpers has no name.
    @Test
    void aStartAsAWholeEndsWhenItsTaskIsUpAndNamesTheTimeBeforeItsFirstStep() {
        final StartSteps.Whole whole = StartSteps.Whole.begin();
        steps.within(whole);
        logged();
        steps.started(StartStep.Step.SOURCE);
        steps.placingFiles();
        steps.started(StartStep.Step.HELPERS);
        steps.done(StartStep.Step.HELPERS);
        steps.taskUp();
        steps.started(StartStep.Step.AGENT);
        steps.finish(1);
        steps.unlogged();
        whole.close();

        assertThat(lines)
                .containsExactly(
                        "step=1 task=- start-task start",
                        "step=2 task=- start-request start",
                        "step=3 task=t start-source start",
                        "step=2 task=t start-request end result=ok",
                        "step=3 task=t start-source end result=ok",
                        "step=4 task=t start-files start",
                        "step=4 task=t start-files end result=ok",
                        "step=5 task=t start-helpers start",
                        "step=5 task=t start-helpers end result=ok",
                        "step=1 task=t start-task end result=ok",
                        "step=6 task=t start-agent start",
                        "step=6 task=t start-agent end result=failed");
    }

    @Test
    void aStartThatEndsBeforeItsFirstStepEndsAsFailed() {
        StartSteps.Whole.begin().close();

        assertThat(lines)
                .containsExactly(
                        "step=1 task=- start-task start",
                        "step=2 task=- start-request start",
                        "step=2 task=- start-request end result=failed",
                        "step=1 task=- start-task end result=failed");
    }

    @Test
    void placingTheFilesThatFailsEndsItsStepAndTheStartAsFailed() {
        steps.within(StartSteps.Whole.begin());
        logged();
        steps.started(StartStep.Step.CONTAINER);
        steps.done(StartStep.Step.CONTAINER);
        steps.placingFiles();
        steps.logEnded();

        assertThat(lines)
                .endsWith(
                        "step=4 task=t start-files end result=failed",
                        "step=1 task=t start-task end result=failed");
    }

    @Test
    void aStartThatBeginsAgainEndsAsAWholeAsCanceled() {
        steps.within(StartSteps.Whole.begin());
        logged();
        steps.started(StartStep.Step.CHECKS);
        steps.canceled();
        steps.finish(75);
        steps.unlogged();

        assertThat(lines).last().isEqualTo("step=1 task=t start-task end result=canceled");
    }

    @Test
    void aTaskThatExistsAlreadyIsNamedByTheEndOfItsStart() {
        final StartSteps.Whole whole = StartSteps.Whole.begin();
        // Bringing it back runs through the same steps, before anybody says which task it is.
        steps.within(whole);
        steps.started(StartStep.Step.HELPERS);
        steps.finish(0);
        whole.found("there");
        whole.done();
        whole.close();

        assertThat(lines)
                .endsWith(
                        "step=2 task=there start-request end result=ok",
                        "step=1 task=there start-task end result=ok");
    }

    @Test
    void everyStepHasOneFixedNameOfItsOwn() {
        logged();
        for (final StartStep.Step step : StartStep.Step.values()) {
            steps.started(step);
        }
        steps.finish(0);

        assertThat(lines)
                .filteredOn(line -> line.endsWith(" start"))
                .extracting(line -> line.split(" ")[2])
                .containsExactly(
                        "start-checkout",
                        "start-source",
                        "start-checks",
                        "start-credentials",
                        "start-workspace",
                        "start-conversation",
                        "start-image",
                        "image-prepare",
                        "start-container",
                        "start-helpers",
                        "start-agent");
        assertThat(lines).filteredOn(line -> line.endsWith(" end result=ok")).hasSize(11);
    }

    @Test
    void aStepEndsBeforeTheNextBegins() {
        logged();
        steps.started(StartStep.Step.SOURCE);
        steps.started(StartStep.Step.SOURCE);
        steps.started(StartStep.Step.IMAGE);
        steps.imageStarted();
        steps.imageDone();
        steps.finish(0);
        steps.unlogged();

        assertThat(lines)
                .as("a step begun twice and a wait inside one have no line")
                .containsExactly(
                        "step=1 task=t start-source start",
                        "step=1 task=t start-source end result=ok",
                        "step=2 task=t start-image start",
                        "step=3 task=t image-prepare start",
                        "step=3 task=t image-prepare end result=ok",
                        "step=2 task=t start-image end result=ok");
    }

    @Test
    void thePartsOfTheImageStandWithinItsOwnTwoLines() {
        logged();
        steps.imageStarted();
        steps.partBegan(ImagePart.BASE);
        steps.partEnded(null, null);
        steps.partBegan(ImagePart.PACKAGES);
        steps.partEnded(ImageCache.ALL, null);
        steps.partBegan(ImagePart.AGENT);
        steps.partEnded(ImageCache.SOME, null);
        steps.partBegan(ImagePart.PROJECT);
        steps.partEnded(ImageCache.NONE, null);
        steps.partBegan(ImagePart.END);
        steps.partEnded(ImageCache.NONE, null);
        steps.imageDone();

        assertThat(lines)
                .containsExactly(
                        "step=1 task=t start-image start",
                        "step=2 task=t image-base start",
                        "step=2 task=t image-base end result=ok",
                        "step=3 task=t image-packages start",
                        "step=3 task=t image-packages end result=ok cache=all",
                        "step=4 task=t image-agent start",
                        "step=4 task=t image-agent end result=ok cache=some",
                        "step=5 task=t image-project start",
                        "step=5 task=t image-project end result=ok cache=none",
                        "step=6 task=t image-end start",
                        "step=6 task=t image-end end result=ok cache=none",
                        "step=1 task=t start-image end result=ok");
    }

    @Test
    void aPartOfTheImageThatFailsOrIsCalledOffSaysSoAndNothingOfWhy() {
        logged();
        steps.partBegan(ImagePart.OTHER);
        steps.partEnded(ImageCache.NONE, new IllegalStateException("marker"));
        steps.partBegan(ImagePart.OTHER);
        steps.partEnded(
                ImageCache.NONE, new IllegalStateException("marker", new InterruptedException()));

        assertThat(lines)
                .containsExactly(
                        "step=1 task=t image-other start",
                        "step=1 task=t image-other end result=failed cache=none",
                        "step=2 task=t image-other start",
                        "step=2 task=t image-other end result=canceled cache=none");
    }

    @Test
    void anImageBuiltForNoStartWritesNoneOfItsParts() {
        steps.imageStarted();
        steps.partBegan(ImagePart.BASE);
        steps.partEnded(ImageCache.ALL, null);
        steps.imageDone();

        assertThat(lines).isEmpty();
    }

    @Test
    void whatAStartDoesInTheImagesStepBeforeTheBuildIsAPartOfItsOwn() {
        logged();
        steps.started(StartStep.Step.IMAGE);
        steps.imageStarted();
        steps.partBegan(ImagePart.BASE);
        steps.partEnded(ImageCache.ALL, null);
        steps.imageDone();

        assertThat(lines)
                .containsExactly(
                        "step=1 task=t start-image start",
                        "step=2 task=t image-prepare start",
                        "step=2 task=t image-prepare end result=ok",
                        "step=3 task=t image-base start",
                        "step=3 task=t image-base end result=ok cache=all",
                        "step=1 task=t start-image end result=ok");
    }

    @Test
    void aFailureOfAStepThatNeverBeganLeavesTheOneBeforeItWell() {
        logged();
        steps.started(StartStep.Step.IMAGE);
        steps.failed(StartStep.Step.CONVERSATION, "marker");

        assertThat(lines)
                .containsExactly(
                        "step=1 task=t start-image start",
                        "step=2 task=t image-prepare start",
                        "step=2 task=t image-prepare end result=ok",
                        "step=1 task=t start-image end result=ok");
    }

    @Test
    void aStartInNoConversationHasNoStepForIt() {
        logged();
        steps.started(StartStep.Step.CREDENTIALS);
        steps.noConversation("standalone");
        assertThat(lines)
                .as("the step before ends where the start went on")
                .containsExactly(
                        "step=1 task=t start-credentials start",
                        "step=1 task=t start-credentials end result=ok");
        steps.started(StartStep.Step.IMAGE);

        assertThat(lines).contains("step=2 task=t start-image start");
    }

    @Test
    void aCanceledWaitEndsItsStepAsCanceledAndTheNextFailureIsOne() {
        logged();
        steps.started(StartStep.Step.IMAGE);
        steps.canceledBy(new IllegalStateException("wrapped", new InterruptedException()));
        steps.dependencyFailed("marker");
        steps.started(StartStep.Step.CONTAINER);
        steps.canceledBy(new IllegalStateException("its own"));
        steps.finish(70);

        assertThat(lines)
                .containsExactly(
                        "step=1 task=t start-image start",
                        "step=2 task=t image-prepare start",
                        "step=2 task=t image-prepare end result=canceled",
                        "step=1 task=t start-image end result=canceled",
                        "step=3 task=t start-container start",
                        "step=3 task=t start-container end result=failed");
    }

    @Test
    void aFailureOnAnInterruptedThreadIsACancel() {
        logged();
        steps.started(StartStep.Step.IMAGE);
        Thread.currentThread().interrupt();
        steps.finish(70);

        assertThat(lines).last().isEqualTo("step=1 task=t start-image end result=canceled");
    }

    @Test
    void whatIsStillOpenEndsAsFailedAndNothingIsWrittenAfter() {
        logged();
        steps.started(StartStep.Step.IMAGE);
        steps.unlogged();
        steps.finish(0);
        steps.started(StartStep.Step.CONTAINER);

        assertThat(lines)
                .containsExactly(
                        "step=1 task=t start-image start",
                        "step=2 task=t image-prepare start",
                        "step=2 task=t image-prepare end result=failed",
                        "step=1 task=t start-image end result=failed");
    }

    @Test
    void aTaskBroughtBackWritesNone() {
        steps.started(StartStep.Step.HELPERS);
        steps.canceled();
        steps.logEnded();
        steps.done(StartStep.Step.HELPERS);

        assertThat(lines).isEmpty();
    }

    @Test
    void nothingAStepSaysOfItselfReachesALine() {
        logged();
        steps.checkout(StartStep.State.STARTED, "marker-directory", "");
        steps.checkout(StartStep.State.DONE, "marker-directory", "");
        steps.checkout(StartStep.State.STARTED, "marker-other", "");
        steps.checkout(StartStep.State.FAILED, "marker-other", "marker-cause");
        steps.conversation("marker-scheme");
        steps.waiting(StartStep.Step.CONVERSATION, "marker-host");
        steps.refusal("marker-refusal");
        steps.finish(70);

        assertThat(lines)
                .containsExactly(
                        "step=1 task=t start-checkout start",
                        "step=1 task=t start-checkout end result=ok",
                        "step=2 task=t start-checkout start",
                        "step=2 task=t start-checkout end result=failed",
                        "step=3 task=t start-conversation start",
                        "step=3 task=t start-conversation end result=failed");
    }
}
