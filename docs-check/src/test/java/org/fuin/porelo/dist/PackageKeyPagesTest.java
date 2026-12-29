package org.fuin.porelo.dist;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Every page that installs the package repository's key names the one fingerprint the setup script
 * pins, and no other.
 *
 * <p>The script's pin is held to the key the packages are signed with by {@code
 * PackageKeyPinnedTest} in {@code dist/dist-check}; a page that kept the retired key, or named a
 * second one, would have a person trust a key the packages are not signed with.
 */
class PackageKeyPagesTest {

    private static final Path ROOT = Path.of("..");

    private static final Pattern FINGERPRINT = Pattern.compile("\\b[0-9A-F]{40}\\b");

    /** The pages that tell a person to install the key. */
    private static final List<String> PAGES = List.of("README.md", "doc/getting-started.md");

    private static String read(final String path) throws IOException {
        return Files.readString(ROOT.resolve(path), StandardCharsets.UTF_8);
    }

    @Test
    void everyPageThatInstallsTheKeyNamesTheScriptsFingerprintAndNoOther() throws IOException {
        final Matcher pin =
                Pattern.compile("^KEY_FINGERPRINT=([0-9A-F]{40})$", Pattern.MULTILINE)
                        .matcher(read("dist/dist-setup/target/porelo-setup.sh"));
        assertThat(pin.find()).as("the script's KEY_FINGERPRINT").isTrue();
        final String key = pin.group(1);

        for (final String path : PAGES) {
            final List<String> found = new ArrayList<>();
            final Matcher fingerprint = FINGERPRINT.matcher(read(path));
            while (fingerprint.find()) {
                found.add(fingerprint.group());
            }

            // A guard that finds nothing passes forever: each of these pins the key at least once.
            assertThat(found).as("fingerprints in %s", path).isNotEmpty().containsOnly(key);
        }
    }
}
