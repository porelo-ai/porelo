package org.fuin.porelo.host;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ProjectLockTest {
    @TempDir Path directory;

    // Harm: root locks a file somebody else chose, and two runs change one project at once.
    @Test
    void aSymbolicLinkInTheConfigurationsPlaceIsRefused() throws Exception {
        final Path target = Files.writeString(directory.resolve("target"), "");
        final Path conf = Files.createSymbolicLink(directory.resolve("forge.conf"), target);
        assertThatThrownBy(() -> ProjectLock.acquire(conf, null).close())
                .as("the project's lock never follows a link")
                .isInstanceOf(IOException.class)
                .hasMessageContaining("could not be opened");
    }
}
