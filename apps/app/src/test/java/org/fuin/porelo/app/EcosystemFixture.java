package org.fuin.porelo.app;

/** A build tool stand-in's describe, in the shape every adapter answers. */
public final class EcosystemFixture {

    /**
     * Describes an adapter serving the build-tool contract with every function.
     *
     * @param name The adapter's name, which is the ecosystem it serves.
     * @return The describe as JSON, without a single quote.
     */
    public static String describe(final String name) {
        return "{\"adapter\":\""
                + name
                + "\",\"services\":[{\"name\":\"build-tool\",\"contract\":\"Ecosystem\","
                + "\"version\":\"5.0\",\"functions\":[\"detect\",\"configure\",\"resolve\"],"
                + "\"credentialKinds\":[\"basic\",\"header\"]}]}";
    }

    private EcosystemFixture() {}
}
