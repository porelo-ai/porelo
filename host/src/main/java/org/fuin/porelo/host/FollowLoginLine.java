package org.fuin.porelo.host;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** The line sshd shows a login that waits for a place, in a file of the follow's own for sshd. */
final class FollowLoginLine {
    /** After the host's own file, whose settings come first; the host's down removes it. */
    private static final String FILE = "/etc/ssh/sshd_config.d/20-porelo-host-waiting.conf";

    /** The line's text; the host's down removes it too. */
    private static final String BANNER = "/etc/porelo-host/waiting-banner";

    /** What sshd is known to have loaded, since the file alone does not show it. */
    private static final String LOADED = FollowContext.ORG + "waiting.loaded";

    private static final String TEXT =
            "This Porelo host is full and has no account for you yet."
                    + " Ask a host admin to raise the number of people it is for.\n";

    private static final String UNIT = "ssh.service";

    /** One check of sshd's settings, or one question or order to systemd. */
    private static final Duration COMMAND = Duration.ofSeconds(60);

    private final FollowContext c;

    FollowLoginLine(FollowContext context) {
        c = context;
    }

    /**
     * Has sshd show the line to exactly these logins, and leaves sshd alone when it does already.
     *
     * @param logins The checked logins that wait, in order.
     */
    void show(Set<String> logins) throws IOException {
        // The last line keeps the block from reaching into the file sshd reads next.
        final String wanted =
                logins.isEmpty()
                        ? null
                        : "Match User "
                                + String.join(",", logins)
                                + "\n    Banner "
                                + BANNER
                                + "\nMatch all\n";
        if (wanted != null && !TEXT.equals(text(BANNER))) {
            c.write(BANNER, TEXT, 0644);
        }
        final String before = text(FILE), loaded = text(LOADED);
        final boolean known = loaded == null ? before == null : loaded.equals(mark(before));
        if (known && Objects.equals(before, wanted)) {
            return;
        }
        if (!Objects.equals(before, wanted)) {
            put(wanted);
        }
        try {
            check();
        } catch (IOException | RuntimeException refused) {
            // A file no sshd is known to have loaded may be the very one refused.
            try {
                put(known ? before : null);
            } catch (IOException | RuntimeException left) {
                refused.addSuppressed(left);
                throw new HostRefusal(
                        73, refused.getMessage() + "; " + FILE + " could not be put back");
            }
            throw refused;
        }
        reload(mark(wanted));
    }

    private @Nullable String text(String path) {
        return c.host.exists(path) ? c.host.read(path) : null;
    }

    private void put(@Nullable String text) throws IOException {
        if (text == null) {
            c.host.remove(FILE);
        } else {
            c.write(FILE, text, 0600);
        }
    }

    private void check() throws IOException {
        // sshd -t refuses without its directory, which systemd makes only when the unit starts.
        c.directories(c.path("/run/sshd"), 0755);
        final var result = run("sshd", "-t");
        if (result.exitCode() != 0) {
            throw new HostRefusal(
                    69, "sshd refuses its settings, so it was not reloaded" + said(result));
        }
    }

    private void reload(String mark) throws IOException {
        // Until the reload is known to have worked, nobody can say what sshd has loaded.
        c.write(LOADED, "unknown\n", 0600);
        final var active = run("systemctl", "is-active", UNIT);
        if (active.exitCode() == 0) {
            final var reloaded = run("systemctl", "reload", UNIT);
            if (reloaded.exitCode() != 0) {
                throw new HostRefusal(69, "sshd could not be reloaded" + said(reloaded));
            }
        } else if (active.exitCode() != 3
                || !List.of("inactive", "failed").contains(active.output().strip())) {
            throw new HostRefusal(
                    69, "systemd does not say whether " + UNIT + " runs" + said(active));
        }
        // One that does not run reads the file when it starts.
        c.write(LOADED, mark, 0600);
    }

    private HostPrograms.Result run(String... argv) throws IOException {
        return c.run(List.of(argv), new byte[0], c.runtime.limits().machines(COMMAND));
    }

    private static String said(HostPrograms.Result result) {
        final String words =
                FollowContext.printable((result.output() + " " + result.error()).strip());
        return " (exit "
                + result.exitCode()
                + (words.isEmpty() ? "" : ": " + words.substring(0, Math.min(words.length(), 512)))
                + ")";
    }

    private static String mark(@Nullable String text) {
        if (text == null) {
            return "no file\n";
        }
        try {
            return HexFormat.of()
                            .formatHex(
                                    MessageDigest.getInstance("SHA-256")
                                            .digest(text.getBytes(StandardCharsets.UTF_8)))
                    + "\n";
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is required by the JDK", ex);
        }
    }
}
