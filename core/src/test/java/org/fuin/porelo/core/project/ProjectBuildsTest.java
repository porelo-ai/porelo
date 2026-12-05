package org.fuin.porelo.core.project;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.StringReader;
import org.junit.jupiter.api.Test;

class ProjectBuildsTest {

    private static final String ONLINE =
            """
            project:
              name: "uc"
              security_class: "%s"
              upstream: "git@github.com:example/uc.git"
            image:
              from: "ubuntu:24.04"
            """;

    private static Project read(final String securityClass, final String builds) {
        return ProjectReader.read(
                new StringReader(ONLINE.formatted(securityClass) + builds), "test.yml");
    }

    @Test
    void anOnlineProjectNamesItsAdapterAndTheInstanceItsBuildsAreReadAt() {
        final Builds builds =
                read(
                                "online",
                                """
                builds:
                  adapter: "github"
                  address: "https://github.com/"
                """)
                        .builds();

        assertThat(builds)
                .isEqualTo(new Builds("github", "https://github.com/", "", Builds.FAILURE, null));
    }

    @Test
    void aCredentialIsAnIdAndOptional() {
        assertThat(
                        read(
                                        "online",
                                        "builds:\n  adapter: \"github\"\n  address:"
                                                + " \"https://github.com/\"\n  credential:"
                                                + " \"github-actions\"\n")
                                .builds()
                                .credential())
                .isEqualTo("github-actions");
        for (final String bad : new String[] {"Github Actions", "../x", "1abc", "a b"}) {
            assertThatThrownBy(
                            () ->
                                    read(
                                            "online",
                                            "builds:\n  adapter: \"github\"\n  address:"
                                                    + " \"https://github.com/\"\n  credential:"
                                                    + " \""
                                                    + bad
                                                    + "\"\n"))
                    .as("a credential that is no id: %s", bad)
                    .isInstanceOf(ProjectException.class)
                    .hasMessageContaining("'builds.credential' names a credential by its id");
        }
    }

    @Test
    void aFileStillNamingTheForgeIsRefusedByName() {
        assertThatThrownBy(
                        () -> read("online", "builds:\n  forge: \"github\"\n  credential: \"x\"\n"))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining(
                        "'builds.forge' is now 'builds.adapter' and 'builds.address'");
    }

    @Test
    void anAddressThatIsNoInstancesIsRefused() {
        for (final String bad :
                new String[] {
                    "https://github.com",
                    "https://github.com/path/",
                    "http://forge.example/",
                    "https://user@github.com/",
                    "github.com"
                }) {
            assertThatThrownBy(
                            () ->
                                    read(
                                            "online",
                                            "builds:\n  adapter: \"github\"\n  address: \""
                                                    + bad
                                                    + "\"\n"))
                    .as("an address that is no instance's: %s", bad)
                    .isInstanceOf(ProjectException.class)
                    .hasMessageContaining("'builds.address' must be the instance's");
        }
        assertThat(
                        read(
                                        "online",
                                        "builds:\n  adapter: \"forgejo\"\n  address:"
                                                + " \"http://127.0.0.1:3000/\"\n")
                                .builds()
                                .address())
                .as("http on the loopback")
                .isEqualTo("http://127.0.0.1:3000/");
    }

    @Test
    void aProjectWithoutTheSectionFollowsNoBuild() {
        assertThat(read("online", "").builds()).isNull();
    }

    @Test
    void guardedAndOfflineRefuseItBeforeATaskStarts() {
        for (final String securityClass : new String[] {"guarded", "offline"}) {
            assertThatThrownBy(
                            () ->
                                    read(
                                            securityClass,
                                            "builds:\n  adapter: \"github\"\n  address: \"https://github.com/\"\n"))
                    .as(securityClass)
                    .isInstanceOf(ProjectException.class)
                    .hasMessageContaining("online projects only");
        }
    }

    @Test
    void takesEveryLogWhenAskedAndNothingElse() {
        assertThat(
                        read(
                                        "online",
                                        "builds:\n  adapter: \"github\"\n  address: \"https://github.com/\"\n  logs: \"all\"\n")
                                .builds()
                                .logs())
                .isEqualTo(Builds.ALL);
        assertThatThrownBy(
                        () ->
                                read(
                                        "online",
                                        "builds:\n  adapter: \"github\"\n  address: \"https://github.com/\"\n  logs: \"some\"\n"))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("'builds.logs' is one of failure, all");
    }

    @Test
    void refusesToFollowBuildsWithoutFailedJobLogs() {
        // A task following its pushes needs the failed job's log to fix its work.
        assertThatThrownBy(
                        () ->
                                read(
                                        "online",
                                        """
                builds:
                  adapter: "github"
                  address: "https://github.com/"
                  logs: "none"
                """))
                .as("project build watches must retain failed job logs")
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("'builds.logs'")
                .hasMessageContaining("'builds.logs' is one of failure, all");
    }

