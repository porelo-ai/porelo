package org.fuin.porelo.app.account;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.wire.HostSystem;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Harm: a person's settings lie where the documents say, and are never read. */
class AccountConfigPlaceTest {

    @TempDir private Path home;

    @Test
    void theSettingsAreReadFromTheFolderOfTheSystemItRunsOn() throws IOException {
        final Path folder =
                home.resolve(
                        HostSystem.current() == HostSystem.WINDOWS
                                ? "AppData/Roaming/porelo"
                                : ".config/porelo");

        assertThat(certificateDays()).as("without the file").isEqualTo(7);

        Files.createDirectories(folder);
        Files.writeString(folder.resolve("config.yml"), "task:\n  certificate_days: 14\n");

        assertThat(certificateDays()).isEqualTo(14);
    }

    // Harm: on Windows no folder can be named, since each begins with its drive.
    @Test
    void theFolderForCheckoutsIsAnAbsolutePathOfTheSystemItRunsOn() throws IOException {
        final Path checkouts = home.toAbsolutePath().resolve("work").resolve("checkouts");
        final Path file = home.resolve("config.yml");
        Files.writeString(
                file, "checkouts:\n  dir: " + checkouts.toString().replace('\\', '/') + "\n");

        assertThat(AccountConfig.read(file).checkouts()).isEqualTo(checkouts.normalize());
    }

    private int certificateDays() throws IOException {
        final Map<String, String> none = Map.of();
        return AccountConfig.read(XdgPaths.of(none::get, home).config().resolve(AccountConfig.FILE))
                .certificateDays();
    }
}
