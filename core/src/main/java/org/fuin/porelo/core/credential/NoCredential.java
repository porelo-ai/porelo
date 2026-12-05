package org.fuin.porelo.core.credential;

/** No credential answers a need: the refusal names the need and reads no secret. */
public final class NoCredential extends CredentialRefusal {
    private static final long serialVersionUID = 1L;

    /**
     * Names the need that nothing answers.
     *
     * @param need What was needed.
     */
    public NoCredential(final CredentialNeed need) {
        super("NO_CREDENTIAL", "no credential answers " + need.words());
    }
}
