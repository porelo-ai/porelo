package org.fuin.porelo.core.process;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

/** Harm: a program that gets a master password is taken from a folder a variable names. */
@EnabledOnOs(OS.WINDOWS)
class WindowsFoldersTest {

    @Test
    void theProgramFolderIsNamedByWindowsItself() throws Exception {
        assertThat(WindowsFolders.programs())
                .isAbsolute()
                .matches(Files::isDirectory)
                .hasFileName("Program Files");
    }

    /** Harm: a backup key's passphrase is typed into a program of a folder a variable names. */
    @Test
    void theSystemsOwnSshIsNamedByWindowsItself() throws Exception {
        assertThat(WindowsFolders.system()).isAbsolute().matches(Files::isDirectory);
        assertThat(Path.of(WindowsSsh.ofSystem("ssh-keygen"))).isRegularFile();
    }
}
