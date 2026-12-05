package org.fuin.porelo.core.credential;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The credentials file as an older Porelo wrote it. */
class CredentialRegistryFileTest {

    @Test
    void aFileInTheOldDestinationFormIsRefusedNamingTheFileAndTheStepToTake(@TempDir Path dir)
            throws Exception {
        final Path file = dir.resolve("credentials.yml");
        Files.writeString(
                file,
                """
                credentials:
                  - match: https://forge.example/
                    vault: marker
                """);

        assertThatThrownBy(() -> CredentialRegistry.read(file))
                .as("the person learns which file and what to do, not only that a field is missing")
                .isInstanceOf(CredentialException.class)
                .hasMessageContaining(file.toString())
                .hasMessageContaining("older Porelo")
                .hasMessageContaining("move it aside")
                .hasMessageContaining("porelo credentials declare");
    }
}
