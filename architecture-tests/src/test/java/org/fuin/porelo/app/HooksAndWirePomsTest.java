package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Element;
import org.xml.sax.InputSource;

/**
 * Keeps the statically linked hooks on porelo-wire and porelo-contracts-base alone of Porelo's
 * artifacts, porelo-wire on porelo-contracts-base alone and porelo-wire-adapter on porelo-wire and
 * the contracts alone outside tests, profiles included, and the stub agent on what an agent may
 * build against, telemetry out of the published adapter modules and the contracts, and the program
 * out of the telemetry library; a group named through a property counts as Porelo's, since the
 * project's own group is the usual one. Harm: the hooks take a module that may use the Foreign
 * Function API, or porelo-wire takes a dependency every agent then resolves.
 */
class HooksAndWirePomsTest {

    @Test
    void theHooksNamePoreloWireAndTheContractsBaseAloneOfPorelosArtifacts() throws Exception {
        assertHooks(project("hooks/pom.xml"));
    }

    @Test
    void wireNamesTheContractsBaseAloneOutsideTests() throws Exception {
        assertWire(project("wire/pom.xml"));
    }

    @Test
    void wireAdapterNamesWireAndTheContractsAloneOutsideTests() throws Exception {
        assertExactly(
                project("wire-adapter/pom.xml"),
                "org.fuin.porelo:porelo-contracts-adapter",
                "org.fuin.porelo:porelo-contracts-base",
                "org.fuin.porelo:porelo-contracts-http",
                "org.fuin.porelo:porelo-wire");
    }

    @Test
    void thePublishedAdapterModulesNameNoTelemetryLibrary() throws Exception {
        // Harm: every adapter of another repository resolves OpenTelemetry with Porelo's API.
        for (final String module : List.of("builds/api", "ecosystems/api", "agents/api")) {
            assertNoTelemetry(project(module + "/pom.xml"));
        }
    }

    @Test
    void theContractsNameNoTelemetryLibraryAndTheTelemetryLibraryNoPartOfTheProgram()
            throws Exception {
        // Harm: whoever builds against a contract resolves OpenTelemetry, or the library needs
        // the program it serves. Read from the jars this build takes, as they were published.
        for (final String contract : List.of("base", "http", "adapter", "daemon", "messaging")) {
            assertNoTelemetry(published("porelo-contracts-" + contract));
        }
        assertNoPartOfTheProgram(published("porelo-telemetry"));
    }

    @Test
    void aPoreloArtifactInTheTelemetryLibrarysPomFails() throws Exception {
        final Element planted =
                parse(
                        "<project><dependencies>"
                                + dependency("io.opentelemetry", "opentelemetry-sdk", "")
                                + dependency("org.fuin.porelo", "porelo-wire", "")
                                + dependency("${project.groupId}", "porelo-core", "")
                                + "</dependencies></project>");
        assertThatThrownBy(() -> assertNoPartOfTheProgram(planted))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("porelo-wire")
                .hasMessageContaining("porelo-core");
    }

    @Test
    void aTelemetryLibraryInAnAdapterModulesPomFails() throws Exception {
        final Element planted =
                parse(
                        "<project><dependencies>"
                                + dependency("io.opentelemetry", "opentelemetry-api", "")
                                + dependency("org.fuin.porelo", "porelo-wire", "")
                                + "</dependencies><profiles><profile><dependencies>"
                                + dependency("${project.groupId}", "porelo-telemetry", "")
                                + "</dependencies></profile></profiles></project>");
        assertThatThrownBy(() -> assertNoTelemetry(planted))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("io.opentelemetry:opentelemetry-api")
                .hasMessageContaining("porelo-telemetry");
    }

    @Test
    void theStubAgentNamesOnlyWhatAnAgentMayBuildAgainst() throws Exception {
        assertThat(outsideTests(project("agents/stub/pom.xml")))
                .as("the agent rule of AGENTS.md")
                .isSubsetOf(
                        "org.fuin.porelo:porelo-agent-api",
                        "org.fuin.porelo:porelo-contracts-base",
                        "org.fuin.porelo:porelo-wire",
                        "org.fuin.porelo:porelo-wire-adapter",
                        "org.fuin.porelo:porelo-agent-support",
                        "org.fuin.porelo:porelo-agent-wire");
    }

    @Test
    void anotherModuleOrAThirdPartyLibraryInAWireModulesPomFails() throws Exception {
        final Element planted =
                parse(
                        "<project><dependencies>"
                                + dependency("org.fuin.porelo", "porelo-wire", "")
                                + dependency("org.fuin.porelo", "porelo-task-records", "")
                                + "</dependencies><profiles><profile><dependencies>"
                                + dependency("org.yaml", "snakeyaml", "")
                                + "</dependencies></profile></profiles></project>");
        assertThatThrownBy(() -> assertExactly(planted, "org.fuin.porelo:porelo-wire"))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("porelo-task-records")
                .hasMessageContaining("org.yaml:snakeyaml");
    }

    @Test
    void aSecondPoreloArtifactInAProfileOfTheHooksFails() throws Exception {
        final Element planted =
                parse(
                        "<project><dependencies>"
                                + dependency("org.fuin.porelo", "porelo-contracts-base", "")
                                + dependency("org.fuin.porelo", "porelo-wire", "")
                                + "</dependencies><profiles><profile><dependencies>"
                                + dependency("org.fuin.porelo", "porelo-core-process", "")
                                + "</dependencies></profile></profiles></project>");
        assertThatThrownBy(() -> assertHooks(planted))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("porelo-core-process");
    }

