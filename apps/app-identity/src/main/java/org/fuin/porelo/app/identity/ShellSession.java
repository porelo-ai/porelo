package org.fuin.porelo.app.identity;

import java.io.IOException;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import org.fuin.porelo.app.account.AccountContext;
import org.fuin.porelo.app.account.KeePassXcPrograms;
import org.fuin.porelo.app.account.ShellSeconds;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.wire.HostSystem;

/**
 * The session of a system with a shell: the shell asks for the password, so this process never
 * holds it, and {@code keepassxc-cli} reads the key and the settings from pipes it inherits.
 *
 * @param tools The programs the shell uses.
 * @param ends The terminal it asks on.
 */
record ShellSession(Tools tools, UnixTerminal.Ends ends) implements KeePassXcSession {

    /**
     * The programs around {@code keepassxc-cli}.
     *
     * @param shell The shell.
     * @param stty Turns the echo off.
     * @param base64 Decodes the settings.
     * @param reads Reads one line within {@code $n} seconds and prints it; any other end than a
     *     whole line is no password.
     */
    record Tools(String shell, String stty, String base64, String reads) {}

    /** Linux: the distribution's tools. */
    static final Tools LINUX =
            new Tools(
                    "sh",
                    "stty",
                    "base64",
                    "timeout --foreground \"$n\""
                            + " sh -c 'IFS= read -r p || exit 1; printf %s \"$p\"'");

    /**
     * macOS, each by its full path. The limit is the shell's own, since not every macOS has a
     * {@code timeout}; that it answers a limit and an ended input alike is no matter, both are no
     * password.
     */
    static final Tools MACOS =
            new Tools(
                    "/bin/sh",
                    "/bin/stty",
                    "/usr/bin/base64",
                    "/bin/bash -c 'IFS= read -r -t \"$1\" p || exit 1; printf %s \"$p\"'"
                            + " read \"$n\"");

    /**
     * One password for the whole making, read here from the terminal with its echo off and given by
     * the shell's own {@code printf}, so that it is on no command line. The key is the pipe on
     * standard input, moved to descriptor 3, which no child but the import inherits; the settings
     * come from an argument, being no secret. Each step says how it ended on what was standard
     * output.
     */
    private static final String SCRIPT =
            """
            set +xe; unset pw
            exec 3<&0 <"$1" 4>&1 >>"$2" 2>&1
            n=$3; cli=$4; db=$5; entry=$6; settings=$7; stty=$8; base64=$9
            s=$("$stty" -g 2>/dev/null 3<&-)
            trap '[ -z "$s" ] || "$stty" "$s" 3<&-' EXIT; trap 'exit 130' INT TERM
            "$stty" -echo 2>/dev/null 3<&-
            printf 'Enter password to unlock %s: ' "$db"
            pw=$(@READS@ 3<&-); c=$?
            [ -z "$s" ] || "$stty" "$s" 3<&-; echo
            [ "$c" -eq 0 ] || { echo "typed $c" >&4; exit 0; }
            printf '%s\\n' "$pw" | "$cli" add -q "$db" "$entry" 3<&-; c=$?
            echo "add $c" >&4; [ "$c" -eq 0 ] || exit 0
            printf '%s\\n' "$pw" | "$cli" attachment-import -q "$db" "$entry" id_ed25519 /dev/fd/3; c=$?
            exec 3<&-
            echo "key $c" >&4
            if [ "$c" -eq 0 ]; then
              printf %s "$settings" | "$base64" -d | { printf '%s\\n' "$pw" | \
                "$cli" attachment-import -q "$db" "$entry" KeeAgent.settings /dev/fd/5; } 5<&0; c=$?
              echo "settings $c" >&4
            fi
            [ "$c" -eq 0 ] && exit 0
            r=$(printf '%s\\n' "$pw" | LC_ALL=C "$cli" rm "$db" "$entry" 2>/dev/null); c=$?
            [ "$c" -eq 0 ] || r=stays
            printf 'rm %s\\n' "$r" >&4
            """;

    /** The session of a system. */
    static ShellSession of(final HostSystem system) {
        return new ShellSession(
                system == HostSystem.MACOS ? MACOS : LINUX, UnixTerminal.of(system).ends());
    }

    @Override
    public Map<String, String> run(
            final AccountContext context,
            final KeePassXcPrograms programs,
            final NewKey key,
            final String database,
            final String entry,
            final Duration typing)
            throws IdentityChange.Refused {
        final Command command;
        try {
            command =
                    Command.of(
                            tools.shell(),
                            "-c",
                            SCRIPT.replace("@READS@", tools.reads()),
                            "porelo-keepassxc",
                            ends.opened(UnixTerminal.INPUT).toString(),
                            ends.opened(UnixTerminal.ERRORS).toString(),
                            ShellSeconds.decimal(typing),
                            programs.cli().toString(),
                            database,
                            entry,
                            Base64.getEncoder().encodeToString(KeePassXcKey.settings()),
                            tools.stty(),
                            tools.base64());
        } catch (IOException ex) {
            throw KeePassXcTerminal.none(String.valueOf(ex.getMessage()));
        }
        final Map<String, String> ended = new LinkedHashMap<>();
        final byte[] secret = key.bytes();
        try {
            // The pipe's bytes are borrowed until this returns.
            final CommandResult result = context.runner().run(command.withBinaryInput(secret));
            result.standardOutput()
                    .lines()
                    .forEach(
                            line -> {
                                final int space = line.indexOf(' ');
                                if (space > 0) {
                                    ended.put(line.substring(0, space), line.substring(space + 1));
                                }
                            });
        } catch (CommandException ex) {
            // Nothing ran, which the caller reads as no keepassxc-cli.
        } finally {
            Arrays.fill(secret, (byte) 0);
        }
        return ended;
    }
}
