package org.fuin.porelo.app.task;

import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.app.model.MadeCheckouts;
import org.fuin.porelo.app.model.StartStep;
import org.fuin.porelo.app.model.StartSteps;
import org.fuin.porelo.app.model.TaskBase;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.gate.SubtreeCheckout;
import org.jspecify.annotations.Nullable;

/**
 * Makes the checkout a start names its repositories for, and has the start go on in it as in one
 * that was there before.
 *
 * <p>What it made is taken back when the start ends before its task is made.
 */
final class CheckoutMaking implements LaunchStep<ProjectRead, ProjectRead> {

    /** What the step takes from the launch. */
    interface Ports {

        /** Settles where the checkout goes. */
        Path place(Project project, NewCheckout asked);

        /** Checks the chosen repositories. */
        List<SourceChecks.Check> checks(
                Project project, String checkout, List<ChosenSource> sources);

        /** Keeps what the checks said, for what reads it after a refusal. */
        void checked(List<SourceChecks.Check> checks);

        /** Keeps why the checkout cannot be made, for what reads it after a refusal. */
        void refused(NewCheckouts.Refused refused);

        /** Makes it. */
        MadeCheckouts.Made make(
                Project project,
                Path place,
                List<SourceChecks.Check> checks,
                SubtreeCheckout.Progress progress);

        /** Keeps what was made, and has it taken back unless the task is made. */
        void made(MadeCheckouts.Made made);

        /** Reads the project again, now with the checkout in it. */
        Project again(Path projectFile);
    }

    private final Ports ports;

    private final StartSteps steps;

    CheckoutMaking(final Ports ports, final StartSteps steps) {
        this.ports = ports;
        this.steps = steps;
    }

    /** {@inheritDoc} */
    @Override
    public StepOutcome<ProjectRead> run(final ProjectRead input, final StartNotices notices) {
        final LaunchRequest request = input.request();
        final NewCheckout asked = request.checkout();
        if (asked == null) {
            return new StepOutcome.GoOn<>(input);
        }
        final Path place;
        List<SourceChecks.Check> checks = List.of();
        final MadeCheckouts.Made made;
        try {
            place = ports.place(input.project(), asked);
            checks = ports.checks(input.project(), asked.name(), request.sources());
            if (!SourceChecks.ready(checks)) {
                ports.checked(checks);
                return refused(StartRefusal.SOURCES_REFUSED, SourceLines.refused(checks));
            }
            if (request.dryRun()) {
                SourceLines.ready(checks).forEach(line -> LaunchStep.say(notices, line));
                return refused(
                        StartRefusal.WRONG_USE,
                        "--dry-run makes no checkout, so there is no more to show");
            }
            LaunchStep.say(notices, "checkout       " + place);
            final Adding adding = new Adding(steps::checkout);
            try {
                made = ports.make(input.project(), place, checks, adding);
            } catch (final RuntimeException ex) {
                steps.canceledBy(ex);
                adding.failed(String.valueOf(ex.getMessage()));
                throw ex;
            }
        } catch (final NewCheckouts.Refused ex) {
            ports.refused(ex);
            return refused(StartRefusal.CHECKOUT_REFUSED, ex.detail());
        } catch (final SubtreeCheckout.NotAdded ex) {
            final List<SourceChecks.Check> failed = failed(checks, check(ex));
            ports.checked(failed);
            return refused(StartRefusal.SOURCES_REFUSED, SourceLines.refused(failed));
        }
        ports.made(made);
        return new StepOutcome.GoOn<>(
                new ProjectRead(
                        request.toBuilder()
                                .repository(made.repository())
                                .base(
                                        new TaskBase(
                                                SubtreeCheckout.BRANCH,
                                                "CHECKOUT",
                                                Path.of(made.path())))
                                .build(),
                        ports.again(input.projectFile()),
                        input.projectFile(),
                        input.verifiedAt()));
    }

    /** The source being added, so that a failure is said of it. */
    private static final class Adding implements SubtreeCheckout.Progress {

        private final Told told;

        private @Nullable String now;

        Adding(final Told told) {
            this.told = told;
        }

        @Override
        public void started(final String directory) {
            now = directory;
            told.step(StartStep.State.STARTED, directory, "");
        }

        @Override
        public void done(final String directory) {
            now = null;
            told.step(StartStep.State.DONE, directory, "");
        }

        void failed(final String cause) {
            final String directory = now;
            if (directory != null) {
                told.step(StartStep.State.FAILED, directory, cause);
            }
        }
    }

    /** Where a source's progress goes. */
    private interface Told {

        void step(StartStep.State state, String directory, String cause);
    }

    /** Every source's check, the one that could not be added with its refusal. */
    private static List<SourceChecks.Check> failed(
            final List<SourceChecks.Check> checks, final SourceChecks.Check refused) {
        return checks.stream()
                .map(check -> check.directory().equals(refused.directory()) ? refused : check)
                .toList();
    }

    private static SourceChecks.Check check(final SubtreeCheckout.NotAdded ex) {
        return new SourceChecks.Check(
                ex.directory(),
                null,
                null,
                ex.reason() == SubtreeCheckout.Reason.SUBMODULE
                        ? SourceChecks.Outcome.SUBMODULE
                        : SourceChecks.Outcome.UNREADABLE,
                null,
                String.valueOf(ex.getMessage()),
                null,
                null,
                "",
                "");
    }

    private static StepOutcome<ProjectRead> refused(
            final StartRefusal reason, final String... detail) {
        return new StepOutcome.Refused<>(new StartResult.Refused(reason, List.of(detail), true));
    }
}
