package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPathFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.w3c.dom.Document;

/**
 * Keeps Java compatibility reports in the package build of every adapter-facing contract that has a
 * release. A managed plugin alone never runs, and allowing a missing baseline everywhere would hide
 * a release jar that the build could not resolve.
 */
class JavaCompatibilityPomsTest {

    private static final String PLUGIN =
            "plugin[groupId='com.github.siom79.japicmp' and artifactId='japicmp-maven-plugin']";

    private static final String MANAGED = "/project/build/pluginManagement/plugins/" + PLUGIN;

    /** The published modules without a release, and the baseline whose releases they are not in. */
    private static final Set<String> UNRELEASED = Set.of("wire-adapter", "ecosystems/api");

    private static final String BASELINE_WITHOUT_THEM = "0.5.0";

    @ParameterizedTest
    @ValueSource(strings = {"wire", "wire-adapter", "agents/api", "builds/api", "ecosystems/api"})
    void publishedContractsActivateTheManagedComparison(final String module) throws Exception {
        final String plugin = "/project/build/plugins/" + PLUGIN;
        assertThat(value(module + "/pom.xml", "count(" + plugin + ")"))
                .as("%s declares the managed comparison without a profile", module)
                .isEqualTo("1");
        assertThat(value(module + "/pom.xml", plugin + "/configuration/skip"))
                .as("%s leaves the comparison out only while it has no release", module)
                .isEqualTo(UNRELEASED.contains(module) ? "true" : "");
        assertThat(
                        value(
                                module + "/pom.xml",
                                "count(" + plugin + "/configuration//ignoreMissingOldVersion)"))
                .as("%s asks for no release it accepts to be missing", module)
                .isEqualTo("0");
    }

    @Test
    void anUnreleasedModuleIsComparedFromTheNextBaselineOn() throws Exception {
        final String baseline =
                value("pom.xml", "/project/properties/porelo.java.baseline.version");
        final List<String> skipping = new ArrayList<>();
        for (final String module : new TreeSet<>(UNRELEASED)) {
            if (!value(
                            module + "/pom.xml",
                            "/project/build/plugins/" + PLUGIN + "/configuration/skip")
                    .isEmpty()) {
                skipping.add(module);
            }
        }
        assertThat(BASELINE_WITHOUT_THEM.equals(baseline) ? List.<String>of() : skipping)
                .as("modules released with baseline %s that still skip the comparison", baseline)
                .isEmpty();
    }

    @Test
    void theComparisonRunsAfterTheJarIsPackagedAndKeepsItsReports() throws Exception {
        assertThat(value("pom.xml", MANAGED + "/version"))
                .isEqualTo("${japicmp-maven-plugin.version}");
        assertThat(value("pom.xml", "/project/properties/japicmp-maven-plugin.version"))
                .matches("[0-9]+\\.[0-9]+\\.[0-9]+");
        assertThat(value("pom.xml", MANAGED + "/executions/execution/phase")).isEqualTo("package");
        assertThat(value("pom.xml", MANAGED + "/executions/execution/goals/goal")).isEqualTo("cmp");
        assertThat(value("pom.xml", MANAGED + "/configuration/skip")).isEmpty();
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
    void theBuildKeepsTheReports() throws Exception {
        final String build =
                Files.readString(RepositoryFiles.root().resolve(".github/workflows/build.yml"));
        // The unit tests' parts build the same tree and leave the report out.
        assertThat(build).contains("\n    checks:\n", "\n    build:\n");
        assertThat(
                        build.substring(
                                build.indexOf("\n    checks:\n"), build.indexOf("\n    build:\n")))
                .doesNotContain("japicmp.skip")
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
