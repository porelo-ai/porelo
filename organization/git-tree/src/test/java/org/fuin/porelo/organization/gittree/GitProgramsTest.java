package org.fuin.porelo.organization.gittree;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.organization.OrganizationQuestions.Refused;
import org.fuin.porelo.wire.HostSystem;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Harm guarded: a person without Git is told that the organization cannot be reached. */
@DisabledOnOs(value = OS.WINDOWS, disabledReason = "a path of Linux holds a colon there")
class GitProgramsTest {

    private static final CommandRunner NOTHING_RUNS =
            command -> {
                throw new AssertionError("nothing is started: " + command);
            };

    @TempDir private Path dir;

    private void programs(final String... names) throws Exception {
        for (final String name : names) {
            final Path file = Files.writeString(dir.resolve(name), "");
            assertThat(file.toFile().setExecutable(true)).isTrue();
        }
    }

    private void require(final HostSystem system) {
        GitPrograms.require(
                system,
                name -> "PATH".equals(name) ? dir.toString() : null,
                () -> MacTools.missing(NOTHING_RUNS));
    }

    @ParameterizedTest
    @CsvSource({
        "LINUX, ssh ssh-keygen, Git is not installed, Install git",
        "LINUX, ssh git, ssh-keygen is not installed, Install the OpenSSH client",
        "MACOS, ssh ssh-keygen, Git is not installed, xcode-select --install",
        "WINDOWS, ssh.exe ssh-keygen.exe, Git is not installed, Install Git for Windows"
    })
    void aProgramThatIsNotThereIsNamedWithWhatToInstall(
            final HostSystem system, final String there, final String missing, final String install)
            throws Exception {
        programs(there.split(" "));

        assertThatThrownBy(() -> require(system))
                .isInstanceOfSatisfying(
                        Refused.class,
                        ex -> {
                            assertThat(ex.reason()).isEqualTo("git-missing");
                            assertThat(ex.getMessage()).contains(missing, install);
                        });
    }

    @Test
    void aComputerWithBothGoesOn() throws Exception {
        programs("git", "ssh-keygen", "git.exe");

        for (final HostSystem system : HostSystem.values()) {
            assertThatCode(() -> require(system)).as("%s", system).doesNotThrowAnyException();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aLinkToTheGitThatOnlyOffersOneAsksForTheTools(final boolean installed) throws Exception {
        programs("ssh-keygen");
        final Path offering = Files.createDirectory(dir.resolve("system")).resolve("git");
        assertThat(Files.writeString(offering, "").toFile().setExecutable(true)).isTrue();
        Files.createSymbolicLink(dir.resolve("git"), offering);
        final List<List<String>> asked = new ArrayList<>();
        final CommandRunner tools =
                command -> {
                    asked.add(command.arguments());
                    return new CommandResult(command, installed ? 0 : 2, "", "", false);
                };
        final ThrowingCallable require =
                () ->
                        GitPrograms.require(
                                HostSystem.MACOS,
                                name -> dir.toString(),
                                () -> MacTools.missing(tools),
                                offering.toRealPath());

        if (installed) {
            assertThatCode(require).doesNotThrowAnyException();
        } else {
            assertThatThrownBy(require)
                    .isInstanceOf(Refused.class)
                    .hasMessageContaining("xcode-select --install");
        }
        assertThat(asked).containsExactly(List.of("/usr/bin/xcode-select", "-p"));
    }

    @Test
    void aFolderNamedRelativeToTheCallerHoldsNoGit() throws Exception {
        programs("git", "ssh-keygen");
        final Path relative = Path.of("").toAbsolutePath().relativize(dir.toAbsolutePath());
        assertThat(relative.resolve("git")).exists();

        assertThatThrownBy(
                        () ->
                                GitPrograms.require(
                                        HostSystem.LINUX,
                                        name -> relative.toString(),
                                        () -> MacTools.missing(NOTHING_RUNS)))
                .isInstanceOf(Refused.class)
                .hasMessageContaining("Git is not installed");
    }

    @Test
    void aGitOfWindowsWithoutItsKeygenIsNamed() throws Exception {
        programs("ssh-keygen.exe");

        assertThatCode(() -> GitPrograms.requireOfWindows(dir.resolve("ssh-keygen.exe")))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> GitPrograms.requireOfWindows(dir.resolve("other.exe")))
                .isInstanceOf(Refused.class)
                .hasMessageContaining("Install Git for Windows");
    }
}
