package org.fuin.porelo.build.stub;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.build.api.Catalogs;
import org.fuin.porelo.build.api.DeployKey;
import org.fuin.porelo.build.api.DeployKeyAdded;
import org.fuin.porelo.build.api.DirectoryReader;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.ForgeAdminRefused;
import org.fuin.porelo.build.api.ForgeDirectoryRefused;
import org.fuin.porelo.build.api.InstalledAdminWriter;
import org.fuin.porelo.build.api.InstalledDirectoryReader;
import org.fuin.porelo.build.api.OptionalAccess;
import org.fuin.porelo.build.api.ReachablePage;
import org.fuin.porelo.build.api.ReachableRepository;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The stub's directory and administration answers, asked through the real clients. */
class StubForgeTest {

    private static final String API = "https://forge.example/";

    private static final String REPOSITORY = "https://forge.example/acme/app";

    private static final ForgeAccess ACCESS = new ForgeAccess(API, "marker");

    private static final String ANSWERS =
            """
            {"token": "marker",
             "directory": {
               "profiles": {"alice": {"login": "alice", "name": "Alice", "email": "alice@example.org"}},
               "keys": {"alice": {"authentication": ["ssh-ed25519 AAAAone"], "signing": ["ssh-ed25519 AAAAtwo"]},
                        "bob": {"authentication": ["ssh-ed25519 AAAAthree"]}},
               "roles": {"acme": {"alice": "owner", "*": "member"}},
               "repositories": {"acme": [{"name": "app", "originalUrl": "https://forge.example/acme/app"}]},
               "revisions": {"https://forge.example/acme/app": "%s", "https://forge.example/acme/empty": null},
               "reachable": [
                 {"fullName": "acme/app", "https": "https://forge.example/acme/app", "ssh": "git@forge.example:acme/app.git",
                  "defaultBranch": "main", "private": true, "push": true},
                 {"fullName": "acme/docs", "https": "https://forge.example/acme/docs", "private": false},
                 {"fullName": "Other/App-Two", "https": "https://forge.example/Other/App-Two",
                  "defaultBranch": "trunk", "private": false, "push": false}],
               "reachablePage": 1,
               "hostKeys": {"https://forge.example/": ["ssh-ed25519 AAAAhost"]},
               "installation": true},
             "deployKeys": {"https://forge.example/acme/app": [
               {"id": "7", "title": "t", "key": "ssh-ed25519 AAAAold", "readOnly": true}]}
            %s}
            """;

    @TempDir Path directory;

