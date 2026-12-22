package org.fuin.porelo.daemon;

/** The common members a transport stand-in's describe carries: every function of the contract. */
final class TransportFixture {

    /** A describe's common members, to be followed by the transport's own members. */
    static final String SERVICES =
            "\"adapter\":\"example\",\"services\":[{\"name\":\"transport\",\"contract\":\"Transport\","
                    + "\"version\":\"1.0\",\"functions\":[\"send\",\"poll\",\"receipt\",\"read\",\"setup\",\"enroll\",\"retire\",\"close\",\"join\",\"part\",\"members\",\"clear\",\"settings\",\"admit\",\"dismiss\"],\"credentialKinds\":[\"token\"]}],";

    /** The same, for a stand-in program of shell, which names itself after its own file. */
    static final String SCRIPT_SERVICES =
            SERVICES.replace(
                    "\"adapter\":\"example\"",
                    "\"adapter\":\"'\"$(basename \"$(dirname \"$0\")\")\"'\"");

    /**
     * The start of a stand-in adapter's script: it describes itself, as the finder asks, under the
     * name of its directory, and goes on with whatever follows for any other call.
     *
     * @param adapter The stand-in's file, in the directory its name is.
     * @return The first lines of the script.
     */
    static String standIn(final java.nio.file.Path adapter) {
        final String name = String.valueOf(adapter.getParent().getFileName());
        return "#!/bin/sh\ncase \" $* \" in *\" describe \"*) cat <<'EOF'\n{"
                + SERVICES.replace("\"adapter\":\"example\"", "\"adapter\":\"" + name + "\"")
                + "\"scheme\":\""
                + name
                + "\"}\nEOF\nexit 0;; esac\n";
    }

    private TransportFixture() {}
}
