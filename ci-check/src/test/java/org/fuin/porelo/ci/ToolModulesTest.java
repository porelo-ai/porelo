package org.fuin.porelo.ci;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPath;
import javax.xml.xpath.XPathConstants;
import javax.xml.xpath.XPathExpressionException;
import javax.xml.xpath.XPathFactory;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.NodeList;

/**
 * The modules that only help to build, check and ship this tree are built under the {@code tools}
 * profile and in no other build, so an ordinary build needs no machine or package tooling. A module
 * of the standard reactor that is one of them, or one missing from the profile, fails here.
 */
class ToolModulesTest {

    private static final Path ROOT = Path.of("").toAbsolutePath().getParent();

    /** The tool modules, by their folder under the root. */
    private static final List<String> TOOLS =
            List.of("acceptance/legs", "dist/package-check", "ci-check");

    @Test
    void everyToolModuleIsInTheToolsProfileAndOnlyThere() throws Exception {
        final XPath xpath = XPathFactory.newInstance().newXPath();
        final List<String> profile = new ArrayList<>();
        final List<String> standard = new ArrayList<>();
        try (var poms = Files.walk(ROOT)) {
            for (final Path pom :
                    poms.filter(path -> path.getFileName().toString().equals("pom.xml"))
                            .filter(path -> !path.toString().contains("/target/"))
                            .filter(path -> !path.toString().contains("/node_modules/"))
                            .filter(path -> !path.toString().contains("/.claude/worktrees/"))
                            .toList()) {
                final Document document = parse(pom);
                standard.addAll(
                        modules(xpath, document, "/project/modules/module", pom.getParent()));
                profile.addAll(
                        modules(
                                xpath,
                                document,
                                "/project/profiles/profile[id='tools']/modules/module",
                                pom.getParent()));
            }
        }
        assertThat(profile)
                .as("the modules of the tools profile")
                .containsExactlyInAnyOrderElementsOf(TOOLS);
        assertThat(standard)
                .as("the standard reactor builds no tool module")
                .doesNotContainAnyElementsOf(TOOLS);
        for (final String tool : TOOLS) {
            assertThat(ROOT.resolve(tool).resolve("pom.xml")).as(tool).isRegularFile();
        }
    }

    private static Document parse(final Path pom) throws Exception {
        final var factory = DocumentBuilderFactory.newInstance();
        return factory.newDocumentBuilder().parse(pom.toFile());
    }

    /** The folders, relative to the root, that the expression's module entries name. */
    private static List<String> modules(
            final XPath xpath, final Document pom, final String expression, final Path base)
            throws XPathExpressionException {
        final NodeList nodes = (NodeList) xpath.evaluate(expression, pom, XPathConstants.NODESET);
        final List<String> folders = new ArrayList<>();
        for (int i = 0; i < nodes.getLength(); i++) {
            final Path folder = base.resolve(nodes.item(i).getTextContent().trim()).normalize();
            folders.add(ROOT.relativize(folder).toString());
        }
        return folders;
    }
}
