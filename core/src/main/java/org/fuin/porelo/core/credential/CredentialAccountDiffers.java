package org.fuin.porelo.core.credential;

/** The credential belongs to another account than the person named. */
public final class CredentialAccountDiffers extends CredentialRefusal {
    private static final long serialVersionUID = 1L;

    /** Names the record and both public logins. */
    public CredentialAccountDiffers(String id, String named, String found) {
        super(
                "ACCOUNT_DIFFERS",
                "CredentialAccountDiffers(" + id + ", " + named + ", " + found + ")",
                null,
                found);
    }
}
