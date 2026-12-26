package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Map;
import org.fuin.porelo.app.account.ReviewLendingAt;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.InstalledAdminWriter;
import org.fuin.porelo.build.api.InstalledBuildReader;
import org.fuin.porelo.build.api.InstalledDirectoryReader;
import org.fuin.porelo.build.api.Lending;
import org.fuin.porelo.build.api.LendingRefused;
import org.fuin.porelo.build.api.OptionalAccess;
import org.fuin.porelo.build.api.Target;
import org.fuin.porelo.build.stub.StubReader;
import org.fuin.porelo.core.feature.FeatureLocks;
import org.fuin.porelo.testing.Adapters;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.RootOwnedFile;
import org.fuin.porelo.wire.adapter.AdapterDirectory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The host's own check combined with the real build, directory and admin readers. Harm guarded: a
 * person's forge token sent to another account's listener on this machine.
 */
class HostForgeReaderLendingTest {

    private static final String API = "http://127.0.0.1:3000";

    @TempDir Path directory;

    private Path conf;

    private FeatureLocks locks;

    private AdapterDirectory catalog;

    @BeforeEach
    void installedForgeAndAdapter() throws IOException {
        conf = Files.writeString(directory.resolve("forge.conf"), "git_port=3000\n");
        final Path features = Files.createDirectory(directory.resolve("features"));
        Files.createFile(features.resolve("forge.lock"));
        Files.createDirectory(features.resolve("forge.d"));
        locks = FeatureLocks.at(features);
        final Path answers =
                Files.writeString(
                        directory.resolve("answers.json"),
                        """
                        {"token": "marker",
                         "heads": {"main": "%s"},
                         "directory": {"profiles": {"octo": {"login": "octo"}}},
                         "deployKeys": {"http://127.0.0.1:3000/o/r": []}}
                        """
                                .formatted("a".repeat(40)),
                        StandardCharsets.UTF_8);
        final Path executable =
                Files.writeString(
                        directory.resolve(StubReader.FORGE),
                        "#!/bin/sh\n"
                                + StubReader.ANSWERS
                                + "='"
                                + answers
                                + "' exec '"
                                + Path.of(System.getProperty("java.home"), "bin", "java")
                                + "' -Xmx256m -cp '"
                                + System.getProperty("java.class.path")
                                + "' '"
                                + StubReader.class.getName()
                                + "' \"$@\"\n");
        Files.setPosixFilePermissions(executable, PosixFilePermissions.fromString("rwx------"));
        catalog = Adapters.catalogOf(executable, StubReader.FORGE);
    }

    private void ask(final String service, final Lending lending, final String api) {
        final Path socket = directory.resolve("r.sock");
        final LimitFactors limits = LimitFactors.DEFAULT;
        switch (service) {
            case "build" -> {
                try (InstalledBuildReader reader =
                        new InstalledBuildReader(
                                StubReader.FORGE, catalog, socket, limits, lending)) {
                    reader.head(new Target(api + "/o/r.git", api, "marker"), "main");
                }
            }
            case "directory" -> {
                try (InstalledDirectoryReader reader =
                        new InstalledDirectoryReader(
                                StubReader.FORGE, catalog, socket, limits, lending)) {
                    reader.profile(new OptionalAccess(api, "marker"), "octo");
                }
            }
            default -> {
                try (InstalledAdminWriter writer =
                        new InstalledAdminWriter(
                                StubReader.FORGE, catalog, socket, limits, lending)) {
                    writer.deployKeys(new ForgeAccess(api, "marker"), API + "/o/r");
                }
            }
        }
    }

    private void refused(final String service, final Lending lending, final String api, int code)
            throws Exception {
        assertThatThrownBy(() -> ask(service, lending, api))
                .as(service)
                .isInstanceOfSatisfying(
                        LendingRefused.class,
                        refused -> assertThat(refused.exitCode()).isEqualTo(code));
    }

    @ParameterizedTest
    @ValueSource(strings = {"build", "directory", "admin"})
    void theForgeAtItsOwnPortIsAskedAndLetGo(final String service) throws Exception {
        ask(service, lending(HostForgeReaderLendingTest::roots), API);

        final FeatureLocks.TakeOutcome after = locks.take("forge");
        assertThat(after).as("the forge after the call").isInstanceOf(FeatureLocks.Taken.class);
        ((FeatureLocks.Taken) after).lock().close();
    }

    @ParameterizedTest
    @ValueSource(strings = {"build", "directory", "admin"})
    void anotherPortAMissingFileAndOneThatIsNotRootsAreRefused(final String service)
            throws Exception {
        refused(service, lending(HostForgeReaderLendingTest::roots), "http://127.0.0.1:3001", 77);
        refused(
                service,
                lending(path -> Map.of("uid", 1000, "mode", roots(path).get("mode"))),
                API,
                77);
        Files.delete(conf);
        refused(service, lending(HostForgeReaderLendingTest::roots), API, 77);
    }

    @ParameterizedTest
    @ValueSource(strings = {"build", "directory", "admin"})
    void aRemovalInProgressIsRefusedAsOneToTryAgain(final String service) throws Exception {
        final FeatureLocks.Taken removal = (FeatureLocks.Taken) locks.take("forge");
        try (AutoCloseable held = removal.lock()) {
            refused(service, lending(HostForgeReaderLendingTest::roots), API, 75);
        }
    }

    private Lending lending(final RootOwnedFile.Attributes attributes) {
        return ReviewLendingAt.files(conf, locks, attributes);
    }

    private static Map<String, Object> roots(final Path path) throws IOException {
        final int type =
                ((Number) Files.getAttribute(path, "unix:mode", LinkOption.NOFOLLOW_LINKS))
                                .intValue()
                        & 0170000;
        return Map.of("uid", 0, "mode", type | (type == 0040000 ? 0755 : 0644));
    }
}
