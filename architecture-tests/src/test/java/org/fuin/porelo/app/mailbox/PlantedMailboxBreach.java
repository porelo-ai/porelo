package org.fuin.porelo.app.mailbox;

/**
 * A class of app-mailbox that uses the context of app-base, as no class of app-mailbox may; read
 * only by {@code AreaLayersTest}.
 */
public final class PlantedMailboxBreach {

    private PlantedMailboxBreach() {}

    /**
     * Names the context.
     *
     * @return The context's class.
     */
    public static Class<?> contextClass() {
        return org.fuin.porelo.app.base.PoreloContext.class;
    }
}
