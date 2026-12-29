package org.fuin.porelo.dist;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Holds the setup script's pin of the package repository's key to the key the packages are signed
 * with; {@code PackageKeyPagesTest} in {@code docs-check} holds every page to the script's pin.
 *
 * <p><strong>The fingerprint is written down apart from the server the key comes from</strong>, so
 * a changed key there is refused. A rename could not change it: the key's address was renamed and
 * the pin was not, and the setup script then refused the very key the packages were signed with
 * (found on 2026-10-17).
 */
class PackageKeyPinnedTest {

    private static final Path ROOT = Path.of("").toAbsolutePath().getParent().getParent();

    /** The key the packages are signed with: Porelo Packages, RSA 4096, made 2026-10-16. */
    private static final String KEY = "BF27A2FA637F505CAFBE431768D19D175D904415";

    private static String read(final String path) throws IOException {
        return Files.readString(ROOT.resolve(path), StandardCharsets.UTF_8);
    }

    @Test
    void theSetupScriptPinsTheKeyThePackagesAreSignedWith() throws IOException {
        final Matcher pin =
                Pattern.compile("^KEY_FINGERPRINT=([0-9A-F]{40})$", Pattern.MULTILINE)
                        .matcher(read("dist/dist-setup/target/porelo-setup.sh"));

        assertThat(pin.find()).as("the script's KEY_FINGERPRINT").isTrue();
        assertThat(pin.group(1)).isEqualTo(KEY);
    }
}
