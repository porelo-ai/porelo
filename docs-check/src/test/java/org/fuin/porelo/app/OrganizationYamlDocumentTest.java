package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;
import org.fuin.porelo.app.testsupport.YamlRoundTrip;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

/** The project file page's complete examples keep their comments through the tolerant composer. */
class OrganizationYamlDocumentTest {

    @Test
    void validDocumentedYamlKeepsItsComments() throws Exception {
        final String page = Files.readString(Path.of("..", "doc", "project-file.md"));
        final var blocks = Pattern.compile("```yaml\\n(.*?)```", Pattern.DOTALL).matcher(page);
        int valid = 0;
        while (blocks.find()) {
            final String example = blocks.group(1);
            try {
                new Yaml().load(example);
            } catch (org.yaml.snakeyaml.error.YAMLException invalid) {
                continue;
            }
            YamlRoundTrip.assertKept(example);
            valid++;
        }
        assertThat(valid)
                .as(
                        "the page's complete project, repository image and repository settings examples")
                .isEqualTo(3);
    }
}
