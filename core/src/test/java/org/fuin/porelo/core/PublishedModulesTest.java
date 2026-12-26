package org.fuin.porelo.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPathConstants;
import javax.xml.xpath.XPathFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.w3c.dom.NodeList;

/**
 * A snapshot publishes only the modules other repositories resolve, a release every published
 * module, and the registry's credential comes from the environment alone.
 */
class PublishedModulesTest {

    private static final Path ROOT = Path.of("").toAbsolutePath().getParent();

    @Test
    void aSnapshotPublishesOnlyWhatOtherRepositoriesResolveAndAReleaseEverything()
            throws IOException {
        // A snapshot's deploy passes -DskipInternalPublishing=true.
        assertThat(published(true))
                .as("a snapshot: what other repositories build and check their executables with")
                .containsExactlyInAnyOrder(
                        "porelo-wire",
                        "porelo-wire-adapter",
                        "porelo-agent-api",
                        "porelo-agent-support",
                        "porelo-build-api",
                        "porelo-ecosystem-api",
                        "porelo-bom",
                        "porelo-acceptance-kit",
                        "porelo-cpu-check");
        assertThat(published(false))
                .as("a release: those and the check of the foreign-function registrations")
                .containsExactlyInAnyOrder(
                        "porelo-wire",
                        "porelo-wire-adapter",
                        "porelo-agent-api",
                        "porelo-agent-support",
                        "porelo-build-api",
                        "porelo-ecosystem-api",
                        "porelo-bom",
                        "porelo-acceptance-kit",
                        "porelo-cpu-check",
                        "porelo-ffm-check");
    }

    @Test
    void theCheckOfMavenCentralAsksForEveryArtifactOfARelease() throws IOException {
        // An artifact it leaves out breaks the release off at Central instead of at its start.
        final Matcher list =
                Pattern.compile("(?s)\nartifacts=\\(\n(.*?)\n\\)\n")
                        .matcher(Files.readString(ROOT.resolve(".github/scripts/central-free.sh")));
        assertThat(list.find()).as("the script's list of artifacts").isTrue();
        assertThat(list.group(1).lines().map(String::strip).toList())
                .as("the artifacts central-free.sh asks Maven Central for")
                .containsExactlyInAnyOrderElementsOf(published(false));
    }

    @Test
    void theRegistrysCredentialComesFromTheEnvironment() throws Exception {
        final var settings =
                DocumentBuilderFactory.newInstance()
                        .newDocumentBuilder()
                        .parse(ROOT.resolve("settings.xml").toFile());
        final var xpath = XPathFactory.newInstance().newXPath();
        final String server = "/settings/servers/server[id='porelo-forge']/";
        assertThat(xpath.evaluate(server + "username", settings)).isEqualTo("porelo-publisher");
        assertThat(xpath.evaluate(server + "password", settings))
                .isEqualTo("${env.PORELO_PUBLISHER_TOKEN}");
    }

    @Test
    void aSnapshotRepositoryNamedByTheEnvironmentIsNotTheDeployServer() throws Exception {
        final var settings =
                DocumentBuilderFactory.newInstance()
                        .newDocumentBuilder()
                        .parse(ROOT.resolve("settings.xml").toFile());
        final var xpath = XPathFactory.newInstance().newXPath();
        final String profile = "/settings/profiles/profile[id='forge']/";
        assertThat(xpath.evaluate(profile + "activation/property/name", settings))
                .isEqualTo("env.MAVEN_SNAPSHOTS_URL");
        for (final String kind :
                List.of("repositories/repository", "pluginRepositories/pluginRepository")) {
            final String repository = profile + kind + "/";
            assertThat(xpath.evaluate(repository + "url", settings))
                    .isEqualTo("${env.MAVEN_SNAPSHOTS_URL}");
            assertThat(xpath.evaluate(repository + "snapshots/enabled", settings))
                    .isEqualTo("true");
            assertThat(xpath.evaluate(repository + "snapshots/updatePolicy", settings))
                    .as("each build takes the newest snapshot")
                    .isEqualTo("always");
            assertThat(xpath.evaluate(repository + "releases/enabled", settings))
                    .isEqualTo("false");
            assertThat(xpath.evaluate(repository + "id", settings))
                    .as("the id of a server holds the publisher token")
                    .isNotEmpty()
                    .isNotEqualTo("porelo-forge");
        }
    }

