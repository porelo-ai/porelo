package org.fuin.porelo.app.identity;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import org.fuin.porelo.app.account.StandardInput;
import org.fuin.porelo.core.process.TerminalDevice;
import org.fuin.porelo.wire.HostSystem;
import org.jspecify.annotations.Nullable;

/**
 * The terminal of a Linux or macOS process: its standard input, where the password is typed, and
 * its error output, where the person is asked, so that standard output stays the answer's alone.
 *
 * @param ends What the two descriptors are.
 * @param judging Whether they are looked at before anything runs; a test's are files.
 */
record UnixTerminal(Ends ends, boolean judging) implements KeePassXcTerminal {

    /** This process's descriptors, as the system names them. */
    interface Ends {

        /** Returns the file another process opens to use the descriptor. */
        Path opened(int descriptor) throws IOException;

        /**
         * Returns the terminal's device, or {@code null} when the descriptor is no terminal.
         *
         * @throws IOException If the system does not say, with why.
         */
        @Nullable Path device(int descriptor) throws IOException;
    }

    /** Two links as Linux keeps them in {@code /proc}, where another process finds them too. */
    record Proc(Path input, Path errors) implements Ends {

        static Proc self() {
            final String self = "/proc/" + ProcessHandle.current().pid() + "/fd/";
            return new Proc(Path.of(self + INPUT), Path.of(self + ERRORS));
        }

        @Override
        public Path opened(final int descriptor) {
            return descriptor == INPUT ? input : errors;
        }

        @Override
        public @Nullable Path device(final int descriptor) throws IOException {
            final Path link = opened(descriptor);
            final Path device;
            try {
                device = Files.readSymbolicLink(link);
            } catch (IOException | UnsupportedOperationException ex) {
                throw new IOException(
                        "cannot read "
                                + link
                                + " to see what "
                                + name(descriptor)
                                + " is, as under a /proc mounted with hidepid",
                        ex);
            }
            return StandardInput.isTerminal(link) ? device : null;
        }
    }

    /** This process's own where there is no {@code /proc}: the system names each one's device. */
    record Devices() implements Ends {

        @Override
        public Path opened(final int descriptor) throws IOException {
            final Path device = device(descriptor);
            if (device == null) {
                throw new IOException(name(descriptor) + " is not a terminal");
            }
            return device;
        }

        @Override
        public @Nullable Path device(final int descriptor) {
            return TerminalDevice.of(descriptor);
        }
    }

    static final int INPUT = 0;

    static final int ERRORS = 2;

    /** The one name every process has for its own terminal, which belongs to root. */
    private static final Path OWN = Path.of("/dev/tty");

    /** The real one of a system with a shell. */
    static UnixTerminal of(final HostSystem system) {
        return new UnixTerminal(system == HostSystem.MACOS ? new Devices() : Proc.self(), true);
    }

    @Override
    public void usable() throws IdentityChange.Refused {
        if (judging) {
            judged(INPUT);
            judged(ERRORS);
        }
    }

    private void judged(final int descriptor) throws IdentityChange.Refused {
        final String which = name(descriptor);
        final Path device;
        try {
            device = ends.device(descriptor);
        } catch (IOException ex) {
            throw KeePassXcTerminal.none(String.valueOf(ex.getMessage()));
        }
        if (device == null) {
            throw KeePassXcTerminal.none(which + " is not a terminal");
        }
        if (!device.equals(OWN)) {
            try {
                owned(Files.getOwner(device).getName(), System.getProperty("user.name"), which);
            } catch (IOException ex) {
                throw KeePassXcTerminal.none(which + " is a terminal that cannot be read");
            }
        }
        if (!Files.isReadable(device) || !Files.isWritable(device)) {
            throw KeePassXcTerminal.none(which + " is a terminal this account cannot open");
        }
    }

    /**
     * Refuses a terminal of another account, where {@code su} or {@code sudo -u} leaves it.
     *
     * @param owner Whose it is.
     * @param me Who this is.
     * @param which What it is to this process.
     * @throws IdentityChange.Refused 64 {@code terminal-not-yours}.
     */
    static void owned(final String owner, final String me, final String which)
            throws IdentityChange.Refused {
        if (!owner.equals(me)) {
            throw new IdentityChange.Refused(
                    64,
                    "terminal-not-yours",
                    which
                            + " is a terminal of "
                            + AnswerText.printable(owner)
                            + ", and this runs as "
                            + AnswerText.printable(me)
                            + ": keepassxc-cli could not ask there; log in as "
                            + AnswerText.printable(me)
                            + " rather than through su or sudo");
        }
    }

    @Override
    public void say(final String words) {
        try {
            Files.writeString(
                    ends.opened(ERRORS),
                    words,
                    StandardCharsets.UTF_8,
                    StandardOpenOption.WRITE,
                    StandardOpenOption.APPEND);
        } catch (IOException ex) {
            // The answer's words say the same.
        }
    }

    private static String name(final int descriptor) {
        return descriptor == INPUT ? "standard input" : "standard error";
    }
}
