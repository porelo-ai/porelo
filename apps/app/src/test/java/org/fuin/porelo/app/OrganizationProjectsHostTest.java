package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.model.OrganizationProjects;
import org.fuin.porelo.core.project.Builds;
import org.fuin.porelo.wire.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** What a host's file says it carries of a project. */
class OrganizationProjectsHostTest {

    @TempDir Path dir;

    private OrganizationProjects projects() throws IOException {
        Files.createDirectories(dir.resolve("hosted"));
        return new OrganizationProjects(dir.resolve("placed"), dir.resolve("hosted"));
    }

    private void hostFile(final Map<String, Object> more) throws IOException {
        final Map<String, Object> file = new LinkedHashMap<>();
        file.put("project", "demo");
        file.put("revision", "the-organizations");
        file.put("address", "git@forge.example.org:acme/demo.git");
        file.put("signing_keys", List.of());
        file.put("host", "build");
        file.putAll(more);
        Files.writeString(dir.resolve("hosted/demo.json"), Json.write(file));
    }

    @Test
    void aHostCarryingSomeRepositoriesNamesThem() throws IOException {
        final OrganizationProjects projects = projects();
        hostFile(Map.of("repositories", List.of("api", "web")));

        assertThat(projects.host("demo"))
                .isNotNull()
                .extracting(OrganizationProjects.Placed::repositories)
                .isEqualTo(List.of("api", "web"));
    }

    @Test
    void aHostFileFromBeforeNamesNoneAndSoCarriesTheWholeProject() throws IOException {
        final OrganizationProjects projects = projects();
        hostFile(Map.of());

        assertThat(projects.host("demo"))
                .isNotNull()
                .extracting(OrganizationProjects.Placed::repositories)
                .isEqualTo(List.of());
    }

    @Test
    void aNameNoRepositoryCanHaveDoesNotRead() throws IOException {
        final OrganizationProjects projects = projects();
        hostFile(Map.of("repositories", List.of("../other")));

        assertThatThrownBy(() -> projects.host("demo"))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("no repository can be called");
    }

    @Test
    void theBuildsAHostWritesNameNoCredentialAndReadAsSuch() throws IOException {
        final OrganizationProjects projects = projects();
        hostFile(
                Map.of(
                        "builds",
                        Map.of(
                                "adapter",
                                "forgejo",
                                "address",
                                "http://127.0.0.1:3000/",
                                "api",
                                "http://127.0.0.1:3000/api/v1",
                                "logs",
                                "failure")));

        assertThat(projects.host("demo"))
                .isNotNull()
                .extracting(OrganizationProjects.Placed::builds)
                .isEqualTo(
                        new Builds(
                                "forgejo",
                                "http://127.0.0.1:3000/",
                                "http://127.0.0.1:3000/api/v1",
                                Builds.FAILURE,
                                null));
    }

    @Test
    void theHostsBuildsReachThePlacedProjectWithTheSameDefaultsAsTheProjectFile()
            throws IOException {
        // Losing the host's forge or credential breaks the contract the host writes for a start.
        final OrganizationProjects projects = projects();
        projects.write(
                new OrganizationProjects.Placed(
                        "demo",
                        "placed-revision",
                        "https://central.example/demo.git",
                        null,
                        List.of(),
                        null,
                        null,
                        null));
        hostFile(
                Map.of(
                        "builds",
                        Map.of(
                                "adapter",
                                "host-forge",
                                "address",
                                "https://forge.example/",
                                "credential",
                                "host-builds")));

        assertThat(projects.find("demo"))
                .as("joining the placed record must retain the host's builds configuration")
                .isNotNull()
                .extracting(OrganizationProjects.Placed::builds)
                .isEqualTo(
                        new Builds(
                                "host-forge",
                                "https://forge.example/",
                                "",
                                Builds.FAILURE,
                                "host-builds"));
    }

    @Test
    void aHostFileWithoutBuildsGrantsNoBuildsAccess() throws IOException {
        final OrganizationProjects projects = projects();
        hostFile(Map.of());

        assertThat(projects.host("demo"))
                .as("an older host file must start no new forge access")
                .isNotNull()
                .extracting(OrganizationProjects.Placed::builds)
                .isNull();
    }

