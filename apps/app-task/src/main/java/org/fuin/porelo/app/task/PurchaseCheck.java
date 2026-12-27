package org.fuin.porelo.app.task;

import java.util.LinkedHashSet;
import java.util.Set;
import org.fuin.porelo.agent.api.InstalledAgent;
import org.jspecify.annotations.Nullable;

/**
 * Tries once to buy each credential that has to be bought, before anything exists. What it asks of
 * the authorization server and what it raises for a person to grant are not undone: they make
 * nothing of the task, and it adds no undo action.
 */
final class PurchaseCheck implements LaunchStep<PurchasesAsked, NotRefused> {

    /** What the step takes from the launch and from the machine. */
    interface Ports {

        /**
         * Returns the name of the credential an agent runs on.
         *
         * @param agent The agent.
         * @return The name, or {@code null} when it has none recorded.
         */
        @Nullable String credentialName(InstalledAgent agent);

        /**
         * Tries to buy a token with a credential of the kind the broker buys with.
         *
         * @param name The credential's name.
         * @return Why it could not be bought, or {@code null} when it could or is not of that kind.
         */
        @Nullable String purchaseRefused(String name);

        /**
         * Says whether a credential is one a person has still to grant.
         *
         * @param name The credential's name.
         * @return {@code true} when it is.
         */
        boolean ungranted(String name);

        /**
         * Asks a person to grant a credential.
         *
         * @param name The credential's name.
         * @param container The container the start would make.
         * @param projectName The project's name.
         */
        void askForGrant(String name, String container, String projectName);
    }

    private final AgentSelection agentSelection;

    private final Ports ports;

    /**
     * Creates the step.
     *
     * @param agentSelection The launch's agent choice.
     * @param ports What it takes from the launch and from the machine.
     */
    PurchaseCheck(final AgentSelection agentSelection, final Ports ports) {
        this.agentSelection = agentSelection;
        this.ports = ports;
    }

    /** {@inheritDoc} */
    @Override
    public StepOutcome<NotRefused> run(final PurchasesAsked input, final StartNotices notices) {
        final RepositorySettled settled = input.open().settled();
        // A credential that has to be bought is tried once before anything exists: an
        // authorization server that refuses or cannot be reached makes it as missing as a key
        // the vault lacks.
        // Only what the task is given: none is bought for one without the project's services.
        final Set<String> held = new LinkedHashSet<>();
        input.extras()
                .extras()
                .forEach(
                        (name, destination) -> {
                            if (destination.takesKey() && destination.loan() == null) {
                                held.add(name);
                            }
                        });
        final InstalledAgent agentHere = agentSelection.select(input.open().agents());
        if (agentHere != null) {
            final String recorded = ports.credentialName(agentHere);
            if (recorded != null) {
                held.add(recorded);
            }
        }
        for (final String name : held) {
            final String refused = ports.purchaseRefused(name);
            if (refused == null) {
                continue;
            }
            if (ports.ungranted(name)) {
                // Asked of a person too, not only said here: somebody else may be the one who
                // can grant it.
                ports.askForGrant(name, input.container(), settled.project().name());
            }
            if (StartCredentialRefusals.refusesWithoutCredential(settled.request().mode())) {
                return new StepOutcome.Refused<>(
                        new StartResult.Refused(
                                StartRefusal.CREDENTIAL_REFUSED,
                                java.util.List.of(
                                        "credential '" + name + "': " + refused,
                                        "nothing was created; a task that cannot buy its token would fail on its first"
                                                + " request"),
                                false));
            }
            TaskLaunch.warn(
                    notices,
                    StartLines.PREFIX
                            + "credential '"
                            + name
                            + "': "
                            + refused
                            + " - the task starts, and requests that"
                            + " need it will fail until the authorization server sells a token");
        }
        return new StepOutcome.GoOn<>(new NotRefused());
    }
}