    /** The modules whose skipPublishing resolves to false, with or without the snapshot switch. */
    private static List<String> published(final boolean snapshot) throws IOException {
        final Pattern skip = Pattern.compile("<skipPublishing>([^<]*)</skipPublishing>");
        final Pattern own = Pattern.compile("</parent>\\s*<artifactId>([^<]+)</artifactId>");
        final Pattern internal =
                Pattern.compile("<skipInternalPublishing>([^<]*)</skipInternalPublishing>");
        final List<String> published = new ArrayList<>();
        try (var poms = Files.walk(ROOT)) {
            for (final Path pom :
                    poms.filter(path -> path.getFileName().toString().equals("pom.xml"))
                            .filter(path -> !path.toString().contains("/target/"))
                            .filter(path -> !path.toString().contains("/node_modules/"))
                            .toList()) {
                final String text = Files.readString(pom);
                final Matcher declared = skip.matcher(text);
                final Matcher name = own.matcher(text);
                if (!declared.find() || !name.find()) {
                    continue;
                }
                String value = declared.group(1).trim();
                if (value.equals("${skipInternalPublishing}")) {
                    final Matcher fallback = internal.matcher(text);
                    value = snapshot ? "true" : fallback.find() ? fallback.group(1).trim() : "";
                }
                if (value.equals("false")) {
                    published.add(name.group(1));
                }
            }
        }
        return published;
    }

    @Test
    void everyArtifactASnapshotPublishesIsInTheBom() throws Exception {
        // A published artifact another repository cannot get a version for through the BOM.
        assertThat(notInBom(published(true), ROOT.resolve("bom/pom.xml")))
                .as("published by a snapshot, missing from bom/pom.xml's dependencyManagement")
                .isEmpty();
    }

    @Test
    void anArtifactTheBomLacksIsNamed() throws Exception {
        assertThat(
                        notInBom(
                                List.of("porelo-wire", "porelo-bom", "porelo-planted"),
                                ROOT.resolve("bom/pom.xml")))
                .as("a planted name is reported; a managed one and the BOM itself are not")
                .containsExactly("porelo-planted");
    }

    @Test
    void aTestJarAloneDoesNotManageTheMainJar(@TempDir final Path dir) throws Exception {
        final Path bom = dir.resolve("pom.xml");
        Files.writeString(
                bom,
                "<project><dependencyManagement><dependencies><dependency>"
                        + "<groupId>org.fuin.porelo</groupId><artifactId>porelo-planted</artifactId>"
                        + "<version>1</version><type>test-jar</type>"
                        + "</dependency></dependencies></dependencyManagement></project>");
        assertThat(notInBom(List.of("porelo-planted"), bom))
                .as("a BOM that manages only the test jar gives the main jar no version")
                .containsExactly("porelo-planted");
    }

    /** The artifacts, porelo-bom aside, that the BOM's dependencyManagement does not name. */
    private static List<String> notInBom(final List<String> published, final Path bom)
            throws Exception {
        final var document =
                DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(bom.toFile());
        final var ids =
                (NodeList)
                        XPathFactory.newInstance()
                                .newXPath()
                                .evaluate(
                                        "/project/dependencyManagement/dependencies/dependency"
                                                + "[groupId='org.fuin.porelo' and (not(type) or"
                                                + " type='jar') and not(classifier) and"
                                                + " normalize-space(version)!='']/artifactId",
                                        document,
                                        XPathConstants.NODESET);
        final Set<String> managed = new HashSet<>();
        for (int i = 0; i < ids.getLength(); i++) {
            managed.add(ids.item(i).getTextContent().trim());
        }
        return published.stream()
                .filter(id -> !id.equals("porelo-bom"))
                .filter(id -> !managed.contains(id))
                .toList();
    }
}
