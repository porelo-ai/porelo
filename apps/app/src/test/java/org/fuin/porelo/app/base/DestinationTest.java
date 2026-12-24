package org.fuin.porelo.app.base;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.agent.api.ProviderDefinition;
import org.fuin.porelo.agent.api.ProviderDirectory;
import org.fuin.porelo.agent.api.RefusedDeclaration;
import org.fuin.porelo.app.testsupport.PackagedFiles;
import org.fuin.porelo.supervisor.UnixUpstream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests for {@link Destination}: a service a credential is for that is not a model provider. */
class DestinationTest {

    private static final String SEARCH =
            """
            name: brave-search
            label: Brave Search
            upstream: https://api.search.brave.com
            auth_header: X-Subscription-Token
            """;

    @Test
    void readsWhereTheServiceIsAndWhereItsKeyGoes() {
        final Destination search = Destination.parse(SEARCH);

        assertThat(search.name()).isEqualTo("brave-search");
        assertThat(search.host()).isEqualTo("api.search.brave.com");
        assertThat(search.authHeader()).isEqualTo("X-Subscription-Token");
        assertThat(search.authPrefix()).isEmpty();
        assertThat(search.authQuery()).isNull();
    }

    @Test
    void aKeyMayGoInTheUrlInstead() {
        final Destination maps =
                Destination.parse(
                        """
                name: maps
                upstream: https://maps.example.com
                auth_query: key
                """);

        assertThat(maps.authQuery()).isEqualTo("key");
    }

    /** Harm: a server is sent a key it takes none of, or a key goes to one that is not read. */
    @Test
    void anMcpServerSaysItsKindAndMayTakeNoKey() {
        final Destination open =
                Destination.parse("name: docs\nkind: mcp\nupstream: https://mcp.example/mcp\n");
        final Destination keyed =
                Destination.parse(
                        "name: search\nkind: mcp\nupstream: https://mcp.example/mcp\n"
                                + "auth_header: Authorization\nauth_prefix: \"Bearer \"\n");
        final Destination other =
                Destination.parse("name: forge\nupstream: https://forge.example\n");

        assertThat(open.mcp()).isTrue();
        assertThat(open.takesKey()).isFalse();
        assertThat(keyed.takesKey()).isTrue();
        assertThat(other.mcp()).isFalse();
        assertThat(other.takesKey()).as("another service always does").isTrue();
        assertThat(Destination.parse(open.yaml())).isEqualTo(open);
        assertThat(Destination.parse(keyed.yaml())).isEqualTo(keyed);
        assertThatThrownBy(
                        () ->
                                Destination.parse(
                                        "name: a\nkind: stdio\nupstream: https://mcp.example\n"))
                .hasMessageContaining("'kind'");
        assertThatThrownBy(
                        () ->
                                Destination.parse(
                                        "name: a\nkind: mcp\nupstream: https://mcp.example\n"
                                                + "auth_prefix: \"Bearer \"\n"))
                .hasMessageContaining("auth_header");
    }

    @Test
    void aNameUnderTheWrongKeyIsSaidWithItsKey(@TempDir Path dataHome) throws IOException {
        Destination.write(
                dataHome,
                Destination.parse("name: docs\nkind: mcp\nupstream: https://mcp.example/mcp\n"));
        Destination.write(
                dataHome, Destination.parse("name: forge\nupstream: https://forge.example\n"));
        final Destination.Found found = Destination.found(dataHome);
        final var providers =
                new org.fuin.porelo.agent.api.ProviderDirectory.Found(
                        java.util.Map.of(), java.util.List.of());

        assertThat(found.misplaced(java.util.Map.of("a", "docs"), java.util.Map.of(), providers))
                .contains("'credentials.a'", "'mcp_servers'");
        assertThat(found.misplaced(java.util.Map.of(), java.util.Map.of("b", "forge"), providers))
                .contains("'mcp_servers.b'", "no MCP server");
        assertThat(
                        found.misplaced(
                                java.util.Map.of("a", "forge"),
                                java.util.Map.of("b", "docs", "c", "unknown"),
                                providers))
                .isNull();
    }

