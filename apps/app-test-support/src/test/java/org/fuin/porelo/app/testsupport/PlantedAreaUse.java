package org.fuin.porelo.app.testsupport;

import org.fuin.porelo.app.model.CredentialDeclarations;

/** A helper that uses the model area, which its module does not declare, as none may. */
final class PlantedAreaUse {

    private PlantedAreaUse() {}

    static Class<?> used() {
        return CredentialDeclarations.class;
    }
}
