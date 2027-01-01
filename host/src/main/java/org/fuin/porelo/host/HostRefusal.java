package org.fuin.porelo.host;

/** A refusal with a sysexits status and a diagnostic safe to print. */
final class HostRefusal extends RuntimeException {
    private final int exitCode;
    private final int programExitCode;

    HostRefusal(int exitCode, String message) {
        this(exitCode, 0, message);
    }

    /** A refusal a program's own exit code led to, where a caller must tell the codes apart. */
    HostRefusal(int exitCode, int programExitCode, String message) {
        super(message);
        this.exitCode = exitCode;
        this.programExitCode = programExitCode;
    }

    /** The exit code of the program that failed, or 0 where the refusal is the host's own. */
    int programExitCode() {
        return programExitCode;
    }

    int exitCode() {
        return exitCode;
    }
}
