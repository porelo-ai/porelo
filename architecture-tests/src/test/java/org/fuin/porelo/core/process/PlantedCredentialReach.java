package org.fuin.porelo.core.process;

import org.fuin.porelo.core.credential.Credential;

/** A process class that takes a credential record: CoreLayersTest must refuse it. */
public final class PlantedCredentialReach {

    private PlantedCredentialReach() {}

    /**
     * Names the credential record.
     *
     * @return The record's class.
     */
    public static Class<?> credential() {
        return Credential.class;
    }
}
