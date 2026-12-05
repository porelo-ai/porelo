package org.fuin.porelo.core.credential;

/** Two different ids would answer the same need with equal specificity. */
public final class CredentialsCollide extends CredentialRefusal {
    private static final long serialVersionUID = 1L;

    /** Names both records without reading either secret. */
    public CredentialsCollide(String id, String existing) {
        super("COLLIDES", "CredentialsCollide(" + id + ", " + existing + ")", existing, null);
    }

    /**
     * Names the need and both records, without reading either secret.
     *
     * @param need What was needed.
     * @param first One credential's id.
     * @param second The other's id.
     */
    public CredentialsCollide(final CredentialNeed need, final String first, final String second) {
        super(
                "COLLIDES",
                "credentials '"
                        + first
                        + "' and '"
                        + second
                        + "' answer "
                        + need.words()
                        + " equally; narrow one of them",
                second,
                null);
    }
}
