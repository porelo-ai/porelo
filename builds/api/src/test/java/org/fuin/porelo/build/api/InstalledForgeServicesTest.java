package org.fuin.porelo.build.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The directory and administration clients, against an adapter started as an executable. */
class InstalledForgeServicesTest {

    private static final String API = "https://forge.example/";

    private static final ForgeAccess TOKEN = new ForgeAccess(API, "marker");

    private static final String REPOSITORY = "https://forge.example/o/r";

    @TempDir Path directory;

    @Test
    void theDirectoryAnswersEachFunctionAsTheAdapterSaid() throws IOException {
        try (InstalledDirectoryReader reader = directoryReader()) {
            assertThat(reader.profile(new OptionalAccess(API, null), "octo"))
                    .isEqualTo(new PersonProfile("octo", "Octo", null));
            assertThat(
                            reader.keys(
                                    new OptionalAccess(API, null),
                                    "octo",
                                    DirectoryReader.KeyKind.SIGNING))
                    .containsExactly("ssh-ed25519 AAAAsigning");
            assertThat(reader.membership(TOKEN, "org", null)).isEqualTo(DirectoryReader.Role.OWNER);
            assertThat(reader.membership(TOKEN, "org", "other"))
                    .isEqualTo(DirectoryReader.Role.NONE);
            assertThat(reader.reach(TOKEN, "org", "r"))
                    .extracting(TokenReach::state)
                    .containsExactly(
                            TokenReach.State.READY,
                            TokenReach.State.READY,
                            TokenReach.State.READY,
                            TokenReach.State.MISSING);
            assertThat(reader.repositories(TOKEN, "org", null).cursor()).isEqualTo("next");
            assertThat(reader.repositories(TOKEN, "org", "next").repositories())
                    .containsExactly(new Repository("two", "https://forge.example/o/two"));
            assertThat(reader.installation(TOKEN)).isTrue();
            assertThat(reader.revision(TOKEN, REPOSITORY)).isEqualTo("a".repeat(40));
        }
    }

    @Test
    void anEmptyRepositoryHasNoRevisionAndAnUnreadableOneIsRefused() throws IOException {
        try (InstalledDirectoryReader reader = directoryReader()) {
            assertThat(reader.revision(TOKEN, REPOSITORY + "/empty")).isNull();
            assertThatThrownBy(() -> reader.revision(TOKEN, REPOSITORY + "/hidden"))
                    .isInstanceOfSatisfying(
                            ForgeDirectoryRefused.class,
                            refused ->
                                    assertThat(refused.reason())
                                            .isEqualTo(
                                                    ForgeDirectoryRefused.Reason
                                                            .NO_SUCH_REPOSITORY));
        }
    }

    @Test
    void anUnknownLoginIsNoSuchAccountAndAWrongTokenIsRefused() throws IOException {
        try (InstalledDirectoryReader reader = directoryReader()) {
            assertThatThrownBy(
                            () ->
                                    reader.keys(
                                            new OptionalAccess(API, null),
                                            "ghost",
                                            DirectoryReader.KeyKind.AUTHENTICATION))
                    .isInstanceOfSatisfying(
                            ForgeDirectoryRefused.class,
                            refused ->
                                    assertThat(refused.reason())
                                            .isEqualTo(
                                                    ForgeDirectoryRefused.Reason.NO_SUCH_ACCOUNT));
            assertThatThrownBy(() -> reader.membership(new ForgeAccess(API, "wrong"), "org", null))
                    .isInstanceOfSatisfying(
                            ForgeDirectoryRefused.class,
                            refused ->
                                    assertThat(refused.reason())
                                            .isEqualTo(
                                                    ForgeDirectoryRefused.Reason
                                                            .CREDENTIAL_REFUSED));
        }
    }

    @Test
    void aKindTheForgeListsNoneOfIsAFunctionNotSupportedNamingIt() throws IOException {
        try (InstalledDirectoryReader reader = directoryReader()) {
            assertThatThrownBy(
                            () ->
                                    reader.keys(
                                            new OptionalAccess(API, null),
                                            "nosigning",
                                            DirectoryReader.KeyKind.SIGNING))
                    .isInstanceOfSatisfying(
                            FunctionNotSupported.class,
                            ex -> assertThat(ex.function()).isEqualTo("keys:signing"));
        }
    }

    @Test
    void theTokenIsInNoArgumentVectorNoMessageAndNoLogLine() throws IOException {
        final Path log = directory.resolve("calls.log");
        try (InstalledDirectoryReader reader = directoryReader(log)) {
            assertThatThrownBy(() -> reader.profile(new OptionalAccess(API, "marker"), "leak"))
                    .as("an adapter's own failure is told without the lent token")
                    .isInstanceOf(BuildReaderException.class)
                    .satisfies(
                            ex ->
                                    assertThat(String.valueOf(ex.getMessage()))
                                            .doesNotContain("marker"));
            reader.membership(TOKEN, "org", null);
        }
        assertThat(
                        InstalledBuildReader.command(
                                directory.resolve("adapter"),
                                directory.resolve("d.sock"),
                                LimitFactors.DEFAULT))
                .as("the argument vector of the adapter's process")
                .noneMatch(argument -> argument.contains("marker"));
        assertThat(Files.readString(log)).as("the adapter's own call log").doesNotContain("marker");
    }

