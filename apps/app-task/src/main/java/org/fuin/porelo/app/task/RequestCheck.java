package org.fuin.porelo.app.task;

import java.util.Optional;

/**
 * Refuses a request whose options cannot go together, a machine not set up for tasks, or a start
 * while a part of the installation its task needs is being taken out.
 */
final class RequestCheck implements LaunchStep<Requested, Requested> {

    private final LaunchParts parts;

    /**
     * Creates the check.
     *
     * @param parts The ports it reads.
     */
    RequestCheck(final LaunchParts parts) {
        this.parts = parts;
    }

    /** {@inheritDoc} */
    @Override
    public StepOutcome<Requested> run(final Requested input, final StartNotices notices) {
        final LaunchRequest request = input.request();
        final Optional<String> badShort =
                org.fuin.porelo.core.project.ShortName.refusal(request.shortName());
        if (badShort.isPresent()) {
            return wrongUse("--short: " + badShort.orElseThrow());
        }
        final String landedRefused = request.landedRefusal();
        if (landedRefused != null) {
            return wrongUse(landedRefused);
        }
        final String goingOnRefused = request.goesOnInRefusal();
        if (goingOnRefused != null) {
            return wrongUse(goingOnRefused);
        }
        final String readingRefused = request.allRepositoriesRefusal();
        if (readingRefused != null) {
            return wrongUse(readingRefused);
        }
        final String readOnlyRefused = request.readOnlyRefusal();
        if (readOnlyRefused != null) {
            return wrongUse(readOnlyRefused);
        }
        final String checkoutRefused = request.checkoutRefusal();
        if (checkoutRefused != null) {
            return wrongUse(checkoutRefused);
        }
        final String resultRefused = request.resultRefusal();
        if (resultRefused != null) {
            return wrongUse(resultRefused);
        }
        final String givenRefused = request.givenRefusal();
        if (givenRefused != null) {
            return wrongUse(givenRefused);
        }
        final boolean screens = request.screenGiven() && !request.given().isEmpty();
        if (screens) {
            // The filter is asked nothing while it is being taken out: checked before it screens.
            // One not installed still leaves the given files unscreened, as the screen says.
            final Optional<StartResult.Refused> takenOut = StartFeatures.refusal(parts);
            if (takenOut.isPresent()) {
                return new StepOutcome.Refused<>(takenOut.orElseThrow());
            }
            final Optional<GivenScreen.Stopped> stopped =
                    GivenScreen.screen(parts.givenFilter().get(), request.given());
            if (stopped.isPresent()) {
                final GivenScreen.Stopped found = stopped.orElseThrow();
                return new StepOutcome.Refused<>(
                        new StartResult.Refused(
                                found.reason(),
                                java.util.List.of(found.line()),
                                true,
                                found.file()));
            }
        }
        final String sessionEndRefused = request.sessionEndRefusal();
        if (sessionEndRefused != null) {
            return wrongUse(sessionEndRefused);
        }
        // Even remembering the project would leave state for a task this machine cannot create.
        if (!request.dryRun()) {
            final Optional<String> missingInit = parts.missingInit().get();
            if (missingInit.isPresent()) {
                return new StepOutcome.Refused<>(
                        new StartResult.Refused(
                                StartRefusal.NOT_SET_UP,
                                java.util.List.of(missingInit.get()),
                                false));
            }
            // Before anything is made: a task never starts under a removal of what it needs.
            final Optional<StartResult.Refused> takenOut =
                    screens ? Optional.empty() : StartFeatures.refusal(parts);
            if (takenOut.isPresent()) {
                return new StepOutcome.Refused<>(takenOut.orElseThrow());
            }
        }
        return new StepOutcome.GoOn<>(input);
    }

    private static StepOutcome<Requested> wrongUse(final String detail) {
        return new StepOutcome.Refused<>(
                new StartResult.Refused(StartRefusal.WRONG_USE, java.util.List.of(detail), false));
    }
}
