package org.fuin.porelo.wire;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import org.jspecify.annotations.Nullable;

/**
 * Who may write to a program that is started: what another account can change is not run.
 *
 * <ul>
 *   <li><strong>macOS and Windows:</strong> the program and each folder above it is looked at, no
 *       link among them. On a Mac each belongs to root, to this account or to an administrator, and
 *       only its owner may write it, but for the group {@code admin} on {@code /Applications}. On
 *       Windows only this account, the system, the administrators and Windows' installer may; in
 *       the running program's own package (MSIX) the look ends at the folder Windows names as the
 *       package's place, which holds the running program itself.
 *   <li><strong>Linux:</strong> neither the program nor its folder is writable by others. One its
 *       group may write is taken: an account is not guarded from its own group.
 * </ul>
 *
 * <p>What cannot be read is refused.
 */
public final class ProgramWriters {

    /** Where a step of the way to a program stands. */
    enum Place {
        /** The program itself, or the folder it lies in. */
        PROGRAM,
        /** A folder above that one. */
        ABOVE,
        /** The top of the drive. */
        TOP
    }

    /** Reads who may write one step on the way to a program. */
    @FunctionalInterface
    interface Access {

        /** Returns why somebody else could change it, or {@code null} when nobody could. */
        @Nullable String fault(Path step, Place place) throws IOException;
    }

    private static final String MAC_PLACE =
            "Move the program to a folder only they may write, such as one in /Applications";

    private static final String WINDOWS_PLACE =
            "Move the program to a folder only they may write, such as one in Program Files or"
                    + " %LOCALAPPDATA%; one unpacked right below C:\\ is open to every account of"
                    + " the computer";

    private ProgramWriters() {}

    /**
     * Says why a program may not be started.
     *
     * @param program The program's file.
     * @return The refusal, naming the file or folder others could change; {@code null} when the
     *     program may be started.
     */
    public static @Nullable String refusal(final Path program) {
        return refusal(program, HostSystem.current());
    }

    /** Says it by the rule of a system. */
    static @Nullable String refusal(final Path program, final HostSystem system) {
        try {
            return switch (system) {
                case LINUX -> linux(program);
                case MACOS -> refusal(program, MacAccess.here(), MAC_PLACE);
                case WINDOWS -> windows(program, WindowsCalls.brought());
            };
        } catch (IOException | RuntimeException ex) {
            return unread(program, ex);
        }
    }

    /** Judges by Windows' rule; a program in the running one's own package up to that package. */
    static @Nullable String windows(final Path program, final WindowsCalls windows)
            throws IOException {
        final Path own = ownPackage(program, windows);
        final WindowsAccess whole = WindowsAccess.of(windows);
        return refusal(program, own, own == null ? whole : whole.inPackage(), WINDOWS_PLACE);
    }

    /**
     * Returns the folder of the running program's own package when a program lies in it; {@code
     * null} when it does not or Windows names none, and then the whole rule holds.
     */
    private static @Nullable Path ownPackage(final Path program, final WindowsCalls windows) {
        try {
            final Path named = windows.runningPackage().orElse(null);
            if (named == null) {
                return null;
            }
            final Path folder = named.toRealPath();
            return program.toAbsolutePath().startsWith(folder)
                            && program.toRealPath().startsWith(folder)
                    ? folder
                    : null;
        } catch (IOException | RuntimeException ex) {
            return null;
        }
    }

    static @Nullable String refusal(final Path program, final Access access, final String advice) {
        return refusal(program, null, access, advice);
    }

    /** Looks at every step from the program up to a last one, the nearest fault first. */
    private static @Nullable String refusal(
            final Path program,
            final @Nullable Path last,
            final Access access,
            final String advice) {
        final Path whole = program.toAbsolutePath();
        if (!whole.equals(whole.normalize())) {
            return program + " is not named by its whole path";
        }
        final Path folder = whole.getParent();
        for (Path step = whole; step != null; step = step.getParent()) {
            final Place place =
                    step.getParent() == null
                            ? Place.TOP
                            : step.equals(whole) || step.equals(folder)
                                    ? Place.PROGRAM
                                    : Place.ABOVE;
            final String fault;
            try {
                final BasicFileAttributes kind =
                        Files.readAttributes(
                                step, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                // A junction of Windows reads as neither file nor folder.
                if (kind.isSymbolicLink() || kind.isOther()) {
                    return step + " is a link, and " + program + " is started by its own path only";
                }
                fault = access.fault(step, place);
            } catch (IOException | RuntimeException ex) {
                return unread(step, ex);
            }
            if (fault != null) {
                return step
                        + " can be changed by others: "
                        + fault
                        + ". Only this account, the system and the computer's administrators may. "
                        + advice;
            }
            if (step.equals(last)) {
                return null;
            }
        }
        return null;
    }

    private static String unread(final Path step, final Exception why) {
        return "who may write to " + step + " cannot be read, so it is not started: " + why;
    }

    private static @Nullable String linux(final Path program) throws IOException {
        final Path folder = program.toAbsolutePath().getParent();
        return othersMayWrite(program) || (folder != null && othersMayWrite(folder))
                ? program + " or its directory is writable by others"
                : null;
    }

    private static boolean othersMayWrite(final Path file) throws IOException {
        return Files.getPosixFilePermissions(file).contains(PosixFilePermission.OTHERS_WRITE);
    }
}