    @Test
    void refusesAnAdapterThatIsNoNameAndAnUnsafeApi() {
        assertThatThrownBy(
                        () ->
                                read(
                                        "online",
                                        "builds:\n  adapter: \"../bin/sh\"\n  address: \"https://github.com/\"\n"))
                .as("an adapter name cannot escape the build reader directory")
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("must name an adapter");
        assertThatThrownBy(
                        () ->
                                read(
                                        "online",
                                        "builds:\n  adapter: \"github\"\n  address: \"https://github.com/\"\n  api: \"http://forge.example\"\n"))
                .as("a remote forge cannot receive its token over plain HTTP")
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("https://");
        assertThatThrownBy(() -> read("online", "builds:\n  adapter: \"github\"\n"))
                .as("a build watch needs the instance's address")
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("'builds.address'");
    }

    @Test
    void acceptsPlainHttpOnTheLoopbackOnly() {
        for (final String api :
                new String[] {
                    "http://127.0.0.1:3000/api/v1",
                    "http://[::1]:3000/api/v1",
                    "http://localhost:3000/api/v1",
                    "http://LOCALHOST:3000/api/v1"
                }) {
            assertThat(readBuildsApi(api).builds().api())
                    .as("a forge on this machine's loopback is accepted: %s", api)
                    .isEqualTo(api);
        }
        for (final String api :
                new String[] {
                    "http://forge.example/api/v1",
                    "http://localhost.example/api/v1",
                    "http://127.0.0.1@forge.example/api/v1",
                    "http://127.0.0.2/api/v1",
                    "http://user@127.0.0.1/api/v1",
                    "http://user@[::1]/api/v1",
                    "http://user@localhost/api/v1",
                    "http://@localhost/api/v1",
                    "http://localhost./api/v1",
                    "http://[0:0:0:0:0:0:0:1]/api/v1",
                    "http:///api/v1",
                    "ftp://localhost/api/v1"
                }) {
            assertThatThrownBy(() -> readBuildsApi(api))
                    .as(
                            "an API outside the permitted schemes and loopback forms is refused: %s",
                            api)
                    .isInstanceOf(ProjectException.class)
                    .hasMessageContaining("'builds.api'")
                    .hasMessageContaining("this machine's loopback");
        }
    }

    @Test
    void acceptsHttpsAndRefusesMalformedApiUris() {
        final String https = "https://forge.example/api/v1";
        assertThat(readBuildsApi(https).builds().api())
                .as("a remote forge keeps HTTPS support")
                .isEqualTo(https);
        for (final String api :
                new String[] {
                    "https://forge.example/api with spaces",
                    "http://[::1/api/v1",
                    "http://localhost/api/%zz",
                    "https:forge.example/api/v1",
                    "https:///api/v1"
                }) {
            assertThatThrownBy(() -> readBuildsApi(api))
                    .as("a malformed API URI is refused as a project error: %s", api)
                    .isInstanceOf(ProjectException.class)
                    .hasMessageContaining("'builds.api'")
                    .hasMessageContaining("this machine's loopback");
        }
    }

    @Test
    void anApiAtAnotherHostIsRefusedWhateverTheCredential() {
        final String api = "https://forge.example/api/v1";
        assertThatThrownBy(
                        () ->
                                read(
                                        "online",
                                        "builds:\n  adapter: github\n  address: https://github.com/\n  api: \""
                                                + api
                                                + "\"\n"))
                .as("the instance's token, chosen by the address's host, is not lent to another")
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("'builds.api' is at another host")
                .hasMessageNotContaining("vault entry")
                .hasMessageContaining("name the API at the address's host");
        assertThatThrownBy(
                        () ->
                                read(
                                        "online",
                                        "builds:\n  adapter: github\n  address: https://github.com/\n  api: \""
                                                + api
                                                + "\"\n  credential: gh\n"))
                .as("naming a credential does not send a token to another host")
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("'builds.api' is at another host");
        for (final String same :
                new String[] {"https://api.github.com/", "https://GITHUB.com/api/v3"}) {
            assertThat(
                            read(
                                            "online",
                                            "builds:\n  adapter: github\n  address: https://github.com/\n  api: \""
                                                    + same
                                                    + "\"\n")
                                    .builds()
                                    .api())
                    .as("the public forge's API host and the instance's own host are accepted")
                    .isEqualTo(same);
        }
    }

    private static Project readBuildsApi(final String api) {
        // The instance is at the API's own host, so only the API's form is judged.
        String address = "https://github.com/";
        try {
            final java.net.URI uri = java.net.URI.create(api);
            if (uri.getScheme() != null && uri.getRawAuthority() != null) {
                address = uri.getScheme() + "://" + uri.getRawAuthority() + "/";
            }
        } catch (final IllegalArgumentException ex) {
            // A malformed API is refused before the address matters.
        }
        return read(
                "online",
                """
                builds:
                  adapter: "github"
                  address: "%s"
                  api: "%s"
                  credential: "gh"
                """
                        .formatted(address, api));
    }
}