    @Test
    void buildsSurviveWritingAndReadingThePlacedRecord() throws IOException {
        final OrganizationProjects projects = projects();
        final Builds builds =
                new Builds(
                        "host-forge",
                        "https://forge.example/",
                        "https://forge.example/api",
                        Builds.ALL,
                        "host-builds");
        projects.write(
                new OrganizationProjects.Placed(
                        "demo",
                        "revision",
                        "https://central.example/demo.git",
                        null,
                        List.of(),
                        null,
                        null,
                        null,
                        List.of(),
                        builds));

        assertThat(projects.find("demo"))
                .as("writing the record must not discard the host's builds configuration")
                .isNotNull()
                .extracting(OrganizationProjects.Placed::builds)
                .isEqualTo(builds);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "[]",
                "{\"adapter\":\"../reader\",\"address\":\"https://forge.example/\",\"credential\":\"builds\"}",
                "{\"adapter\":\"host-forge\",\"address\":\"https://forge.example/\",\"credential\":\" \"}",
                "{\"adapter\":\"host-forge\",\"address\":\"https://forge.example/\",\"credential\":42}",
                "{\"adapter\":\"host-forge\",\"address\":\"https://forge.example/\",\"credential\":\"builds\",\"api\":false}",
                "{\"adapter\":\"host-forge\",\"address\":\"https://forge.example/\",\"credential\":\"builds\",\"api\":\"http://forge.example/api\"}",
                "{\"adapter\":\"host-forge\",\"address\":\"https://forge.example/\",\"credential\":\"builds\",\"api\":\"http://localhost:3000/api\"}",
                "{\"adapter\":\"host-forge\",\"address\":\"https://forge.example/\",\"credential\":\"builds\",\"api\":\"https:forge.example\"}",
                "{\"adapter\":\"host-forge\",\"address\":\"https://forge.example/\",\"credential\":\"builds\",\"api\":\"http://user@127.0.0.1/api\"}",
                "{\"adapter\":\"host-forge\",\"address\":\"https://forge.example/\",\"credential\":\"builds\",\"logs\":\"none\"}",
                "{\"adapter\":\"host-forge\",\"address\":\"https://forge.example/\",\"credential\":\"builds\",\"logs\":false}",
                "{\"adapter\":\"host-forge\",\"address\":\"https://forge.example/\",\"credential\":\"builds\",\"unknown\":true}",
                "{\"forge\":\"host-forge\",\"credential\":\"builds\"}",
                "{\"adapter\":\"host-forge\",\"address\":\"https://forge.example\"}",
                "{\"adapter\":\"host-forge\",\"address\":\"https://forge.example/\",\"credential\":\"Not An Id\"}"
            })
    void aHostCannotBypassTheBuildsValidationWithItsFile(String builds) throws IOException {
        // An unchecked reader name or API could execute another program or expose a forge token.
        final OrganizationProjects projects = projects();
        hostFile(Map.of("builds", Json.parse(builds)));

        assertThatThrownBy(() -> projects.host("demo"))
                .as("an invalid builds block must be refused, rather than ignored: %s", builds)
                .isInstanceOf(IOException.class)
                .hasMessageContaining("demo.json");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "https://forge.example/api",
                "http://127.0.0.1:3000/api",
                "http://[::1]:3000/api"
            })
    void aHostCanReadBuildsOverHttpsOrLiteralLoopbackHttp(String api) throws IOException {
        final OrganizationProjects projects = projects();
        // The API is at the instance's own host, which is the only host a token is sent to.
        final java.net.URI uri = java.net.URI.create(api);
        final String address = uri.getScheme() + "://" + uri.getRawAuthority() + "/";
        hostFile(
                Map.of(
                        "builds",
                        Map.of(
                                "adapter",
                                "host-forge",
                                "address",
                                address,
                                "credential",
                                "builds",
                                "api",
                                api)));

        assertThat(projects.host("demo"))
                .as("a permitted API must reach the helper without being replaced")
                .isNotNull()
                .extracting(OrganizationProjects.Placed::builds)
                .isEqualTo(new Builds("host-forge", address, api, Builds.FAILURE, "builds"));
    }

    @Test
    void aHostCarriesItsOwnRepositoryAndThoseItNamesWithACentralAddress() throws IOException {
        // What a task that reads the whole project reads on a host, and what it never tries.
        final OrganizationProjects projects = projects();
        hostFile(Map.of("repositories", List.of("api", "docs")));
        final OrganizationProjects.Placed host =
                java.util.Objects.requireNonNull(projects.host("demo"));
        final org.fuin.porelo.core.project.Project project = project();

        assertThat(
                        project.allRepositories().stream()
                                .filter(each -> host.carries(project, each))
                                .map(org.fuin.porelo.core.project.Repository::name)
                                .toList())
                .as("its own, and of those it names only one with a copy on its forge")
                .containsExactly("demo", "api");
    }

    @Test
    void aHostNamingNoneCarriesEveryRepositoryWithACentralAddress() throws IOException {
        final OrganizationProjects projects = projects();
        hostFile(Map.of());
        final OrganizationProjects.Placed host =
                java.util.Objects.requireNonNull(projects.host("demo"));
        final org.fuin.porelo.core.project.Project project = project();

        assertThat(
                        project.allRepositories().stream()
                                .filter(each -> host.carries(project, each))
                                .map(org.fuin.porelo.core.project.Repository::name)
                                .toList())
                .containsExactly("demo", "api", "web");
    }

    /** Four rows: three with a central address, one without, which no forge keeps a copy of. */
    private static org.fuin.porelo.core.project.Project project() {
        return org.fuin.porelo.core.project.ProjectReader.read(
                        new java.io.StringReader(
                                """
                                project:
                                  name: demo
                                  security_class: guarded
                                image:
                                  from: ubuntu:24.04
                                """),
                        "test")
                .withRepositories(
                        List.of(
                                row("api", "git@central.example:acme/api.git"),
                                row("web", "git@central.example:acme/web.git"),
                                row("docs", null)));
    }

    private static org.fuin.porelo.core.project.Repository row(
            final String name, final @org.jspecify.annotations.Nullable String central) {
        return new org.fuin.porelo.core.project.Repository(
                name,
                "git@upstream.example:acme/" + name + ".git",
                "",
                List.of(),
                null,
                null,
                null,
                org.fuin.porelo.core.project.Repository.REVIEW_REQUIRED,
                central);
    }
}
