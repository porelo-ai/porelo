package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.app.messaging.TaskGuideText;
import org.junit.jupiter.api.Test;

/** The user documentation shows the text a task's agent is given, word for word. */
class TaskGuideDocumentTest {

    @Test
    void theUserDocumentationShowsTheTextAgentsAreGivenWordForWord() throws IOException {
        final String documented = Files.readString(Path.of("..", "doc", "running.md"));

        for (final String line : TaskGuideText.text(false).split("\n")) {
            assertThat(documented)
                    .as("doc/running.md")
                    .contains(line.startsWith("#") ? "#" + line : line);
        }
    }

    @Test
    void theUserDocumentationShowsTheReadOnlyAndGivenPartsWordForWord() throws IOException {
        final String documented = Files.readString(Path.of("..", "doc", "running.md"));
        final String part =
                TaskGuideText.text(
                                false,
                                java.util.Map.of(),
                                new TaskGuideText.Reading(List.of("REPOSITORY"), true),
                                "NAME",
                                List.of("FILE"),
                                null)
                        .substring(TaskGuideText.text(false).length());

        for (final String line : part.split("\n")) {
            assertThat(documented).as("doc/running.md").contains(line);
        }
    }

    @Test
    void theUserDocumentationShowsTheEndpointsPartWordForWord() throws IOException {
        final String documented = Files.readString(Path.of("..", "doc", "running.md"));
        final String before = TaskGuideText.text(false);
        final String part =
                TaskGuideText.text(
                                false,
                                java.util.Map.of(),
                                null,
                                null,
                                new TaskGuideText.Endpoint(
                                        "porelo-shop-fix", List.of("List", "Done", "Report"), 2))
                        .substring(before.length());

        for (final String line : part.split("\n")) {
            assertThat(documented)
                    .as("doc/running.md")
                    .contains(line.startsWith("#") ? "##" + line : line);
        }
    }
}
