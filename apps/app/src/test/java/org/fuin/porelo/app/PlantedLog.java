package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.vault.VaultEntry;

/**
 * What a {@link HelperStandIn} that never comes up writes before it blocks: a reason, and made-up
 * secrets in the forms a failing program prints them in. Each secret is put together when a test
 * runs.
 */
public final class PlantedLog {

    /** The last line, which a person has to read. */
    public static final String REASON = "porelo: cannot begin, marker-reason-1";

    /** A value a test may keep in its vault, shaped like nothing a mask knows. */
    public static final String STORED = String.join("-", "a", "test", "password", "0123");

    private static final String TOKEN = "gh" + "p_" + "Ab12".repeat(9);

    private static final String PASSWORD = String.join("-", "planted", "password");

    private static final String HEADER = "planted" + "Header".repeat(3);

    private PlantedLog() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Returns the shell lines that write it.
     *
     * @return The lines.
     */
    public static String shell() {
        return List.of(
                        "marker-token " + TOKEN + " refused",
                        "marker-address https://someone:" + PASSWORD + "@forge.example/x.git gone",
                        "Authorization: Bearer " + HEADER,
                        "marker-stored " + STORED + " refused",
                        REASON)
                .stream()
                .map(line -> "printf '%s\\n' '" + line + "' >&2")
                .collect(Collectors.joining("\n"));
    }

    /**
     * Asserts that a start said why its helper did not come up and none of the planted secrets, nor
     * a file's name.
     *
     * @param said What the start printed.
     */
    public static void assertSaidWithoutSecrets(final String said) {
        assertThat(said)
                .as("the helper's own last lines")
                .contains("; the last line of its log: " + REASON)
                .contains("marker-token *** refused")
                .contains("marker-address https://***@forge.example/x.git gone")
                .contains("Authorization: Bearer ***")
                .as("and no secret of them")
                .doesNotContain(TOKEN, PASSWORD, HEADER)
                .as("nor the log, which may be gone")
                .doesNotContain(".log");
    }

    /**
     * Asserts the same, and that a value of the vault is hidden whatever its shape.
     *
     * @param said What the start printed.
     */
    public static void assertSaidWithoutVaultValues(final String said) {
        assertSaidWithoutSecrets(said);
        assertThat(said)
                .as("a value of the vault, whatever its shape")
                .contains("marker-stored *** refused")
                .doesNotContain(STORED);
    }

    /**
     * Asserts that none of the log is said while the vault is shut, but how to see it.
     *
     * @param said What the start printed.
     */
    public static void assertNotShownWhileShut(final String said) {
        assertThat(said)
                .contains("its log is not shown while the vault is shut", "porelo vault unlock")
                .doesNotContain("marker-", TOKEN, PASSWORD, HEADER, STORED);
    }

    /**
     * Keeps {@link #STORED} in the context's vault, which stays shut.
     *
     * @param context The machine.
     */
    public static void store(final PoreloContext context) {
        try {
            Files.createDirectories(context.vault().path().getParent());
        } catch (final IOException ex) {
            throw new UncheckedIOException(ex);
        }
        context.vault().write(Map.of("marker", VaultEntry.of(STORED)), passphrase());
    }

    /**
     * Opens that vault for this context.
     *
     * @param context The machine.
     */
    public static void open(final PoreloContext context) {
        context.asking(shown -> passphrase()).requireOpener();
    }

    private static char[] passphrase() {
        return "test-passphrase".toCharArray();
    }
}
