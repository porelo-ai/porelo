package org.fuin.porelo.core.hardening;

import java.io.IOException;

/**
 * Linux's {@code O_NOFOLLOW}, which refuses a symbolic link as the last component of an opened
 * path. The AArch64 ABI assigns it another bit than x86-64, where that bit means something else, so
 * a value written for one architecture follows the link on the other in silence.
 */
public final class NoFollowFlag {

    private NoFollowFlag() {}

    /**
     * The flag of the machine this runs on.
     *
     * @return The bit to add to an {@code open} call's flags.
     * @throws IOException When the flag of this architecture is not known.
     */
    public static int here() throws IOException {
        return of(System.getProperty("os.arch"));
    }

    static int of(String architecture) throws IOException {
        return switch (architecture) {
            case "amd64", "x86_64" -> 0x20000;
            case "aarch64" -> 0x8000;
            default -> throw new IOException("No no-follow flag known for " + architecture);
        };
    }
}
