package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Guards that only the places composing the program know the organization's Git implementation.
 * Harm: an area that builds the Git adapter's parts itself, so that no other adapter could stand
 * behind it and a change to the adapter reaches into every area.
 */
class CompositionBoundaryTest {

    private static final String GIT_ADAPTER = "porelo-organization-git-tree";

    /** The modules that compose the program and so put the Git adapter on its class path. */
    private static final Set<String> COMPOSITION = Set.of("apps/app", "host");

    /**
     * The areas that still declare the Git adapter, each for the forge clients named below alone,
     * until the forge directory moves behind the API.
     */
    private static final Set<String> STILL_DECLARING =
            Set.of("apps/app-vault", "apps/app-organization");

    /**
     * The Git adapter's classes an area may still name, each for its forge calls alone, until the
     * forge directory moves behind the API. Every entry is still used: the list only shrinks.
     */
    private static final Map<String, Set<String>> STILL_NAMED =
            Map.of(
                    "apps/app-vault", Set.of("HttpForgeDirectory"),
                    "apps/app-organization", Set.of("HttpForgeDirectory", "ForgeReadKey"));

    /** A name of the Git adapter's package, imported or written out. */
    private static final Pattern NAMES_THE_ADAPTER =
            Pattern.compile(
                    "org\\.fuin\\.porelo\\.organization\\.gittree\\.(\\*|[A-Z][A-Za-z0-9]*)");

    private static final Pattern MANAGEMENT =
            Pattern.compile("(?s)<dependencyManagement>.*?</dependencyManagement>");

    private static final Pattern DEPENDENCIES =
            Pattern.compile("(?s)<dependencies>(.*?)</dependencies>");

    private static Path root() {
        return Path.of("").toAbsolutePath().getParent().getParent();
    }

    private static String module(final Path pom) {
        return root().relativize(pom.getParent()).toString();
    }

    private static List<Path> poms() throws IOException {
        try (Stream<Path> files = Files.walk(root())) {
            return files.filter(path -> path.getFileName().toString().equals("pom.xml"))
                    .filter(path -> !path.toString().contains("/target/"))
                    .filter(path -> !path.toString().contains("/.claude/"))
                    .filter(path -> !path.toString().contains("/node_modules/"))
                    .toList();
        }
    }

    /**
     * Whether a pom declares the Git adapter as a dependency of its own, not only as a managed
     * version.
     */
    static boolean declares(final String pom) {
        final Matcher blocks = DEPENDENCIES.matcher(MANAGEMENT.matcher(pom).replaceAll(""));
        while (blocks.find()) {
            if (blocks.group(1).contains("<artifactId>" + GIT_ADAPTER + "</artifactId>")) {
                return true;
            }
        }
        return false;
    }

    /** The Git adapter's classes a source names. */
    static Set<String> named(final String source) {
        final Set<String> names = new TreeSet<>();
        final Matcher matcher = NAMES_THE_ADAPTER.matcher(source);
        while (matcher.find()) {
            names.add(matcher.group(1));
        }
        return names;
    }

    @Test
    void only_composition_declares_the_git_adapter() throws IOException {
        final Set<String> declaring = new TreeSet<>();
        final List<Path> poms = poms();
        assertThat(poms).as("the poms are found").hasSizeGreaterThan(30);
        for (final Path pom : poms) {
            if (declares(Files.readString(pom))) {
                declaring.add(module(pom));
            }
        }

        final Set<String> allowed = new TreeSet<>(COMPOSITION);
        allowed.addAll(STILL_DECLARING);
        assertThat(declaring).isEqualTo(allowed);
    }

    @Test
    void the_pom_check_finds_a_declaration_and_not_a_managed_version() {
        final String dependency =
                "<dependency><groupId>org.fuin.porelo</groupId><artifactId>"
                        + GIT_ADAPTER
                        + "</artifactId></dependency>";
        assertThat(declares("<project><dependencies>" + dependency + "</dependencies></project>"))
                .isTrue();
        assertThat(
                        declares(
                                "<project><dependencyManagement><dependencies>"
                                        + dependency
                                        + "</dependencies></dependencyManagement>"
                                        + "<dependencies></dependencies></project>"))
                .isFalse();
        assertThat(declares("<project><artifactId>" + GIT_ADAPTER + "</artifactId></project>"))
                .isFalse();
    }

    @Test
    void no_area_names_the_git_adapter_but_its_forge_clients_for_now() throws IOException {
        final Map<String, Set<String>> found = new TreeMap<>();
        final List<String> reaching = new ArrayList<>();
        final List<Path> areas;
        try (Stream<Path> modules = Files.list(root().resolve("apps"))) {
            areas =
                    modules.filter(path -> path.getFileName().toString().startsWith("app-"))
                            .filter(path -> Files.isDirectory(path.resolve("src/main/java")))
                            .sorted()
                            .toList();
        }
        assertThat(areas).as("the areas are found").hasSizeGreaterThan(8);
        for (final Path area : areas) {
            final String name = root().relativize(area).toString();
            final Set<String> allowed = STILL_NAMED.getOrDefault(name, Set.of());
            try (Stream<Path> files = Files.walk(area.resolve("src/main/java"))) {
                for (final Path source :
                        files.filter(p -> p.toString().endsWith(".java")).toList()) {
                    for (final String named : named(Files.readString(source))) {
                        found.computeIfAbsent(name, key -> new TreeSet<>()).add(named);
                        if (!allowed.contains(named)) {
                            reaching.add(root().relativize(source) + " names " + named);
                        }
                    }
                }
            }
        }

        assertThat(reaching).isEmpty();
        assertThat(found).as("every allowed name is still used").isEqualTo(STILL_NAMED);
    }

    @Test
    void the_source_check_finds_an_import_a_written_out_name_and_a_wildcard() {
        assertThat(named("import org.fuin.porelo.organization.gittree.GitTreeStore;"))
                .containsExactly("GitTreeStore");
        assertThat(named("x = new org.fuin.porelo.organization.gittree.GitTreeOffline(s, i);"))
                .containsExactly("GitTreeOffline");
        assertThat(named("import org.fuin.porelo.organization.gittree.*;")).containsExactly("*");
        assertThat(named("import org.fuin.porelo.organization.ForgeAddress;")).isEmpty();
    }
}
