package org.fuin.porelo.dist;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Test;
import org.w3c.dom.NodeList;

/** Fedora ships {@code git subtree} apart from git, so the rpm has to ask for it by name. */
class GitSubtreePackageTest {

    private static final Path ROOT = Path.of("").toAbsolutePath().getParent().getParent();

    // Harm: a machine installed from the rpm alone fails the readiness report.
    @Test
    void theRpmRequiresGitSubtreeBesideGit() throws Exception {
        // Parsed, so that a line in a comment counts as none.
        final DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        final NodeList found =
                factory.newDocumentBuilder()
                        .parse(ROOT.resolve("dist/dist-rpm/pom.xml").toFile())
                        .getElementsByTagName("require");
        final List<String> required = new ArrayList<>();
        for (int i = 0; i < found.getLength(); i++) {
            required.add(found.item(i).getTextContent().strip());
        }

        assertThat(required).as("what the rpm requires").contains("git", "git-subtree");
    }
}
