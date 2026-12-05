package org.fuin.porelo.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.SecurityClass;
import org.junit.jupiter.api.Test;

/** The mirrors a task image falls back to are the shared lists, as they stand. */
class MirrorListsTest {

    private static final Path SHARED = Path.of("..", ".github/actions/porelo-fetch/mirrors");

    @Test
    void theRenderedMirrorsAreTheSharedListsInOrder() throws Exception {
        final String rendered =
                Containerfile.render(
                        Project.builder()
                                .name("uc")
                                .description("")
                                .securityClass(SecurityClass.GUARDED)
                                .baseImage("ubuntu:24.04")
                                .imageSnippet(null)
                                .build());
        final List<String> mirrors =
                rendered.substring(
                                rendered.indexOf("porelo_fetch \\\n"),
                                rendered.indexOf("            ; \\\n"))
                        .lines()
                        .skip(1)
                        .map(line -> line.strip().split("'")[1])
                        .toList();

        assertThat(mirrors)
                .as("Ubuntu's, azure's first as the default, then Debian's")
                .containsExactlyElementsOf(
                        java.util.stream.Stream.concat(
                                        addresses("ubuntu.list").stream(),
                                        addresses("debian.list").stream())
                                .toList());
        assertThat(rendered).contains("URIs: " + addresses("debian-security.list").getLast() + "|");
    }

    @Test
    void aListThatIsMissingOrEmptyIsRefusedByName() {
        assertThatThrownBy(() -> MirrorLists.read("ubuntu.list", null))
                .hasMessageContaining("ubuntu.list")
                .hasMessageContaining("missing");
        assertThatThrownBy(() -> MirrorLists.read("ubuntu.list", list("# none\n\n")))
                .hasMessageContaining("ubuntu.list")
                .hasMessageContaining("names no mirror");
    }

    @Test
    void aLineThatCouldEndTheShellsQuotingIsRefused() {
        for (final String line :
                List.of(
                        "http://a.test/ubuntu/';touch x;'",
                        "http://a.test/ubuntu/|e",
                        "http://a.test/$(id)/",
                        "ftp://a.test/ubuntu/")) {
            assertThatThrownBy(() -> MirrorLists.read("ubuntu.list", list(line)))
                    .as(line)
                    .hasMessageContaining("no http(s) address");
        }
    }

    @Test
    void theLinesGoByPriorityAndOneWithoutComesLast() {
        assertThat(
                        MirrorLists.read(
                                "ubuntu.list",
                                list(
                                        "http://c.test/u/\nhttp://b.test/u/\tpriority:2\n"
                                                + "http://a.test/u/\tpriority:1\n")))
                .containsExactly("http://a.test/u/", "http://b.test/u/", "http://c.test/u/");
    }

    @Test
    void theJarDeclaresTheListsForTheNativeBinary() throws Exception {
        try (InputStream in =
                MirrorListsTest.class.getResourceAsStream(
                        "/META-INF/native-image/org.fuin.porelo/porelo-runtime/reachability-metadata.json")) {
            assertThat(in).isNotNull();
            assertThat(new String(in.readAllBytes(), StandardCharsets.UTF_8))
                    .contains("\"glob\": \"org/fuin/porelo/runtime/mirrors/*.list\"");
        }
    }

    private static InputStream list(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }

    private static List<String> addresses(String name) throws Exception {
        return Files.readAllLines(SHARED.resolve(name)).stream()
                .map(line -> line.split("\\s")[0])
                .toList();
    }
}
