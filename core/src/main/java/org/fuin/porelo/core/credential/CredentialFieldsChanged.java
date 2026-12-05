package org.fuin.porelo.core.credential;

/** Refuses to release a secret whose readable record no longer matches its binding. */
public final class CredentialFieldsChanged extends CredentialRefusal {
    private static final long serialVersionUID = 1L;

    /** Names only the credential that needs to be stored again. */
    public CredentialFieldsChanged(String id) {
        super(
                "FIELDS_CHANGED",
                "CredentialFieldsChanged(" + id + "): its fields differ from the stored secret");
    }
}
