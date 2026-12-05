package org.fuin.porelo.core.credential;

/** Credentials of two kinds answer a need that names no kind: the refusal names both kinds. */
public final class CredentialKindUnsaid extends CredentialRefusal {
    private static final long serialVersionUID = 1L;

    /**
     * Names the need and both kinds.
     *
     * @param need What was needed.
     * @param first One credential.
     * @param second Another, of another kind.
     */
    public CredentialKindUnsaid(
            final CredentialNeed need, final Credential first, final Credential second) {
        super(
                "KIND_UNSAID",
                "credentials of two kinds answer "
                        + need.words()
                        + ": '"
                        + first.id()
                        + "' is a "
                        + first.kind()
                        + " and '"
                        + second.id()
                        + "' is a "
                        + second.kind()
                        + "; name the kind",
                second.id(),
                null);
    }
}
