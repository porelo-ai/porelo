package org.fuin.porelo.app.task;

import java.util.function.Supplier;
import org.fuin.porelo.app.account.VaultReading;
import org.fuin.porelo.app.vault.AgentSignInRuns;
import org.jspecify.annotations.Nullable;

/** The model credential gate, before a start may change the machine. */
final class StartCredentials {
    /** What the vault can say about the credential this start needs. */
    enum State {
        PRESENT,
        MISSING,

        /** It is there, has passed its end, and nothing here can renew it. */
        ENDED,

        VAULT_LOCKED
    }

    /** A refused start, with the agent and any sign-in still running. */
    record Refusal(String agent, State state, @Nullable String running) {}

    private StartCredentials() {}

    /** Checks the selected model credential, optionally awaiting this agent's sign-in. */
    static @Nullable Refusal check(
            String agent,
            Supplier<State> credential,
            @Nullable AgentSignInRuns signIns,
            boolean waitForSignIn) {
        State state = credential.get();
        if (state == State.PRESENT) {
            return null;
        }
        if (signInHelps(state) && waitForSignIn && signIns != null) {
            if (signIns.running(agent).isPresent()) {
                signIns.await(agent);
            }
            VaultReading.again();
            state = credential.get();
        }
        return state == State.PRESENT
                ? null
                : new Refusal(
                        agent,
                        state,
                        signInHelps(state) && signIns != null
                                ? signIns.running(agent).orElse(null)
                                : null);
    }

    private static boolean signInHelps(State state) {
        return state == State.MISSING || state == State.ENDED;
    }
}
