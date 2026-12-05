package org.fuin.porelo.ecosystem.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import org.fuin.porelo.wire.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class InstalledEcosystemsTest {

    @TempDir Path directory;

    @Test
    void theUsersPluginWinsOverAPackagedPluginWithTheSameName() throws IOException {
        final Path user = plugin("user", "example", "example");
        plugin("packaged", "example", "example");

        assertThat(InstalledEcosystems.all(locations()))
                .as("the first directory supplies the executable for each name")
                .containsExactly(
                        new InstalledEcosystems.Description(
                                "example", user, null, description("example")));
    }

    @Test
    void aPluginCallingItselfAnotherEcosystemIsNamedAndDoesNotHideTheOthers() throws IOException {
        final Path liar = plugin("user", "example", "another");
        plugin("packaged", "example", "example");
        final Path healthy = plugin("packaged", "healthy", "healthy");

        final var found = InstalledEcosystems.all(locations());

        assertThat(found).as("a refused user plugin still shadows its packaged copy").hasSize(2);
        assertThat(found.getFirst().refusal())
                .as("the refusal names the executable and both ecosystem names")
                .contains(liar.toString(), "another", "example");
        assertThat(found.getLast())
                .as("a lying plugin does not stop discovery")
                .isEqualTo(
                        new InstalledEcosystems.Description(
                                "healthy", healthy, null, description("healthy")));
    }

    @Test
    void onlyExecutableRegularFilesWithValidNamesAreAsked() throws IOException {
        plugin("user", "a", "a");
        final String longest = "a".repeat(63);
        plugin("user", longest, longest);
        for (final String invalid : List.of("A", "1tool", "with.dot", "a".repeat(64))) {
            plugin("user", invalid, invalid);
        }
        final Path plain = plugin("user", "plain", "plain");
        Files.setPosixFilePermissions(plain, PosixFilePermissions.fromString("rw-------"));
        Files.createDirectory(directory.resolve("user/folder"));

        assertThat(InstalledEcosystems.all(locations()))
                .as(
                        "missing directories, directories and invalid names add no plugin; a file"
                                + " that is not executable is listed refused")
                .extracting(InstalledEcosystems.Description::name)
                .containsExactly("a", longest, "plain");
        assertThat(InstalledEcosystems.all(locations()).getLast().refusal())
                .contains("not executable");
    }

    @Test
    void failedDescriptionsAreNamedAndDoNotStopDiscovery() throws IOException {
        executable("user", "broken", "exit 7");
        executable("user", "malformed", "printf 'not json'");
        executable("user", "old", "printf '{\"adapter\":\"old\",\"services\":[]}'");
        executable("user", "oversized", "/usr/bin/head -c 65537 /dev/zero");
        plugin("packaged", "zhealthy", "zhealthy");

        final var found = InstalledEcosystems.all(locations());

        assertThat(found)
                .as("every failed plugin remains visible alongside a working one")
                .hasSize(5);
        for (final var description : found.subList(0, 4)) {
            assertThat(description.refusal())
                    .as("a failed description names its executable")
                    .contains(description.executable().toString());
        }
        assertThat(found.getFirst().refusal())
                .as("the exit code explains the failure")
                .contains("7");
        assertThat(found.getLast().refusal()).as("the healthy plugin is accepted").isNull();
    }

    @Test
    void anEcosystemNameMustBeAStringEvenWhenItsTextMatchesTheFilename() throws IOException {
        executable("user", "null", "printf '{\"services\":[]}'");
        executable("user", "true", "printf '{\"adapter\":true,\"services\":[]}'");

        assertThat(InstalledEcosystems.all(locations()))
                .as("missing and boolean fields cannot impersonate string ecosystem names")
                .allSatisfy(
                        description ->
                                assertThat(description.refusal())
                                        .as("each malformed description is refused")
                                        .isNotNull());
    }

    @Test
    void eachAcceptedPluginKeepsItsCheckedServices() throws IOException {
        final Path accepted = plugin("user", "example", "example");
        assertThat(InstalledEcosystems.all(locations()))
                .as("listing preserves the program's describe")
                .containsExactly(
                        new InstalledEcosystems.Description(
                                "example", accepted, null, description("example")));
    }

    /** A plugin whose description is exactly this text, untouched by the shell's printf. */
    private Path described(final String name, final String description) throws IOException {
        return executable("user", name, "printf '%s' '" + description + "'");
    }

    @Test
    void aPluginThatNeverDescribesItselfIsNamedAndDoesNotStopTheOthers() throws IOException {
        plugin("user", "silent", "silent");
        plugin("packaged", "healthy", "healthy");

        org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(
                java.time.Duration.ofSeconds(15),
                () -> {
                    final var found = InstalledEcosystems.all(locations());
                    assertThat(found.getLast().refusal())
                            .as("a timed out plugin is named with its deadline")
                            .contains("silent", "10", "seconds");
                    assertThat(found.getFirst().refusal())
                            .as("discovery continues after the timed out plugin")
                            .isNull();
                });
    }

    @Test
    void aPluginThatNeverDescribesItselfIsGivenUpOnAtTheLimitUnderTheMachinesFactor()
            throws IOException {
        plugin("user", "silent", "silent");

        org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(
                java.time.Duration.ofSeconds(6),
                () ->
                        assertThat(
                                        InstalledEcosystems.all(
                                                        locations(),
                                                        org.fuin.porelo.wire.LimitFactors.parse(
                                                                "machines=0.1"))
                                                .getFirst()
                                                .refusal())
                                .contains("silent", "within 1 seconds"));
    }

    private List<Path> locations() {
        return List.of(
                directory.resolve("user"),
                directory.resolve("missing"),
                directory.resolve("packaged"));
    }

    private Path plugin(final String location, final String name, final String reports)
            throws IOException {
        return executable(
                location,
                name,
                "exec '"
                        + Path.of(System.getProperty("java.home"), "bin/java")
                        + "' -cp '"
                        + System.getProperty("java.class.path")
                        + "' '"
                        + FakePlugin.class.getName()
                        + "' \"$@\" "
                        + reports);
    }

    private Path executable(final String location, final String name, final String body)
            throws IOException {
        final Path folder = Files.createDirectories(directory.resolve(location).resolve(name));
        Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwx------"));
        final Path file = folder.resolve("adapter");
        Files.writeString(file, "#!/bin/sh\n" + body + "\n");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
        return file;
    }

    private static org.fuin.porelo.wire.adapter.AdapterDescription description(String name) {
        return org.fuin.porelo.wire.adapter.AdapterDescription.of(
                name,
                List.of(),
                org.fuin.porelo.wire.adapter.AdapterDescription.Service.of(
                        EcosystemContracts.BUILD_TOOL,
                        List.of("basic", "header"),
                        "detect",
                        "configure"));
    }

    /** A separately started plugin main whose reported name the test controls. */
    public static final class FakePlugin {
        /**
         * Describes the fake plugin.
         *
         * @param arguments The mode and name to report.
         */
        public static void main(final String[] arguments) throws InterruptedException {
            if ("silent".equals(arguments[1])) {
                Thread.sleep(java.time.Duration.ofSeconds(30));
            }
            if (!"describe".equals(arguments[0])) {
                throw new IllegalArgumentException("expected describe");
            }
            System.out.println(Json.write(description(arguments[1]).asMap()));
        }
    }
}