    @Test
    void refusesAServiceReachedInTheClear() {
        assertThatThrownBy(
                        () -> Destination.parse("name: plain\nupstream: http://api.example.com\n"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("over https");
    }

    @Test
    void findsTheUsersOwnBeforeThePackagedOnesAndSkipsWhatItCannotRead(@TempDir Path dataHome)
            throws IOException {
        Files.createDirectories(dataHome.resolve("destinations"));
        Files.writeString(dataHome.resolve("destinations/brave.yaml"), SEARCH);
        Files.writeString(dataHome.resolve("destinations/broken.yaml"), "name: [");

        assertThat(Destination.found(dataHome).inForce()).containsOnlyKeys("brave-search");
    }

    @Test
    void aProviderIsADestinationToo() {
        final ProviderDefinition providerA =
                new ProviderDefinition(
                        "provider-a",
                        "Provider A",
                        "https://api.provider-a.com",
                        Map.of("dialect-a", ""),
                        Map.of("_default", "x-api-key"),
                        Map.of("_default", ""),
                        Map.of(),
                        Map.of());

        final Destination.Found none = new Destination.Found(List.of(), List.of());
        final ProviderDirectory.Found providers =
                new ProviderDirectory.Found(Map.of("provider-a", providerA), List.of());

        final Destination resolved = none.resolve("provider-a", providers, null);

        assertThat(resolved).isNotNull();
        assertThat(resolved.authHeader()).isEqualTo("x-api-key");
        assertThat(none.resolve("nobody", providers, null)).isNull();
    }

    @Test
    void anEndpointOnThisHostIsASocketInTheRuntimeDirectory(@TempDir Path dir) {
        final Path runtime = dir.resolve("porelo");
        final Destination mcp =
                Destination.parse(
                        "name: porelo-mcp\nupstream: unix:"
                                + runtime
                                + "/mcp/task-1.sock\nauth_prefix: \"Bearer \"\n");

        assertThat(mcp.socket()).isEqualTo(runtime.resolve("mcp/task-1.sock"));
        assertThat(mcp.host()).isEqualTo(runtime.resolve("mcp/task-1.sock").toString());
        assertThat(mcp.reachableUnder(runtime)).isSameAs(mcp);
        assertThat(Destination.parse(mcp.yaml())).isEqualTo(mcp);
        assertThat(Destination.parse(SEARCH).socket()).isNull();
    }

    @Test
    void refusesASocketByItsFormWhereverItIsRead() {
        assertRefused("unix:porelo/mcp/task-1.sock", UnixUpstream.Refusal.RELATIVE);
        assertRefused("unix:/run/user/1000/porelo/mcp/../task-1.sock", UnixUpstream.Refusal.PARENT);
    }

    @Test
    void refusesASocketOutsideTheRuntimeDirectory(@TempDir Path dir) throws IOException {
        final Path runtime = dir.resolve("porelo");
        Files.createDirectories(runtime);
        Files.createSymbolicLink(
                runtime.resolve("mcp"), Files.createDirectories(dir.resolve("elsewhere")));

        assertThatThrownBy(
                        () ->
                                Destination.parse(
                                                "name: mcp\nupstream: unix:"
                                                        + dir
                                                        + "/elsewhere/task-1.sock\n")
                                        .reachableUnder(runtime))
                .isInstanceOfSatisfying(
                        UnixUpstream.Refused.class,
                        refused -> {
                            assertThat(refused.reason()).isEqualTo(UnixUpstream.Refusal.OUTSIDE);
                            assertThat(refused).hasMessageStartingWith("Destination 'mcp'");
                        });
        assertThatThrownBy(
                        () ->
                                Destination.parse(
                                                "name: mcp\nupstream: unix:"
                                                        + runtime
                                                        + "/mcp/task-1.sock\n")
                                        .reachableUnder(runtime))
                .isInstanceOfSatisfying(
                        UnixUpstream.Refused.class,
                        refused ->
                                assertThat(refused.reason()).isEqualTo(UnixUpstream.Refusal.LINK));
    }

    @Test
    void anAddressIsStillHttpsAlone() {
        assertThatThrownBy(() -> Destination.parse("name: f\nupstream: file:/run/x.sock\n"))
                .hasMessageContaining("over https");
        assertThatThrownBy(() -> Destination.parse("name: u\nupstream: unixx:/run/x.sock\n"))
                .hasMessageContaining("over https");
    }

    private static void assertRefused(String upstream, UnixUpstream.Refusal reason) {
        assertThatThrownBy(() -> Destination.parse("name: mcp\nupstream: " + upstream + "\n"))
                .isInstanceOfSatisfying(
                        UnixUpstream.Refused.class,
                        refused -> assertThat(refused.reason()).isEqualTo(reason));
    }

    private static final String WITH_PASSWORD =
            "name: search\nupstream: https://walnut:plumtree@host.example\n";

    private static final String VALID = "name: search\nupstream: https://elsewhere.example\n";

    private static ProviderDirectory.Found providerNamed(String name) {
        return new ProviderDirectory.Found(
                Map.of(
                        name,
                        new ProviderDefinition(
                                name,
                                name,
                                "https://provider.example",
                                Map.of("dialect-a", ""),
                                Map.of(),
                                Map.of(),
                                Map.of(),
                                Map.of())),
                List.of());
    }

    /** Harm: a password stored unencrypted, and shown by the refusal itself. */
    @Test
    void refusesUserInformationInTheAddressWithoutRepeatingIt() {
        for (final String upstream :
                List.of(
                        "https://walnut:plumtree@host.example",
                        "http://walnut:plumtree@host.example",
                        "https://walnut%3Aplumtree@host.example",
                        "https://walnut@host.example/",
                        "https://walnut:plumtree@under_score",
                        "https://walnut:plum^tree@host.example",
                        "unix://walnut:plumtree@host.example/x")) {
            assertThatThrownBy(
                            () -> new Destination("search", "Search", upstream, "X-Key", "", null))
                    .as(upstream)
                    .isInstanceOf(Destination.AddressRefused.class)
                    .hasMessageContaining("'search'")
                    .hasMessageNotContainingAny("walnut", "plum", "tree")
                    .hasNoCause();
        }
    }

    /** Harm: an address refused for another reason still carries what stands in it. */
    @Test
    void refusesAnUnusableAddressWithoutRepeatingIt() {
        for (final String upstream :
                List.of("http://plumtree.example", "https://plum^tree", "unix:walnut:plumtree@h")) {
            assertThatThrownBy(
                            () -> new Destination("search", "Search", upstream, "X-Key", "", null))
                    .as(upstream)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageNotContainingAny("walnut", "plum", "tree")
                    .hasNoCause();
        }
    }

    /** Harm: the listing shows the password, or the key goes to another address. */
    @Test
    void aRefusedFileOfThePersonsOwnIsReportedAndKeepsItsName(@TempDir Path dir)
            throws IOException {
        final Path dataHome = dir.resolve("data");
        final Path mine =
                Files.createDirectories(dataHome.resolve("destinations")).resolve("mine.yaml");
        Files.writeString(mine, WITH_PASSWORD);
        try (PackagedFiles packages = PackagedFiles.under(dir.resolve("packages"))) {
            packages.install("usr/share/porelo/destinations/search.yaml", VALID);

            final Destination.Found found = Destination.found(dataHome);

            assertThat(found.refused())
                    .as("reported by name and file")
                    .containsExactly(new RefusedDeclaration("search", mine, false));
            assertThat(found.declared())
                    .as("only the packaged one is listed, and it is not in force")
                    .singleElement()
                    .satisfies(each -> assertThat(each.packaged()).isTrue())
                    .satisfies(each -> assertThat(each.inForce()).isFalse());
            assertThat(found.inForce()).isEmpty();
            assertThat(found.resolve("search", providerNamed("search"), null))
                    .as("neither the packaged one nor a provider takes its place")
                    .isNull();
            assertThat(found.refusal("search", providerNamed("search")))
                    .contains("'search'", "porelo doctor")
                    .doesNotContain("plumtree");

            Files.writeString(mine.resolveSibling("valid.yaml"), VALID);

            assertThat(Destination.found(dataHome).resolve("search", providerNamed("x"), null))
                    .as("a valid file of their own is in force")
                    .isNotNull();
        }
    }

    /** Harm: the person cannot get rid of the file that holds the password. */
    @Test
    void aRefusedFileIsRemovedByTheNameItDeclares(@TempDir Path dataHome) throws IOException {
        final Path mine =
                Files.createDirectories(dataHome.resolve("destinations")).resolve("mine.yaml");
        Files.writeString(mine, WITH_PASSWORD + "auth_header: [\"\"]\n");

        assertThat(Destination.remove(dataHome, "mine")).as("not by its file's name").isNull();
        assertThat(Destination.remove(dataHome, "search")).isEqualTo(mine);
        assertThat(mine).doesNotExist();
        assertThat(Destination.remove(dataHome, "search")).isNull();
    }
}
