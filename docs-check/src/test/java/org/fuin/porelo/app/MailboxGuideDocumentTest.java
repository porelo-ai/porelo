package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.app.messaging.MailboxGuide;
import org.junit.jupiter.api.Test;

/**
 * The user documentation of messages says what a task's mailbox does, and shows its guide word for
 * word.
 */
class MailboxGuideDocumentTest {

    @Test
    void anUnmatchedRoomMessageIsSilentBeforeSignatureChecks() throws IOException {
        // A false refusal promise leaves a person waiting for an answer that never comes.
        assertThat(Files.readString(Path.of("..", "doc", "messages.md")))
                .as("unmatched task messages are dropped silently before delivery checks")
                .contains("A task's message naming no task here reaches none, silently")
                .doesNotContain("project's tasks; anything else is held");
    }

    @Test
    void theUserDocumentationShowsTheTextAgentsAreGivenWordForWord() throws IOException {

        // What a person reads about it is what the agent is told, so the two cannot drift apart.
        final String documented = Files.readString(Path.of("..", "doc", "messages.md"));

        for (final String line : MailboxGuide.text().split("\n")) {
            assertThat(documented)
                    .as("doc/messages.md")
                    .contains(line.startsWith("#") ? "#" + line : line);
        }
    }
}
