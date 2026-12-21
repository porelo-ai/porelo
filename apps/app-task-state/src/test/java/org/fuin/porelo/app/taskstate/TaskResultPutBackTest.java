package org.fuin.porelo.app.taskstate;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A taken file goes back into the box when its hard link back is refused, as the kernel's
 * protected_hardlinks refuses the host account a link to a file the agent's subordinate id owns.
 */
class TaskResultPutBackTest {
    @TempDir Path dir;

    /** A link step that is refused as protected_hardlinks refuses it. */
    private static final TaskResult.Linking REFUSED =
            (link, existing) -> {
                throw new FileSystemException(
                        link.toString(), existing.toString(), "Operation not permitted");
            };

    @Test
    void aFileWhoseLinkBackIsRefusedIsMovedBackIntoTheBox() throws IOException {
        // Deleted instead, a take on request would lose the agent's file during its run.
        final Path held = Files.writeString(dir.resolve("held"), "taken");
        final Path file = dir.resolve("idea.json");

        TaskResult.putBack(held, file, REFUSED);

        assertThat(file).as("the agent's file is back in its box").hasContent("taken");
        assertThat(held).doesNotExist();
    }

    @Test
    void aFileWhoseLinkBackIsRefusedLeavesOneTheAgentWroteMeanwhile() throws IOException {
        // A move that replaced would put the older file over the agent's newer one.
        final Path held = Files.writeString(dir.resolve("held"), "taken");
        final Path file = Files.writeString(dir.resolve("idea.json"), "written meanwhile");

        TaskResult.putBack(held, file, REFUSED);

        assertThat(file).hasContent("written meanwhile");
        assertThat(held).doesNotExist();
    }
}
