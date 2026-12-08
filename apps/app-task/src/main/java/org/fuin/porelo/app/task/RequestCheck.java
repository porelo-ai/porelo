package org.fuin.porelo.app.task;

import java.util.Optional;

/** Refuses a request whose options cannot go together, or a machine not set up for tasks. */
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
        final String readingRefused = request.allRepositoriesRefusal();
        if (readingRefused != null) {
            return wrongUse(readingRefused);
        }
        final String readOnlyRefused = request.readOnlyRefusal();
        if (readOnlyRefused != null) {
            return wrongUse(readOnlyRefused);
        }
        final String resultRefused = request.resultRefusal();
        if (resultRefused != null) {
            return wrongUse(resultRefused);
        }
        final String givenRefused = request.givenRefusal();
        if (givenRefused != null) {
            return wrongUse(givenRefused);
        }
        if (request.screenGiven() && !request.given().isEmpty()) {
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
        }
        return new StepOutcome.GoOn<>(input);
    }

    private static StepOutcome<Requested> wrongUse(final String detail) {
        return new StepOutcome.Refused<>(
                new StartResult.Refused(StartRefusal.WRONG_USE, java.util.List.of(detail), false));
    }
}
