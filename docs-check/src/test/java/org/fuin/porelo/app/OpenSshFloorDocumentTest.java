package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.app.base.OpenSshFloor;
import org.junit.jupiter.api.Test;

/** The documents state the lowest OpenSSH Porelo works with, as the floor holds it. */
class OpenSshFloorDocumentTest {

    @Test
    void theDocumentsStateTheFloor() throws IOException {
        assertThat(Files.readString(Path.of("..", "doc", "getting-started.md")))
                .contains("OpenSSH " + OpenSshFloor.MINIMUM + " or newer");
    }
}