    @Test
    void anAdapterOfAnotherForgeIsRefusedBeforeAnythingIsAsked() throws IOException {
        assertThatThrownBy(
                        () ->
                                new InstalledDirectoryReader(
                                        "other",
                                        Catalogs.of(java(FakeForgeReader.class, null), "other"),
                                        directory.resolve("o.sock")))
                .isInstanceOf(BuildReaderException.class);
    }

    // Harm: an administration call, which writes, is sent to an adapter of another forge.
    @Test
    void anAdminWriterOfAnAdapterThatServesAnotherForgeIsRefusedBeforeAnythingIsAsked()
            throws IOException {
        assertThatThrownBy(
                        () ->
                                new InstalledAdminWriter(
                                        "other",
                                        Catalogs.of(java(FakeForgeReader.class, null), "other"),
                                        directory.resolve("o.sock")))
                .isInstanceOf(BuildReaderException.class)
                .hasMessageContaining("The adapter other is refused")
                .hasMessageContaining("is the adapter 'fake'");
    }

    @Test
    void deployKeysAreListedAddedAndRemovedWithTheFlagAsGiven() throws IOException {
        final Path log = directory.resolve("calls.log");
        try (InstalledAdminWriter writer = adminWriter(log)) {
            assertThat(writer.deployKeys(TOKEN, REPOSITORY)).isEmpty();
            final DeployKeyAdded added =
                    writer.addDeployKey(TOKEN, REPOSITORY, "title", "ssh-ed25519 AAAA", true);
            assertThat(added).isEqualTo(new DeployKeyAdded("1", true));
            assertThat(writer.deployKeys(TOKEN, REPOSITORY))
                    .containsExactly(new DeployKey("1", "title", "ssh-ed25519 AAAA", true));
            writer.removeDeployKey(TOKEN, REPOSITORY, "1");
            assertThat(writer.deployKeys(TOKEN, REPOSITORY)).isEmpty();
        }
        assertThat(Files.readString(log))
                .contains("deploy-keys add " + REPOSITORY + " title readOnly=true");
    }

    @Test
    void aWriteWhoseOutcomeIsUnknownIsSentOnceAndTheListIsReadOnce() throws IOException {
        for (final String kind : List.of("unknown-applied", "unknown-lost")) {
            final Path log = directory.resolve(kind + ".log");
            final String repository = REPOSITORY + "/" + kind;
            try (InstalledAdminWriter writer = adminWriter(log)) {
                assertThatThrownBy(
                                () ->
                                        writer.addDeployKey(
                                                TOKEN,
                                                repository,
                                                "title",
                                                "ssh-ed25519 AAAA",
                                                true))
                        .isInstanceOfSatisfying(
                                ForgeAdminRefused.class,
                                refused ->
                                        assertThat(refused.reason())
                                                .isEqualTo(
                                                        ForgeAdminRefused.Reason
                                                                .WRITE_OUTCOME_UNKNOWN));
                final List<DeployKey> read = writer.deployKeys(TOKEN, repository);
                assertThat(read.size())
                        .as(kind + ": what the list shows")
                        .isEqualTo(kind.endsWith("applied") ? 1 : 0);
            }
            assertThat(Files.readAllLines(log))
                    .as(kind + ": one write sent, one list read")
                    .hasSize(2);
        }
    }

    @Test
    void aWrongTokenIsRefusedAndNothingIsWritten() throws IOException {
        try (InstalledAdminWriter writer = adminWriter(directory.resolve("c.log"))) {
            assertThatThrownBy(
                            () ->
                                    writer.removeDeployKey(
                                            new ForgeAccess(API, "wrong"), REPOSITORY, "1"))
                    .isInstanceOfSatisfying(
                            ForgeAdminRefused.class,
                            refused ->
                                    assertThat(refused.reason())
                                            .isEqualTo(
                                                    ForgeAdminRefused.Reason.CREDENTIAL_REFUSED));
        }
    }

    private InstalledDirectoryReader directoryReader() throws IOException {
        return directoryReader(directory.resolve("d.log"));
    }

    private InstalledDirectoryReader directoryReader(final Path log) throws IOException {
        return new InstalledDirectoryReader(
                "fake",
                Catalogs.of(java(FakeForgeReader.class, log), "fake"),
                directory.resolve("d.sock"));
    }

    private InstalledAdminWriter adminWriter(final Path log) throws IOException {
        return new InstalledAdminWriter(
                "fake",
                Catalogs.of(java(FakeForgeReader.class, log), "fake"),
                directory.resolve("a.sock"));
    }

    private Path java(final Class<?> main, final Path log) throws IOException {
        final Path file = directory.resolve("adapter-" + System.nanoTime());
        Files.writeString(
                file,
                "#!/bin/sh\n"
                        + (log == null ? "" : FakeForgeReader.LOG + "='" + log + "' ")
                        + "exec '"
                        + Path.of(System.getProperty("java.home"), "bin", "java")
                        + "' -cp '"
                        + System.getProperty("java.class.path")
                        + "' '"
                        + main.getName()
                        + "' \"$@\"\n");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
        return file;
    }
}
