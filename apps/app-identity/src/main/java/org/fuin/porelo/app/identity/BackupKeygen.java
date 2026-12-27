package org.fuin.porelo.app.identity;

import java.io.IOException;
import java.nio.file.Path;
import java.util.function.BooleanSupplier;
import org.fuin.porelo.core.process.WindowsSsh;
import org.fuin.porelo.wire.HostSystem;
import org.fuin.porelo.wire.ProgramWriters;
import org.jspecify.annotations.Nullable;

/**
 * The {@code ssh-keygen} that asks a backup key's passphrase: on a Mac and on Windows the one the
 * system brings, which is not started where another account could change it.
 *
 * @param program Its name or whole path.
 * @param writers Judges it before it is started.
 * @param terminal Whether a terminal is there to ask the passphrase on.
 */
record BackupKeygen(String program, Writers writers, BooleanSupplier terminal) {

    /** The program's name. */
    static final String NAME = "ssh-keygen";

    /** Judges who may change a program. */
    @FunctionalInterface
    interface Writers {
        /** Returns why the program may not be started, or {@code null} when it may. */
        @Nullable String refusal(Path program);
    }

    /** Names one of Windows' own programs. */
    @FunctionalInterface
    interface Windows {
        String program(String name) throws IOException;
    }

    /** The one of this machine. */
    static BackupKeygen here() {
        return of(HostSystem.current(), WindowsSsh::ofSystem);
    }

    /** The one of a system. */
    static BackupKeygen of(final HostSystem system, final Windows windows) {
        return switch (system) {
            case LINUX -> at(NAME, each -> null);
            case MACOS -> at("/usr/bin/ssh-keygen", ProgramWriters::refusal);
            case WINDOWS -> {
                try {
                    yield at(windows.program(NAME), ProgramWriters::refusal);
                } catch (IOException ex) {
                    yield at("ssh-keygen.exe", each -> String.valueOf(ex.getMessage()));
                }
            }
        };
    }

    private static BackupKeygen at(final String program, final Writers writers) {
        return new BackupKeygen(program, writers, BackupKeygen::onTerminal);
    }

    /** Since Java 22 a console may be handed out where there is no terminal, so both are asked. */
    private static boolean onTerminal() {
        final java.io.Console console = System.console();
        return console != null && console.isTerminal();
    }

    /**
     * Refuses a program another account could change, before a passphrase is typed into it.
     *
     * @return The program.
     * @throws IdentityChange.Refused 65 naming who may change it.
     */
    String judged() throws IdentityChange.Refused {
        final String refused = writers.refusal(Path.of(program));
        if (refused != null) {
            throw new IdentityChange.Refused(
                    65,
                    null,
                    NAME
                            + " would ask the backup key's passphrase, and is not started: "
                            + refused);
        }
        return program;
    }
}
