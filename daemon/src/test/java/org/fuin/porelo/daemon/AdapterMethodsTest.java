package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.StringReader;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.account.ForgeAdapters;
import org.fuin.porelo.app.account.OrganizationForge;
import org.fuin.porelo.build.api.ForgeContracts;
import org.fuin.porelo.contracts.daemon.gate.AdapterInfo;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.junit.jupiter.api.Test;

class AdapterMethodsTest {

    private static final AdapterDescription FORGE =
            AdapterDescription.of(
                    "forge",
                    List.of("https://forge.example/"),
                    AdapterDescription.Service.of(ForgeContracts.REVIEW, List.of("token"), "read"));

    private static AdapterMethods.Named project(final String name, final String more) {
        return new AdapterMethods.Named(
                name,
                ProjectReader.read(
                        new StringReader(
                                """
                                project:
                                  name: "%s"
                                  security_class: "online"
                                  upstream: "git@forge.example:acme/%s.git"
                                image:
                                  from: "ubuntu:24.04"
                                """
                                                .formatted(name, name)
                                        + more),
                        "test.yml"));
    }

    private static List<ForgeAdapters.Described> adapters() {
        return List.of(
                new ForgeAdapters.Described("git", true, ForgeContracts.GIT, null),
                new ForgeAdapters.Described("forge", false, FORGE, null),
                new ForgeAdapters.Described(
                        "older", false, null, "The adapter older describes Review version 1"));
    }

    /** The answer's rows as a client reads them. */
    private static List<Map<String, Object>> answer(
            final List<ForgeAdapters.Described> adapters,
            final List<AdapterMethods.Named> projects) {
        return AdapterMethods.answer(adapters, projects, null).stream()
                .map(AdapterInfo::toDocument)
                .toList();
    }

    // Harm: a person storing a credential is not offered the forge their projects use.
    @Test
    void listsEachAdapterWithTheInstancesItsProjectsUseAndARefusedOneWithItsRefusal() {
        final List<Map<String, Object>> answer =
                answer(
                        adapters(),
                        List.of(
                                project("alpha", ""),
                                project("beta", ""),
                                project(
                                        "gamma",
                                        "git:\n"
                                                + "  adapter: \"forge-a\"\n"
                                                + "  address: \"https://forge.example/\"\n")));

        assertThat(answer)
                .extracting(row -> row.get("adapter"))
                .containsExactly("git", "forge", "older");
        assertThat(answer.get(0)).containsEntry("builtIn", true);
        assertThat(answer.get(1).get("instances"))
                .isEqualTo(
                        List.of(
                                Map.of(
                                        "service",
                                        "git",
                                        "address",
                                        "https://forge.example/",
                                        "projects",
                                        List.of("alpha", "beta")),
                                Map.of(
                                        "service",
                                        "review",
                                        "comments",
                                        "EXTENDED",
                                        "address",
                                        "https://forge.example/",
                                        "projects",
                                        List.of("alpha", "beta", "gamma"))));
        assertThat(answer.get(2))
                .containsEntry("refused", "The adapter older describes Review version 1")
                .containsEntry("services", List.of());
    }

    @Test
    void aServiceAboveMinorZeroCarriesItsMinorAndOneAtZeroCarriesNone() {
        final AdapterDescription ranged =
                AdapterDescription.of(
                        "forge",
                        List.of(),
                        new AdapterDescription.Service(
                                "review", "Review", 2, 1, List.of("read"), List.of("token")),
                        AdapterDescription.Service.of(
                                ForgeContracts.BUILD, List.of("token"), "read-status"));

        final List<?> services =
                (List<?>)
                        answer(
                                        List.of(
                                                new ForgeAdapters.Described(
                                                        "forge", false, ranged, null)),
                                        List.of())
                                .getFirst()
                                .get("services");

        final Map<?, ?> review = (Map<?, ?>) services.get(0);
        final Map<?, ?> build = (Map<?, ?>) services.get(1);
        assertThat(review.get("version")).isEqualTo(2L);
        assertThat(review.get("minor")).isEqualTo(1L);
        assertThat(build.get("version")).isEqualTo(4L);
        assertThat(build.containsKey("minor")).isFalse();
    }

    @Test
    void aReviewInstanceIsOfferedOnlyWhereItsAdapterServesReview() {
        final AdapterDescription buildsOnly =
                AdapterDescription.of(
                        "forge",
                        List.of("https://forge.example/"),
                        AdapterDescription.Service.of(
                                ForgeContracts.BUILD, List.of("token"), "read-status"));
        final List<Map<String, Object>> answer =
                answer(
                        List.of(new ForgeAdapters.Described("forge", false, buildsOnly, null)),
                        List.of(project("alpha", "")));

        assertThat(answer.get(0).get("instances"))
                .isEqualTo(
                        List.of(
                                Map.of(
                                        "service",
                                        "git",
                                        "address",
                                        "https://forge.example/",
                                        "projects",
                                        List.of("alpha"))));
    }

    @Test
    void reviewPoliciesStayWithTheProjectsThatNameThemWithTheVaultShut() {
        final var answer =
                answer(
                        adapters(),
                        List.of(
                                project(
                                        "trusted",
                                        "reviews:\n"
                                                + "  adapter: forge\n"
                                                + "  address: https://forge.example/\n"
                                                + "  comments: trusted\n"),
                                project(
                                        "screened",
                                        "reviews:\n"
                                                + "  adapter: forge\n"
                                                + "  address: https://forge.example/\n")));
        assertThat(answer.get(1).get("instances"))
                .as("policies cannot be borrowed from another project")
                .isEqualTo(
                        List.of(
                                Map.of(
                                        "service",
                                        "git",
                                        "address",
                                        "https://forge.example/",
                                        "projects",
                                        List.of("screened", "trusted")),
                                Map.of(
                                        "service",
                                        "review",
                                        "address",
                                        "https://forge.example/",
                                        "comments",
                                        "EXTENDED",
                                        "projects",
                                        List.of("screened")),
                                Map.of(
                                        "service",
                                        "review",
                                        "address",
                                        "https://forge.example/",
                                        "comments",
                                        "TRUSTED",
                                        "projects",
                                        List.of("trusted"))));
    }

    // Harm: with a second adapter installed, a person is no longer offered the organization's forge
    // where they store its credential.
    @Test
    void theOrganizationsForgeIsListedUnderTheAdapterItNames() {
        final List<ForgeAdapters.Described> two = List.of(anyHost("forge-a"), anyHost("forge-b"));
        final List<AdapterMethods.Named> projects = List.of(project("alpha", ""));

        final List<Map<String, Object>> answer =
                AdapterMethods.answer(
                                two,
                                projects,
                                new OrganizationForge(
                                        "git@forge.example:acme/organization.git", "forge-b"))
                        .stream()
                        .map(AdapterInfo::toDocument)
                        .toList();

        assertThat((List<?>) answer.get(0).get("instances")).isEmpty();
        assertThat((List<?>) answer.get(1).get("instances")).isNotEmpty();
    }

    private static ForgeAdapters.Described anyHost(final String name) {
        return new ForgeAdapters.Described(
                name,
                false,
                AdapterDescription.of(
                        name,
                        List.of("https://<host>/"),
                        AdapterDescription.Service.of(
                                ForgeContracts.REVIEW, List.of("token"), "read")),
                null);
    }
}
