package org.fuin.porelo.wire;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class HostFilesLicenseTest {

    @Test
    void theModulesOwnLicenseGoesIntoItsJar() throws IOException, URISyntaxException {
        // Read from this module's own classes: a dependency's jar holds a META-INF/LICENSE too.
        final Path classes =
                Path.of(
                        RootOwnedFile.class
                                .getProtectionDomain()
                                .getCodeSource()
                                .getLocation()
                                .toURI());

        assertThat(classes.resolve("META-INF/LICENSE"))
                .isRegularFile()
                .content()
                .contains("Apache License")
                .contains("Version 2.0, January 2004");
    }
}
