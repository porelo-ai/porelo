package org.fuin.porelo.app;

/** The common members a transport stand-in's describe carries: every function of the contract. */
final class TransportFixture {

    /** A describe's common members, to be followed by the transport's own members. */
    static final String SERVICES =
            "\"adapter\":\"example\",\"services\":[{\"name\":\"transport\",\"contract\":\"Transport\","
                    + "\"version\":1,\"functions\":[\"send\",\"poll\",\"receipt\",\"read\",\"setup\",\"enroll\",\"retire\",\"join\",\"part\",\"members\",\"clear\",\"settings\",\"admit\",\"dismiss\"],\"credentialKinds\":[\"token\"]}],";

    /** The same, for a stand-in program of shell, which names itself after its own file. */
    static final String SCRIPT_SERVICES =
            SERVICES.replace(
                    "\"adapter\":\"example\"",
                    "\"adapter\":\"'\"${0##*porelo-message-transport-}\"'\"");

    /**
     * The common members for a stand-in runner that answers a transport's describe: named for the
     * program the command runs, as a real transport names itself after its file.
     */
    static String named(final org.fuin.porelo.core.process.Command command) {
        for (final String argument : command.arguments()) {
            final String file = java.nio.file.Path.of(argument).getFileName().toString();
            if (file.startsWith(TransportDirectory.PREFIX)) {
                return SERVICES.replace(
                        "\"adapter\":\"example\"",
                        "\"adapter\":\""
                                + file.substring(TransportDirectory.PREFIX.length())
                                + "\"");
            }
        }
        return SERVICES;
    }

    private TransportFixture() {}
}
