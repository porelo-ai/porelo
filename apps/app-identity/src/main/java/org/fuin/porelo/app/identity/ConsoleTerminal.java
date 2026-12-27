package org.fuin.porelo.app.identity;

import java.io.PrintStream;
import org.fuin.porelo.core.process.WindowsConsole;

/** The console of a Windows process, which has no other owner to look at. */
record ConsoleTerminal() implements KeePassXcTerminal {

    @Override
    public void usable() throws IdentityChange.Refused {
        if (!WindowsConsole.is(0)) {
            throw KeePassXcTerminal.none("standard input is not a console");
        }
        if (!WindowsConsole.is(2)) {
            throw KeePassXcTerminal.none("standard error is not a console");
        }
    }

    @Override
    public void say(final String words) {
        final PrintStream errors = System.err;
        errors.print(words);
        errors.flush();
    }
}
