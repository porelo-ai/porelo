package org.fuin.porelo.app.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.RegistryCheckout;
import org.fuin.porelo.app.account.KeePassXcPrograms;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.wire.HostSystem;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Harm: a program somebody else put in the way is given the master password of a person's database,
 * or a person is asked for it though the key could never be served.
 */
class KeePassXcPlaceTest {

    private static final Path FOLDER = Path.of("/program-folder");

    @TempDir Path dir;

    private RegistryCheckout registry;

    @BeforeEach
    void checkout() throws Exception {
        registry = new RegistryCheckout(dir);
    }

    @AfterEach
    void tidyUp() throws Exception {
        registry.close();
    }

    @ParameterizedTest
    @CsvSource({
        "LINUX, /usr/bin/keepassxc-cli, /usr/bin/keepassxc",
        "MACOS, /Applications/KeePassXC.app/Contents/MacOS/keepassxc-cli,"
                + " /Applications/KeePassXC.app/Contents/MacOS/KeePassXC",
        "WINDOWS, /program-folder/KeePassXC/keepassxc-cli.exe,"
                + " /program-folder/KeePassXC/KeePassXC.exe"
    })
    void eachSystemHasOnePlace(final HostSystem system, final Path cli, final Path window) {
        final KeePassXcPrograms programs = KeePassXcPrograms.of(system, FOLDER);

        assertThat(programs.cli()).isEqualTo(cli);
        assertThat(programs.window()).isEqualTo(window);
    }

    private KeePassXcPrograms installed(final HostSystem system) throws IOException {
        return new KeePassXcPrograms(
                system,
                Files.writeString(dir.resolve("keepassxc-cli"), ""),
                Files.writeString(dir.resolve("KeePassXC"), ""),
                each -> null);
    }

    private PoreloContext machine(final CommandRunner runner) {
        return new PoreloContext(runner, registry.paths, args -> 0, registry.environment());
    }

    private KeePassXcNeeds.Need need(
            final KeePassXcPrograms programs,
            final int exit,
            final String said,
            final String name) {
        return KeePassXcNeeds.read(
                        machine(command -> new CommandResult(command, exit, said, "")),
                        programs,
                        context -> KeePassXcNeeds.State.READY)
                .stream()
                .filter(need -> need.name().equals(name))
                .findFirst()
                .orElseThrow();
    }

