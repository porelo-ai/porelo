package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.fuin.porelo.core.feature.FeatureHolder;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.wire.RootOwnedFile;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** The installation's kind and its features, read from root's records alone. */
class MachineInstallationTest {

    private static final String UBUNTU = "NAME=\"Ubuntu\"\nID=ubuntu\nID_LIKE=debian\n";
    private static final String FEDORA = "NAME=\"Fedora Linux\"\nID=fedora\n";

    @TempDir Path directory;

    private Path host;
    private Path osRelease;
    private final Map<Path, Map<String, Object>> overrides = new HashMap<>();
    private final List<Command> asked = new ArrayList<>();
    private CommandRunner runner = command -> answer(command, 1, "", "no packages found");
    private boolean lockHeld;
    private final Map<String, List<FeatureHolder>> holders = new HashMap<>();

    /** Every path is root's, 0755 or 0644, unless a test says otherwise; a missing one is so. */
    private final RootOwnedFile.Attributes attributes =
            path -> {
                if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
                    throw new NoSuchFileException(path.toString());
                }
                final Map<String, Object> override = overrides.get(path);
                if (override != null) {
                    return override;
                }
                return Map.of(
                        "uid",
                        0,
                        "mode",
                        Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) ? 0040755 : 0100644);
            };

    @BeforeEach
    void setUp() throws IOException {
        host = Files.createDirectory(directory.resolve("porelo-host"));
        osRelease = Files.writeString(directory.resolve("os-release"), UBUNTU);
    }

    private MachineInstallation reader() {
        return new MachineInstallation(
                host,
                attributes,
                command -> {
                    asked.add(command);
                    return runner.run(command);
                },
                Duration.ofSeconds(10),
                osRelease,
                feature -> Optional.ofNullable(holders.get(feature)),
                file -> lockHeld,
                directory.resolve("installation.lock"));
    }

    private static CommandResult answer(Command command, int code, String out, String err) {
        return new CommandResult(command, code, out, err);
    }

    private void record(String feature, String text) throws IOException {
        Files.createDirectories(host.resolve("features"));
        Files.writeString(host.resolve("features").resolve(feature + ".json"), text);
    }

    private MachineInstallation.Feature feature(String name) {
        return reader().read().features().stream()
                .filter(each -> each.name().equals(name))
                .findFirst()
                .orElseThrow();
    }

    @Test
    void noRecordIsTheMinimalInstallationWithEveryFeatureAbsent() {
        final MachineInstallation.Answer answer = reader().read();
        assertThat(answer.kind()).isEqualTo("minimal");
        assertThat(answer.features())
                .extracting(MachineInstallation.Feature::name)
                .as("the installation's order")
                .containsExactly("matrix", "forge", "kvm", "vm-pool", "filter");
        assertThat(answer.features())
                .extracting(MachineInstallation.Feature::state)
                .containsOnly("absent");
    }

    @Test
    void aMinimalInstallationNamesTheStepToTheFullOneAndItsCommand() throws IOException {
        final MachineInstallation missing = reader();
        missing.rootEntry = directory.resolve("no-entry");
        missing.login = "alice";
        final MachineInstallation.Answer before = missing.read();
        assertThat(before.command())
                .isEqualTo("sudo " + directory.resolve("no-entry") + " full --person alice");
        assertThat(before.step()).contains("porelo-host-collection").contains("alice");
        assertThat(before.json()).containsKeys("step", "command");
        final Path entry = Files.createFile(directory.resolve("entry"));
        Files.setPosixFilePermissions(
                entry, java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x"));
        final MachineInstallation installed = reader();
        installed.rootEntry = entry;
        installed.login = "alice";
        assertThat(installed.read().step())
                .as("the entry is there: no package to name")
                .doesNotContain("porelo-host-collection")
                .contains("alice");
    }

    @ParameterizedTest
    @ValueSource(strings = {"local", "host"})
    void aFullInstallationNamesNoStep(String kind) throws IOException {
        Files.writeString(host.resolve("host.yml"), "installation: " + kind + "\n");
        final MachineInstallation.Answer answer = reader().read();
        assertThat(answer.step()).isNull();
        assertThat(answer.command()).isNull();
        assertThat(answer.json()).doesNotContainKeys("step", "command");
    }

    @ParameterizedTest
    @ValueSource(strings = {"local", "host"})
    void theKindIsTakenFromHostYamlBesideItsOtherKeys(String kind) throws IOException {
        Files.writeString(
                host.resolve("host.yml"), "limits: services=1.0\ninstallation: " + kind + "\n");
        assertThat(reader().read().kind()).isEqualTo(kind);
    }

    @ParameterizedTest
    @ValueSource(strings = {"installation: minimal\n", "installation: [local]\n", "limits: x\n"})
    void aKindTheInstallationNeverWritesRefusesTheWholeRead(String text) throws IOException {
        Files.writeString(host.resolve("host.yml"), text);
        assertThatThrownBy(() -> reader().read())
                .isInstanceOf(MachineInstallation.Unread.class)
                .hasMessageStartingWith(host.resolve("host.yml").toString())
                .hasMessageContaining("installation");
    }

    @Test
    void aHostYamlThatCannotBeReadOrTrustedRefusesTheWholeReadNeverMinimal() throws IOException {
        final Path file = Files.writeString(host.resolve("host.yml"), "installation: local\n");
        overrides.put(file, Map.of("uid", 1000, "mode", 0100644));
        assertThatThrownBy(() -> reader().read())
                .isInstanceOf(MachineInstallation.Unread.class)
                .hasMessageContaining(file + " cannot be read")
                .hasMessageContaining("not owned by root");
        overrides.clear();
        Files.writeString(file, "installation: [unclosed\n");
        assertThatThrownBy(() -> reader().read())
                .isInstanceOf(MachineInstallation.Unread.class)
                .hasMessage(file + " is not YAML");
    }

    @Test
    void aMachineWithoutTheHostDirectoryIsNoHost() {
        assertThat(MachineInstallation.host(directory.resolve("absent-host"), attributes))
                .as("the minimal installation")
                .isFalse();
    }

    @Test
    void onlyAnInstallationRecordedAsHostIsAHost() throws IOException {
        // A local installation carries the host program and /etc/porelo-host too.
        Files.writeString(host.resolve("host.yml"), "installation: local\n");
        assertThat(MachineInstallation.host(host, attributes)).as("local").isFalse();
        Files.writeString(host.resolve("host.yml"), "limits: services=1.0\ninstallation: host\n");
        assertThat(MachineInstallation.host(host, attributes)).as("host").isTrue();
    }

    @Test
    void aHostDirectoryWithoutItsRecordIsNoHost() {
        // The host installation leaves the directory so after its down, after minimal on a local
        // installation and during up before the record is written.
        assertThat(MachineInstallation.host(host, attributes))
                .as("the minimal installation, as the whole read names it")
                .isFalse();
        assertThat(reader().read().kind()).isEqualTo("minimal");
    }

    @Test
    void aHostDirectoryWhoseAttributesCannotBeReadIsNeitherHostNorNoHost() {
        final RootOwnedFile.Attributes failing =
                path -> {
                    if (path.equals(host)) {
                        throw new IOException("permission denied");
                    }
                    return attributes.read(path);
                };
        assertThatThrownBy(() -> MachineInstallation.host(host, failing))
                .isInstanceOf(MachineInstallation.Unread.class)
                .hasMessage(host + " cannot be read: permission denied");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "installation: minimal\n",
                "installation: server\n",
                "installation: [host]\n",
                "limits: x\n",
                "installation: [unclosed\n",
                "- host\n"
            })
    void aRecordThatNamesNoKindIsNeitherHostNorNoHost(String text) throws IOException {
        Files.writeString(host.resolve("host.yml"), text);
        assertThatThrownBy(() -> MachineInstallation.host(host, attributes))
                .isInstanceOf(MachineInstallation.Unread.class)
                .hasMessageStartingWith(host.resolve("host.yml").toString());
    }

    @Test
    void aRecordNotRootsAloneIsNeitherHostNorNoHost() throws IOException {
        final Path file = Files.writeString(host.resolve("host.yml"), "installation: host\n");
        overrides.put(file, Map.of("uid", 1000, "mode", 0100644));
        assertThatThrownBy(() -> MachineInstallation.host(host, attributes))
                .isInstanceOf(MachineInstallation.Unread.class)
                .hasMessageContaining("not owned by root");
        overrides.clear();
        overrides.put(host, Map.of("uid", 0, "mode", 0040777));
        assertThatThrownBy(() -> MachineInstallation.host(host, attributes))
                .as("a directory others may write")
                .isInstanceOf(MachineInstallation.Unread.class)
                .hasMessageContaining("writable by group or others");
    }

    @Test
    void aHostDirectoryOthersCanWriteRefusesTheWholeRead() throws IOException {
        Files.writeString(host.resolve("host.yml"), "installation: host\n");
        overrides.put(host, Map.of("uid", 0, "mode", 0040777));
        assertThatThrownBy(() -> reader().read())
                .isInstanceOf(MachineInstallation.Unread.class)
                .hasMessageContaining("writable by group or others");
    }

    @ParameterizedTest
    @CsvSource({"matrix", "forge", "kvm", "vm-pool"})
    void anInstalledRecordIsInstalledWithItsHolders(String name) throws IOException {
        record(name, "{\"feature\":\"" + name + "\",\"state\":\"installed\"}\n");
        final FeatureHolder holder = new FeatureHolder(4242, "alice", 17L, "porelod", null);
        holders.put(name, List.of(holder));
        final MachineInstallation.Feature found = feature(name);
        assertThat(found.state()).isEqualTo("installed");
        assertThat(found.holders()).containsExactly(holder);
        assertThat(found.json())
                .containsEntry("name", name)
                .containsEntry("state", "installed")
                .doesNotContainKeys("stopped", "reason")
                .containsEntry("holders", List.of(holder.json()));
    }

    @Test
    void anInstalledFeatureWithoutItsLockFileHasNoHolders() throws IOException {
        record("forge", "{\"feature\":\"forge\",\"state\":\"installed\"}\n");
        assertThat(feature("forge").holders()).isEmpty();
    }

    @Test
    void holdersThatCannotBeReadMakeTheFeatureUnread() throws IOException {
        record("kvm", "{\"feature\":\"kvm\",\"state\":\"installed\"}\n");
        final MachineInstallation reader =
                new MachineInstallation(
                        host,
                        attributes,
                        runner,
                        Duration.ofSeconds(10),
                        osRelease,
                        feature -> {
                            throw new IOException("/proc/locks is not there");
                        },
                        file -> false,
                        directory.resolve("installation.lock"));
        final MachineInstallation.Feature kvm = reader.read().features().get(2);
        assertThat(kvm.state()).isEqualTo("unread");
        assertThat(kvm.reason()).contains("holders").contains("/proc/locks");
    }

    @ParameterizedTest
    @ValueSource(strings = {"installing", "removing"})
    void aRunHoldingTheInstallationLockIsRunning(String state) throws IOException {
        record("vm-pool", "{\"feature\":\"vm-pool\",\"state\":\"" + state + "\"}\n");
        holders.put("vm-pool", List.of(new FeatureHolder(1, "root", 1L, "x", null)));
        lockHeld = true;
        final MachineInstallation.Feature found = feature("vm-pool");
        assertThat(found.state()).isEqualTo(state);
        assertThat(found.stopped()).isNull();
        assertThat(found.holders()).as("holders only for an installed feature").isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"installing", "removing"})
    void aRecordNoRunHoldsIsPartialNamingWhereItStopped(String state) throws IOException {
        record("matrix", "{\"feature\":\"matrix\",\"state\":\"" + state + "\"}\n");
        lockHeld = false;
        final MachineInstallation.Feature found = feature("matrix");
        assertThat(found.state()).isEqualTo("partial");
        assertThat(found.stopped()).isEqualTo(state);
        assertThat(found.json()).containsEntry("stopped", state).doesNotContainKey("reason");
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "{\"feature\":\"forge\",\"state\":\"gone\"}| holds the state gone",
                "{\"feature\":\"forge\",\"state\":\"installed\",\"since\":\"x\"}| holds the key since",
                "{\"feature\":\"kvm\",\"state\":\"installed\"}| names the feature kvm",
                "[\"forge\"]| holds no object",
                "{broken| is not JSON"
            })
    void aRecordWithAnUnknownKeyOrStateIsUnreadByNameNeverAbsent(String text, String why)
            throws IOException {
        record("forge", text + "\n");
        final MachineInstallation.Feature found = feature("forge");
        assertThat(found.state()).isEqualTo("unread");
        assertThat(found.reason())
                .startsWith(host.resolve("features/forge.json").toString())
                .contains(why);
        assertThat(found.json()).containsEntry("reason", found.reason());
    }

    @Test
    void aRecordOthersCanWriteIsUnread() throws IOException {
        record("forge", "{\"feature\":\"forge\",\"state\":\"installed\"}\n");
        overrides.put(host.resolve("features"), Map.of("uid", 0, "mode", 0040777));
        final MachineInstallation.Feature found = feature("forge");
        assertThat(found.state()).isEqualTo("unread");
        assertThat(found.reason()).contains("writable by group or others");
    }

    @Test
    void whetherTheInstallationLockIsHeldUnsaidMakesTheFeatureUnread() throws IOException {
        record("forge", "{\"feature\":\"forge\",\"state\":\"removing\"}\n");
        final MachineInstallation reader =
                new MachineInstallation(
                        host,
                        attributes,
                        runner,
                        Duration.ofSeconds(10),
                        osRelease,
                        feature -> Optional.empty(),
                        file -> {
                            throw new IOException("/proc/locks is not there");
                        },
                        directory.resolve("installation.lock"));
        assertThat(reader.read().features().get(1).state()).isEqualTo("unread");
    }

    @ParameterizedTest
    @CsvSource({
        "'ii ',installed",
        "'hi ',installed",
        "'iU ',partial",
        "'rc ',absent",
        "'iF ',partial",
        "'iiR',partial",
        "'un ',absent"
    })
    void theFiltersPackageStateOnDebianAndUbuntu(String abbrev, String state) {
        runner = command -> answer(command, 0, abbrev, "");
        holders.put("filter", List.of());
        assertThat(feature("filter").state()).isEqualTo(state);
        assertThat(asked.getLast().arguments())
                .containsExactly(
                        "dpkg-query",
                        "-W",
                        "-f=${db:Status-Abbrev}",
                        "porelo-message-sluice-filter");
    }

    @Test
    void aFilterPackageTheDatabaseNeverHeardOfIsAbsent() {
        runner =
                command ->
                        answer(
                                command,
                                1,
                                "",
                                "dpkg-query: no packages found matching"
                                        + " porelo-message-sluice-filter\n");
        assertThat(feature("filter").state()).isEqualTo("absent");
    }

    @Test
    void anInstalledFilterIsShownWithItsHolders() {
        runner = command -> answer(command, 0, "ii ", "");
        final FeatureHolder holder = new FeatureHolder(7, "bob", 3L, "porelod", null);
        holders.put("filter", List.of(holder));
        assertThat(feature("filter").holders()).containsExactly(holder);
    }

    @Test
    void theFilterOnFedoraIsAskedOfRpm() throws IOException {
        Files.writeString(osRelease, FEDORA);
        runner = command -> answer(command, 0, "porelo-message-sluice-filter-1.0-1.x86_64\n", "");
        assertThat(feature("filter").state()).isEqualTo("installed");
        assertThat(asked.getLast().arguments())
                .containsExactly("rpm", "-q", "porelo-message-sluice-filter");
        runner =
                command ->
                        answer(
                                command,
                                1,
                                "package porelo-message-sluice-filter is not installed\n",
                                "");
        assertThat(feature("filter").state()).isEqualTo("absent");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "ID=rhel\n",
                "ID='almalinux'\nID_LIKE='rhel centos fedora'\n",
                "ID=\"rocky\"\nID_LIKE=\"rhel centos fedora\"\n"
            })
    void theFilterOnTheFedoraFamilyIsAskedOfRpmWhateverItsQuotes(String release)
            throws IOException {
        Files.writeString(osRelease, release);
        runner = command -> answer(command, 0, "porelo-message-sluice-filter-1.0-1.x86_64\n", "");
        assertThat(feature("filter").state()).isEqualTo("installed");
        assertThat(asked.getLast().arguments()).first().isEqualTo("rpm");
    }

    @Test
    void anOsReleaseLargerThanAnyIsUnread() throws IOException {
        Files.writeString(osRelease, "ID=ubuntu\n" + "#".repeat(70 * 1024));
        assertThat(feature("filter").state()).isEqualTo("unread");
    }

    @Test
    void aChangeThatEndsWhileTheRecordsAreReadIsReadOnceMore() throws IOException {
        record("forge", "{\"feature\":\"forge\",\"state\":\"installed\"}\n");
        final java.util.concurrent.atomic.AtomicInteger asks =
                new java.util.concurrent.atomic.AtomicInteger();
        final MachineInstallation reader =
                new MachineInstallation(
                        host,
                        attributes,
                        runner,
                        Duration.ofSeconds(10),
                        osRelease,
                        feature -> Optional.of(List.of()),
                        file -> asks.incrementAndGet() == 1,
                        directory.resolve("installation.lock"));
        assertThat(reader.read().features().get(1).state()).isEqualTo("installed");
        assertThat(asks)
                .as("held, then free: the records are read again between two free reads")
                .hasValue(4);
    }

    @Test
    void aMissingPackageToolIsUnreadNeverAbsent() throws IOException {
        runner =
                command -> {
                    throw new CommandException(command, new IOException("no such program"), "");
                };
        assertThat(feature("filter").state()).isEqualTo("unread");
        assertThat(feature("filter").reason()).contains("dpkg-query cannot be run");
        Files.writeString(osRelease, FEDORA);
        assertThat(feature("filter").reason()).contains("rpm cannot be run");
    }

    @Test
    void anAnswerThePackageToolDoesNotExplainIsUnread() {
        runner = command -> answer(command, 2, "", "dpkg-query: error: database locked");
        assertThat(feature("filter").state()).isEqualTo("unread");
    }

    @Test
    void aSystemWithNoPackageDatabasePoreloReadsIsUnread() throws IOException {
        Files.writeString(osRelease, "ID=arch\n");
        assertThat(feature("filter").state()).isEqualTo("unread");
        assertThat(asked).as("nothing is guessed from a tool that happens to be there").isEmpty();
        Files.delete(osRelease);
        assertThat(feature("filter").state()).isEqualTo("unread");
    }

    @Test
    void theAnswerAsTheDaemonGivesIt() throws IOException {
        Files.writeString(host.resolve("host.yml"), "installation: local\n");
        record("forge", "{\"feature\":\"forge\",\"state\":\"installed\"}\n");
        final Map<String, Object> json = reader().read().json();
        assertThat(json).containsOnlyKeys("kind", "features").containsEntry("kind", "local");
        assertThat((List<?>) json.get("features")).hasSize(5);
    }
}
