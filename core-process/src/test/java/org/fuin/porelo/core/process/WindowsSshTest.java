package org.fuin.porelo.core.process;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.wire.HostSystem;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Harm: a program of the same name on the path is started, or one runs without its bound. */
class WindowsSshTest {

    @Test
    void theProgramOfWindowsIsNamedByItsWholePath() {
        assertThat(WindowsSsh.program("ssh", "D:\\Win"))
                .isEqualTo("D:/Win/System32/OpenSSH/ssh.exe");
        assertThat(WindowsSsh.program("ssh-keygen", null))
                .isEqualTo("C:/Windows/System32/OpenSSH/ssh-keygen.exe");
    }

    @Test
    void gitsOwnProgramIsFoundAboveItsPrograms(@TempDir final Path git) throws IOException {
        final Path programs =
                Files.createDirectories(
                        git.resolve("mingw64").resolve("libexec").resolve("git-core"));
        assertThat(WindowsSsh.ofGit("ssh-keygen", programs.toString()))
                .as("none, so a name that starts nothing, never one of the path")
                .isEqualTo(programs.toString().replace('\\', '/') + "/ssh-keygen.exe");

        final Path own =
                Files.createFile(
                        Files.createDirectories(git.resolve("usr").resolve("bin"))
                                .resolve("ssh-keygen.exe"));

        assertThat(WindowsSsh.ofGit("ssh-keygen", programs.toString()))
                .isEqualTo(own.toString().replace('\\', '/'));
    }

    @Test
    void aProgramOfWindowsIsKnownByItsNameForItsBound() {
        for (final String path :
                new String[] {"git", "GIT.EXE", "C:\\Git\\cmd\\git.exe", "C:/Git/cmd/git.exe"}) {
            assertThat(BoundedPrograms.name(path, HostSystem.WINDOWS)).as(path).isEqualTo("git");
        }
        assertThat(BoundedPrograms.name("/usr/bin/git.exe", HostSystem.LINUX)).isEqualTo("git.exe");
    }
}