    @Test
    void aThirdPartyCompileDependencyOfWireFails() throws Exception {
        final Element planted =
                parse(
                        "<project><dependencies>"
                                + dependency("org.yaml", "snakeyaml", "")
                                + dependency(
                                        "com.networknt",
                                        "json-schema-validator",
                                        "<scope>test</scope>")
                                + "</dependencies></project>");
        assertThatThrownBy(() -> assertWire(planted))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("org.yaml:snakeyaml")
                .hasMessageNotContaining("json-schema-validator");
    }

    @Test
    void aPoreloArtifactNamedThroughTheProjectsGroupInAProfileOfTheHooksFails() throws Exception {
        final Element planted =
                parse(
                        "<project><dependencies>"
                                + dependency("org.fuin.porelo", "porelo-contracts-base", "")
                                + dependency("org.fuin.porelo", "porelo-wire", "")
                                + "</dependencies><profiles><profile><dependencies>"
                                + dependency("${project.groupId}", "porelo-core-process", "")
                                + "</dependencies></profile></profiles></project>");
        assertThatThrownBy(() -> assertHooks(planted))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("porelo-core-process");
    }

    @Test
    void aDependencyOfWireInAProfileFails() throws Exception {
        final Element planted =
                parse(
                        "<project><profiles><profile><dependencies>"
                                + dependency("org.yaml", "snakeyaml", "")
                                + "</dependencies></profile></profiles></project>");
        assertThatThrownBy(() -> assertWire(planted))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("org.yaml:snakeyaml");
    }

    private static void assertHooks(final Element project) {
        assertThat(
                        outsideTests(project).stream()
                                .filter(
                                        id ->
                                                id.startsWith("org.fuin.porelo:")
                                                        || id.startsWith("${"))
                                .toList())
                .as("Porelo artifacts the hooks name outside tests")
                .containsExactlyInAnyOrder(
                        "org.fuin.porelo:porelo-contracts-base", "org.fuin.porelo:porelo-wire");
    }

    /**
     * A wire module names exactly these outside tests, third-party libraries and profiles included.
     */
    private static void assertExactly(final Element project, final String... expected) {
        assertThat(outsideTests(project))
                .as("dependencies %s names outside tests", text(project, "artifactId", "the pom"))
                .containsExactlyInAnyOrder(expected);
    }

    /** An adapter's module names neither OpenTelemetry nor Porelo's library over it. */
    private static void assertNoTelemetry(final Element project) {
        assertThat(outsideTests(project))
                .as("dependencies %s names outside tests", text(project, "artifactId", "the pom"))
                .isNotEmpty()
                .filteredOn(id -> id.contains("opentelemetry") || id.contains("porelo-telemetry"))
                .isEmpty();
    }

    /** Of Porelo's artifacts the telemetry library names the two other libraries it rests on. */
    private static void assertNoPartOfTheProgram(final Element project) {
        assertThat(outsideTests(project))
                .as("dependencies %s names outside tests", text(project, "artifactId", "the pom"))
                .filteredOn(id -> id.startsWith("org.fuin.porelo:") || id.startsWith("${"))
                .containsExactlyInAnyOrder(
                        "org.fuin.porelo:porelo-contracts-http",
                        "org.fuin.porelo:porelo-forge-http");
    }

    private static void assertWire(final Element project) {
        assertThat(outsideTests(project))
                .as("dependencies wire names outside tests")
                .containsExactly("org.fuin.porelo:porelo-contracts-base");
    }

    /**
     * groupId:artifactId of every dependency outside test scope, of the project and each profile.
     */
    private static List<String> outsideTests(final Element project) {
        final List<Element> holders = new ArrayList<>(List.of(project));
        for (final Element profiles : children(project, "profiles")) {
            holders.addAll(children(profiles, "profile"));
        }
        final List<String> result = new ArrayList<>();
        for (final Element holder : holders) {
            for (final Element dependencies : children(holder, "dependencies")) {
                for (final Element dependency : children(dependencies, "dependency")) {
                    if (!text(dependency, "scope", "compile").equals("test")) {
                        result.add(
                                text(dependency, "groupId", "")
                                        + ":"
                                        + text(dependency, "artifactId", ""));
                    }
                }
            }
        }
        return result;
    }

    private static Element project(final String path) throws Exception {
        return parse(Files.readString(RepositoryFiles.root().resolve(path)));
    }

    /** The pom a Porelo artifact on the class path carries in its jar. */
    private static Element published(final String artifact) throws Exception {
        final String path = "META-INF/maven/org.fuin.porelo/" + artifact + "/pom.xml";
        try (var in = HooksAndWirePomsTest.class.getClassLoader().getResourceAsStream(path)) {
            assertThat(in).as("%s on the class path", path).isNotNull();
            return parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    private static Element parse(final String xml) throws Exception {
        final DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        return factory.newDocumentBuilder()
                .parse(new InputSource(new StringReader(xml)))
                .getDocumentElement();
    }

    private static String dependency(
            final String group, final String artifact, final String attributes) {
        return "<dependency><groupId>"
                + group
                + "</groupId><artifactId>"
                + artifact
                + "</artifactId>"
                + attributes
                + "</dependency>";
    }

    private static List<Element> children(final Element parent, final String name) {
        final List<Element> result = new ArrayList<>();
        final var nodes = parent.getChildNodes();
        for (int i = 0; i < nodes.getLength(); i++) {
            if (nodes.item(i) instanceof Element element && element.getTagName().equals(name)) {
                result.add(element);
            }
        }
        return result;
    }

    private static String text(final Element parent, final String name, final String fallback) {
        return children(parent, name).stream()
                .findFirst()
                .map(Element::getTextContent)
                .map(String::trim)
                .orElse(fallback);
    }
}
