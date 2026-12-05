package org.fuin.porelo.core.credential;

import org.jspecify.annotations.Nullable;

/** A named refusal that never carries any part of a credential's secret. */
public class CredentialRefusal extends CredentialException {
    private static final long serialVersionUID = 1L;
    private final String outcome;
    private final @Nullable String collidesWith;
    private final @Nullable String identity;

    /** Constructs a refusal with its wire outcome. */
    public CredentialRefusal(String outcome, String detail) {
        this(outcome, detail, null, null);
    }

    /** Constructs a refusal with the other id or the instance's account answer. */
    public CredentialRefusal(
            String outcome,
            String detail,
            @Nullable String collidesWith,
            @Nullable String identity) {
        super(detail);
        this.outcome = outcome;
        this.collidesWith = collidesWith;
        this.identity = identity;
    }

    /** Returns the outcome. */
    public String outcome() {
        return outcome;
    }

    /** Returns the colliding record's id. */
    public @Nullable String collidesWith() {
        return collidesWith;
    }

    /** Returns the instance's account answer. */
    public @Nullable String identity() {
        return identity;
    }
}
