package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.util.List;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPathFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.w3c.dom.Document;

/**
 * Keeps Java compatibility reports in the package build of every adapter-facing contract. A managed
 * plugin alone never runs, and allowing a missing baseline everywhere would hide a release jar that
 * the build could not resolve.
 */
class JavaCompatibilityPomsTest {

    private static final String PLUGIN =
            "plugin[groupId='com.github.siom79.japicmp' and artifactId='japicmp-maven-plugin']";

    private static final String MANAGED = "/project/build/pluginManagement/plugins/" + PLUGIN;

    @ParameterizedTest
    @ValueSource(
            strings = {
                "wire",
                "wire-varlink",
                "wire-adapter",
                "agents/api",
                "builds/api",
                "ecosystems/api"
            })
    void publishedContractsActivateTheManagedComparison(final String module) throws Exception {
        assertThat(value(module + "/pom.xml", "count(/project/build/plugins/" + PLUGIN + ")"))
                .as("%s runs the managed comparison without a profile", module)
                .isEqualTo("1");
        assertThat(
                        value(
                                module + "/pom.xml",
                                "/project/build/plugins/" + PLUGIN + "/configuration/skip"))
                .as("%s does not disable comparison", module)
                .isEmpty();
        if (List.of("wire", "wire-varlink", "agents/api", "builds/api").contains(module)) {
            assertThat(
                            value(
                                    module + "/pom.xml",
                                    "/project/build/plugins/"
                                            + PLUGIN
                                            + "/configuration/parameter/ignoreMissingOldVersion"))
                    .as("%s keeps the managed requirement for a released baseline", module)
                    .isEmpty();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"wire-adapter", "ecosystems/api"})
    void newArtifactsCanLackAReleasedBaseline(final String module) throws Exception {
        assertThat(
                        value(
                                module + "/pom.xml",
                                "/project/build/plugins/"
                                        + PLUGIN
                                        + "/configuration/parameter/ignoreMissingOldVersion"))
                .as("%s can be packaged before its first release", module)
                .isEqualTo("true");
    }

    @Test
    void theComparisonRunsAfterTheJarIsPackagedAndKeepsItsReports() throws Exception {
        assertThat(value("pom.xml", MANAGED + "/version"))
                .isEqualTo("${japicmp-maven-plugin.version}");
        assertThat(value("pom.xml", "/project/properties/japicmp-maven-plugin.version"))
                .matches("[0-9]+\\.[0-9]+\\.[0-9]+");
        assertThat(value("pom.xml", MANAGED + "/executions/execution/phase")).isEqualTo("package");
        assertThat(value("pom.xml", MANAGED + "/executions/execution/goals/goal")).isEqualTo("cmp");
        assertThat(value("pom.xml", MANAGED + "/configuration/outputDirectory"))
                .isEqualTo("${project.build.directory}/japicmp");
        assertThat(value("pom.xml", MANAGED + "/configuration/parameter/accessModifier"))
                .isEqualTo("protected");
    }

    @Test
    void theBaselineIsAReleaseAndTheNewJarComesFromThisBuild() throws Exception {
        final String configuration = MANAGED + "/configuration";
        final String dependency = configuration + "/oldVersion/dependency";
        assertThat(value("pom.xml", dependency + "/groupId")).isEqualTo("${project.groupId}");
        assertThat(value("pom.xml", dependency + "/artifactId")).isEqualTo("${project.artifactId}");
        assertThat(value("pom.xml", dependency + "/version"))
                .isEqualTo("${porelo.java.baseline.version}");
        assertThat(value("pom.xml", "/project/properties/porelo.java.baseline.version"))
                .matches("[0-9]+\\.[0-9]+\\.[0-9]+");
        assertThat(value("pom.xml", configuration + "/newVersion/file/path"))
                .isEqualTo("${project.build.directory}/${project.build.finalName}.jar");
        assertThat(value("pom.xml", configuration + "/parameter/ignoreMissingOldVersion"))
                .isEqualTo("false");
        assertThat(value("pom.xml", configuration + "/parameter/ignoreMissingClasses"))
                .isEqualTo("false");
    }

    @Test
    void majorZeroCompatibilityIsReportedWithoutRejectingTheBuild() throws Exception {
        final String parameter = MANAGED + "/configuration/parameter/";
        assertThat(value("pom.xml", parameter + "breakBuildBasedOnSemanticVersioning"))
                .isEqualTo("true");
        assertThat(
                        value(
                                "pom.xml",
                                parameter
                                        + "breakBuildBasedOnSemanticVersioningForMajorVersionZero"))
                .isEqualTo("false");
        for (final String flag :
                List.of(
                        "breakBuildOnModifications",
                        "breakBuildOnBinaryIncompatibleModifications",
                        "breakBuildOnSourceIncompatibleModifications")) {
            assertThat(value("pom.xml", parameter + flag)).as(flag).isEqualTo("false");
        }
    }

    @Test
    void theVarlinkTransportIsComparedWithItsClassesInTheWireRelease() throws Exception {
        final String configuration = "/project/build/plugins/" + PLUGIN + "/configuration";
        assertThat(
                        value(
                                "wire-varlink/pom.xml",
                                configuration + "/oldVersion/dependency/artifactId"))
                .isEqualTo("porelo-wire");
        assertThat(
                        value(
                                "wire-varlink/pom.xml",
                                "count(" + configuration + "/parameter/includes/include)"))
                .isEqualTo("3");
    }

    @Test
    void theBuildKeepsTheReports() throws Exception {
        assertThat(Files.readString(RepositoryFiles.root().resolve(".github/workflows/build.yml")))
                .contains("name: java-compatibility\n                  path: '**/target/japicmp/'");
    }

    private static String value(final String pom, final String expression) throws Exception {
        final DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        final Document document;
        try (final var input = Files.newInputStream(RepositoryFiles.root().resolve(pom))) {
            document = factory.newDocumentBuilder().parse(input);
        }
        return XPathFactory.newInstance().newXPath().evaluate(expression, document).trim();
    }
}
