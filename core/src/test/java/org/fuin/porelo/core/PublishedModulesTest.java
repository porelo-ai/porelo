package org.fuin.porelo.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPathFactory;
import org.junit.jupiter.api.Test;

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
                .as("a snapshot: what the agent, adapter and ecosystem repositories resolve")
                .containsExactlyInAnyOrder(
                        "porelo-wire",
                        "porelo-agent-api",
                        "porelo-agent-support",
                        "porelo-build-api",
                        "porelo-ecosystem-api",
                        "porelo-bom",
                        "porelo-acceptance-kit");
        assertThat(published(false))
                .as("a release: those and the native-image checks")
                .containsExactlyInAnyOrder(
                        "porelo-wire",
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
}
