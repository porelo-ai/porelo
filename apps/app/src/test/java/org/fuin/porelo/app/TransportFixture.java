package org.fuin.porelo.app;

/** The common members a transport stand-in's describe carries: every function of the contract. */
public final class TransportFixture {

    /** A describe's common members, to be followed by the transport's own members. */
    public static final String SERVICES =
            "\"adapter\":\"example\",\"services\":[{\"name\":\"transport\",\"contract\":\"Transport\","
                    + "\"version\":\"1.0\",\"functions\":[\"send\",\"poll\",\"receipt\",\"read\",\"setup\",\"enroll\",\"retire\",\"close\",\"join\",\"part\",\"members\",\"clear\",\"settings\",\"admit\",\"dismiss\"],\"credentialKinds\":[\"token\"]}],";

    /** The same, for a stand-in program of shell, which names itself after its own directory. */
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
    public static String standIn(final java.nio.file.Path adapter) {
        final String name = String.valueOf(adapter.getParent().getFileName());
        return "#!/bin/sh\ncase \" $* \" in *\" describe \"*) cat <<'EOF'\n{"
                + SERVICES.replace("\"adapter\":\"example\"", "\"adapter\":\"" + name + "\"")
                + "\"scheme\":\""
                + name
                + "\"}\nEOF\nexit 0;; esac\n";
    }

    /**
     * Makes a stand-in adapter that only describes itself.
     *
     * @param root The adapters directory.
     * @param name The adapter's name.
     * @return The adapter's file.
     */
    public static java.nio.file.Path standInFile(final java.nio.file.Path root, final String name)
            throws java.io.IOException {
        final java.nio.file.Path file = org.fuin.porelo.testing.Adapters.file(root, name);
        java.nio.file.Files.writeString(file, standIn(file));
        return java.nio.file.Files.setPosixFilePermissions(
                file, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
    }

    /**
     * The common members for a stand-in runner that answers a transport's describe: named for the
     * program the command runs, as a real transport names itself after its file.
     */
    public static String named(final org.fuin.porelo.core.process.Command command) {
        for (final String argument : command.arguments()) {
            final java.nio.file.Path path = java.nio.file.Path.of(argument);
            if (path.getParent() != null && path.getFileName().toString().equals("adapter")) {
                return SERVICES.replace(
                        "\"adapter\":\"example\"",
                        "\"adapter\":\"" + path.getParent().getFileName() + "\"");
            }
        }
        return SERVICES;
    }

    private TransportFixture() {}
}