    @Test
    void theDirectoryAnswersFromTheAnswersAndRefusesWhatItDoesNotName() throws IOException {
        final Path answers = answers("");
        try (InstalledDirectoryReader reader =
                new InstalledDirectoryReader(
                        StubReader.FORGE,
                        Catalogs.of(stub(answers), StubReader.FORGE),
                        directory.resolve("d.sock"))) {
            assertThat(reader.hostKeys(API)).containsExactly("ssh-ed25519 AAAAhost");
            assertThat(reader.hostKeys("https://other.example/")).isEmpty();
            assertThat(reader.profile(new OptionalAccess(API, null), "alice").name())
                    .isEqualTo("Alice");
            assertThat(
                            reader.keys(
                                    new OptionalAccess(API, null),
                                    "alice",
                                    DirectoryReader.KeyKind.SIGNING))
                    .containsExactly("ssh-ed25519 AAAAtwo");
            assertThat(reader.membership(ACCESS, "acme", null))
                    .isEqualTo(DirectoryReader.Role.MEMBER);
            assertThat(reader.revision(ACCESS, "https://forge.example/acme/empty")).isNull();
            assertThat(reader.revision(ACCESS, REPOSITORY)).isEqualTo("c".repeat(40));
            assertThat(reader.repositories(ACCESS, "acme", null).repositories()).hasSize(1);
            assertThat(reader.installation(ACCESS)).isTrue();
            assertThatThrownBy(
                            () ->
                                    reader.keys(
                                            new OptionalAccess(API, null),
                                            "nobody",
                                            DirectoryReader.KeyKind.AUTHENTICATION))
                    .isInstanceOfSatisfying(
                            ForgeDirectoryRefused.class,
                            refused ->
                                    assertThat(refused.reason())
                                            .isEqualTo(
                                                    ForgeDirectoryRefused.Reason.NO_SUCH_ACCOUNT));
            assertThatThrownBy(
                            () ->
                                    reader.keys(
                                            new OptionalAccess(API, null),
                                            "bob",
                                            DirectoryReader.KeyKind.SIGNING))
                    .isInstanceOfSatisfying(
                            FunctionNotSupported.class,
                            ex -> assertThat(ex.function()).isEqualTo("keys:signing"));
            assertThatThrownBy(() -> reader.revision(ACCESS, "https://forge.example/acme/none"))
                    .isInstanceOf(ForgeDirectoryRefused.class);
            assertThatThrownBy(() -> reader.installation(new ForgeAccess(API, "other")))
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
    void aSearchIsAppliedPerPageSoAnEmptyPageStillNamesTheNext() throws IOException {
        final Path answers = answers("");
        try (InstalledDirectoryReader reader =
                new InstalledDirectoryReader(
                        StubReader.FORGE,
                        Catalogs.of(stub(answers), StubReader.FORGE),
                        directory.resolve("r.sock"))) {
            final ReachablePage first = reader.reachable(ACCESS, "APP", null);
            assertThat(first.repositories())
                    .containsExactly(
                            new ReachableRepository(
                                    "acme/app",
                                    REPOSITORY,
                                    "git@forge.example:acme/app.git",
                                    "main",
                                    true,
                                    Boolean.TRUE));
            final ReachablePage second = reader.reachable(ACCESS, "APP", first.cursor());
            assertThat(second.repositories()).as("no row of this page holds the search").isEmpty();
            assertThat(second.cursor()).as("an empty page does not end the listing").isNotNull();
            final ReachablePage third = reader.reachable(ACCESS, "APP", second.cursor());
            assertThat(third.repositories())
                    .extracting(ReachableRepository::fullName, ReachableRepository::push)
                    .containsExactly(
                            org.assertj.core.api.Assertions.tuple("Other/App-Two", Boolean.FALSE));
            assertThat(third.cursor()).isNull();
            assertThat(reader.reachable(ACCESS, "docs", first.cursor()).repositories())
                    .as("what the answers leave out is absent")
                    .containsExactly(
                            new ReachableRepository(
                                    "acme/docs",
                                    "https://forge.example/acme/docs",
                                    null,
                                    null,
                                    false,
                                    null));
            assertThatThrownBy(() -> reader.reachable(ACCESS, null, "99"))
                    .as("a cursor this listing did not give")
                    .isInstanceOf(BuildReaderException.class);
        }
    }

    @Test
    void deployKeyWritesAreRecordedOnceAndShowInTheNextList() throws IOException {
        final Path answers = answers("");
        try (InstalledAdminWriter writer =
                new InstalledAdminWriter(
                        StubReader.FORGE,
                        Catalogs.of(stub(answers), StubReader.FORGE),
                        directory.resolve("a.sock"))) {
            assertThat(writer.deployKeys(ACCESS, REPOSITORY))
                    .containsExactly(new DeployKey("7", "t", "ssh-ed25519 AAAAold", true));
            final DeployKeyAdded added =
                    writer.addDeployKey(ACCESS, REPOSITORY, "host", "ssh-ed25519 AAAAnew", true);
            assertThat(added.added()).isTrue();
            writer.removeDeployKey(ACCESS, REPOSITORY, "7");
            assertThat(writer.deployKeys(ACCESS, REPOSITORY))
                    .containsExactly(
                            new DeployKey(added.id(), "host", "ssh-ed25519 AAAAnew", true));
        }
        assertThat(Files.readAllLines(directory.resolve(StubForge.WRITES)))
                .as("one line per write, never the token")
                .hasSize(2)
                .noneMatch(line -> line.contains("marker"));
    }

    @Test
    void aWriteTheAnswersCallUnknownIsRecordedOnceAndShowsAsMadeOrNot() throws IOException {
        for (final String how : List.of("applied", "lost")) {
            final Path answers = answers(", \"writeOutcomeUnknown\": \"" + how + "\"");
            Files.deleteIfExists(directory.resolve(StubForge.WRITES));
            try (InstalledAdminWriter writer =
                    new InstalledAdminWriter(
                            StubReader.FORGE,
                            Catalogs.of(stub(answers), StubReader.FORGE),
                            directory.resolve(how + ".sock"))) {
                assertThatThrownBy(
                                () ->
                                        writer.addDeployKey(
                                                ACCESS,
                                                REPOSITORY,
                                                "host",
                                                "ssh-ed25519 AAAAnew",
                                                true))
                        .isInstanceOfSatisfying(
                                ForgeAdminRefused.class,
                                refused ->
                                        assertThat(refused.reason())
                                                .isEqualTo(
                                                        ForgeAdminRefused.Reason
                                                                .WRITE_OUTCOME_UNKNOWN));
                assertThat(writer.deployKeys(ACCESS, REPOSITORY))
                        .as(how)
                        .hasSize(how.equals("applied") ? 2 : 1);
            }
            assertThat(Files.readAllLines(directory.resolve(StubForge.WRITES))).hasSize(1);
        }
    }

    @Test
    void theStubDescribesTheDirectoryAndAdministrationFunctionsItServes() throws IOException {
        final var description = new StubReader(answers("")).describe();
        assertThat(description.service("directory").orElseThrow().functions())
                .containsExactlyInAnyOrderElementsOf(StubForge.DIRECTORY_FUNCTIONS);
        assertThat(description.service("admin").orElseThrow().functions())
                .containsExactlyInAnyOrder("repository-create", "deploy-keys");
    }

    private Path answers(final String more) throws IOException {
        return Files.writeString(
                directory.resolve("answers.json"),
                ANSWERS.formatted("c".repeat(40), more),
                StandardCharsets.UTF_8);
    }

    private Path stub(final Path answers) throws IOException {
        final Path file = directory.resolve(StubReader.FORGE);
        Files.writeString(
                file,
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
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
        return file;
    }
}