    @ParameterizedTest
    @EnumSource(HostSystem.class)
    void withoutKeePassXcItsPlaceAndTheWayWithoutItAreNamed(final HostSystem system) {
        final KeePassXcPrograms nowhere =
                new KeePassXcPrograms(
                        system, dir.resolve("cli"), dir.resolve("window"), each -> null);

        final KeePassXcNeeds.Need need = need(nowhere, 0, "", KeePassXcNeeds.EXTENSION);

        assertThat(need.absent()).isTrue();
        assertThat(need.detail()).startsWith(dir.resolve("cli").toString());
        assertThat(need.next()).contains("elsewhere is not used").contains("--key");
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    void onLinuxAProgramThatIsNotRootsIsRefusedBeforeItIsStarted() throws IOException {
        final KeePassXcPrograms own = installed(HostSystem.LINUX);
        final KeePassXcPrograms judged =
                new KeePassXcPrograms(
                        HostSystem.LINUX, own.cli(), own.window(), KeePassXcPrograms::notRoots);

        final List<KeePassXcNeeds.Need> needs =
                KeePassXcNeeds.read(
                        machine(
                                command -> {
                                    throw new AssertionError("started " + command);
                                }),
                        judged,
                        context -> KeePassXcNeeds.State.CANNOT_TELL);

        assertThat(needs.getFirst().state()).isEqualTo(KeePassXcNeeds.State.MISSING);
        assertThat(needs.getFirst().absent()).as("it is there, but not taken").isFalse();
        assertThat(needs.getFirst().detail())
                .contains("master password")
                .containsAnyOf("not owned by root", "writable by group or others", "unmapped");
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    void aProgramOfTheDistributionIsTaken() {
        assertThat(KeePassXcPrograms.notRoots(Path.of("/usr/bin/env"))).isNull();
    }

    @Test
    void aProgramThatLacksALibraryOfWindowsIsSaidSo() throws IOException {
        final KeePassXcNeeds.Need need =
                need(installed(HostSystem.WINDOWS), -1073741515, "", KeePassXcNeeds.EXTENSION);

        assertThat(need.state()).isEqualTo(KeePassXcNeeds.State.MISSING);
        assertThat(need.detail())
                .isEqualTo("keepassxc-cli does not start, a Windows library is missing");
        assertThat(need.next()).contains("vc_redist.x64.exe");
    }

    @Test
    void onWindowsAProgramStartsInItsOwnFolderWithoutAPath() throws IOException {
        registry.variables.put("PATH", "C:\\Users\\bob\\bin");
        registry.variables.put("SystemRoot", "C:\\Windows");
        final KeePassXcPrograms programs = installed(HostSystem.WINDOWS);

        final Command call = programs.call(registry.context(), programs.cli(), "--debug-info");

        assertThat(call.workingDirectory()).isEqualTo(dir);
        assertThat(call.inheritsEnvironment()).isFalse();
        assertThat(call.environment())
                .containsEntry("SystemRoot", "C:\\Windows")
                .containsEntry("ENCODING_OVERRIDE", "UTF-8")
                .doesNotContainKey("PATH");
    }

    private @Nullable Path settings(final HostSystem system, final Map<String, String> variables) {
        return KeePassXcNeeds.settingsFile(variables::get, system);
    }

    @Test
    void theSettingsAreReadWhereEachSystemKeepsThem() {
        final Map<String, String> account = Map.of("HOME", "/home/bob", "APPDATA", "/roaming");

        assertThat(settings(HostSystem.LINUX, account))
                .isEqualTo(Path.of("/home/bob/.config/keepassxc/keepassxc.ini"));
        assertThat(settings(HostSystem.MACOS, account))
                .isEqualTo(
                        Path.of("/home/bob/Library/Application Support/KeePassXC/keepassxc.ini"));
        assertThat(settings(HostSystem.WINDOWS, account))
                .isEqualTo(Path.of("/roaming/KeePassXC/keepassxc.ini"));
        assertThat(settings(HostSystem.WINDOWS, Map.of())).isNull();
    }

    @ParameterizedTest
    @CsvSource(
            nullValues = "-",
            value = {
                "Enabled=true;UseOpenSSH=true;UsePageant=false, -",
                "UseOpenSSH=true;UsePageant=false, integration is off",
                "Enabled=true, Use OpenSSH is not chosen",
                "Enabled=true;UseOpenSSH=false;UsePageant=true, Use OpenSSH is not chosen",
                "Enabled=true;UseOpenSSH=true, Use Pageant is chosen",
                "Enabled=true;UseOpenSSH=true;UsePageant=true, Use Pageant is chosen"
            })
    void onWindowsTheChoiceOfTheAgentIsReadTooAndTheWrongLineIsNamed(
            final String lines, final @Nullable String wrong) throws IOException {
        final Path roaming = dir.resolve("roaming");
        registry.variables.put("APPDATA", roaming.toString());
        Files.writeString(
                Files.createDirectories(roaming.resolve("KeePassXC")).resolve("keepassxc.ini"),
                "[General]\r\nUsePageant=false\r\n[SSHAgent]\r\n"
                        + lines.replace(";", "\r\n")
                        + "\r\n");

        final KeePassXcNeeds.Need need =
                need(installed(HostSystem.WINDOWS), 0, "- SSH Agent\n", "keepassxc-settings");

        if (wrong == null) {
            assertThat(need.state()).as(need.detail()).isEqualTo(KeePassXcNeeds.State.READY);
        } else {
            assertThat(need.state()).isEqualTo(KeePassXcNeeds.State.MISSING);
            assertThat(need.detail()).contains(wrong);
        }
    }

    /** Harm: KeePassXC runs, and a person on Windows is told that it does not. */
    @Test
    void onWindowsItIsToldByTheNamesWindowsListsAndAListOfNoneIsNoAnswer() {
        final String others = "\"System\",\"4\",\"Services\",\"0\",\"144 K\"\r\n";

        assertThat(
                        tasks(
                                0,
                                others
                                        + "\"KeePassXC.exe\",\"2908\",\"Console\",\"1\",\"94,940 K\"\r\n"))
                .isEqualTo(KeePassXcNeeds.State.READY);
        assertThat(tasks(0, others + "\"keepassxc-proxy.exe\",\"7\",\"Console\",\"1\",\"9 K\"\r\n"))
                .as("a tool of it is not it")
                .isEqualTo(KeePassXcNeeds.State.MISSING);
        assertThat(tasks(0, "INFO: No tasks are running which match the specified criteria.\r\n"))
                .isEqualTo(KeePassXcNeeds.State.CANNOT_TELL);
        assertThat(tasks(0, "\"KeePassXC"))
                .as("half a line names nothing")
                .isEqualTo(KeePassXcNeeds.State.CANNOT_TELL);
        assertThat(tasks(1, "")).isEqualTo(KeePassXcNeeds.State.CANNOT_TELL);
    }

    private KeePassXcNeeds.State tasks(final int exit, final String said) {
        final Path program = Path.of("tasklist.exe");
        return KeePassXcNeeds.tasks(
                machine(
                        command -> {
                            assertThat(command.arguments())
                                    .containsExactly(program.toString(), "/FO", "CSV", "/NH");
                            return new CommandResult(command, exit, said, "");
                        }),
                program);
    }

    /** Asks Windows itself, as the program does. */
    @EnabledOnOs(OS.WINDOWS)
    @Test
    void windowsListsItsProcessesByName() {
        assertThat(KeePassXcNeeds.runs(machine(new ProcessCommandRunner())))
                .as("its list is read, whether one runs here or not")
                .isNotEqualTo(KeePassXcNeeds.State.CANNOT_TELL);
    }

    @Test
    void whatKeepsAKeyFromBeingServedIsSaidWhereItCanBe() {
        assertThat(KeePassXcKey.elsewhere(HostSystem.LINUX)).isEmpty();
        assertThat(KeePassXcKey.elsewhere(HostSystem.MACOS)).contains("two agents");
        assertThat(KeePassXcKey.elsewhere(HostSystem.WINDOWS))
                .contains("service OpenSSH Authentication Agent")
                .contains("Use Pageant");
    }

    @Test
    void theAgentOfWindowsIsNamedByItsService() throws IOException {
        final KeePassXcNeeds.Need need =
                need(installed(HostSystem.WINDOWS), 0, "- SSH Agent\n", KeePassXcNeeds.AGENT);

        assertThat(need.state()).isEqualTo(KeePassXcNeeds.State.MISSING);
        assertThat(need.next()).contains("an administrator switches on");
    }

    /** Harm: a backup key's passphrase is typed into a program found first on the path. */
    @Test
    void theBackupKeyIsMadeByTheProgramTheSystemBrings() {
        assertThat(BackupKeygen.of(HostSystem.MACOS, name -> "none").program())
                .isEqualTo("/usr/bin/ssh-keygen");
        assertThat(BackupKeygen.of(HostSystem.WINDOWS, name -> "W:/OpenSSH/" + name + ".exe"))
                .extracting(BackupKeygen::program)
                .isEqualTo("W:/OpenSSH/ssh-keygen.exe");
        final BackupKeygen unnamed =
                BackupKeygen.of(
                        HostSystem.WINDOWS,
                        name -> {
                            throw new IOException("Windows does not name its system folder");
                        });
        assertThatThrownBy(unnamed::judged)
                .as("none of the same name on the path stands in for it")
                .hasMessageContaining("does not name its system folder");
    }

    /** Harm: a key left in the recycle bin is said to be gone, since the words were not English. */
    @Test
    void wordsOfAnotherLanguageLeaveTheRecycleBinOpen() {
        assertThat(KeePassXcKey.removal("Successfully recycled entry a.", "a"))
                .contains("until the bin is emptied");
        assertThat(KeePassXcKey.removal("Successfully deleted entry a.", "a"))
                .isEqualTo("it was removed");
        assertThat(KeePassXcKey.removal("Eintrag a erfolgreich gelöscht.", "a"))
                .contains("recycle bin if it has one");
        assertThat(KeePassXcKey.removal(KeePassXcSession.STAYS, "a")).contains("not removed");
    }
}
