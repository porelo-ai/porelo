package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.core.project.McpEndpoint;
import org.fuin.porelo.gate.review.Right;
import org.fuin.porelo.gate.review.TaskParts;
import org.junit.jupiter.api.Test;

/** Which methods a task's socket carries, by its file's section and its recorded rights. */
class TaskMethodRightsTest {

    private static TaskParts with(final Right... rights) {
        return new TaskParts(TaskParts.Workspace.OWN, List.of(), true, Set.of(rights), false);
    }

    @Test
    void theFileAllowsWhatItsMethodsNameAndTheSignatureOnlyWhereItSignsForAService() {
        final McpEndpoint named =
                new McpEndpoint(List.of("Logs", "SignFor"), Map.of(), 1, 60, List.of());
        final McpEndpoint signing = new McpEndpoint(List.of(), Map.of(), 1, 60, List.of("example"));

        assertThat(TaskMethodRights.fileAllows(named, "Logs")).isTrue();
        assertThat(TaskMethodRights.fileAllows(named, "Tail")).isFalse();
        assertThat(TaskMethodRights.fileAllows(named, "SignFor"))
                .as("named among the methods, it signs for no service")
                .isFalse();
        assertThat(TaskMethodRights.fileAllows(signing, "SignFor")).isTrue();
        assertThat(TaskMethodRights.fileAllows(signing, "ToolsGranted")).isTrue();
        assertThat(TaskMethodRights.fileAllows(named, "ToolsGranted")).isFalse();
        assertThat(TaskMethodRights.fileAllows(named, "HandInFetched"))
                .as("a task that has an endpoint needs no key for it")
                .isTrue();
    }

    @Test
    void aWritingMethodNeedsItsRecordedRightAndAReadingOneReadsNoRecord() {
        // Harm: the file's section alone decided, so a task started to report could start tasks.
        final AtomicInteger read = new AtomicInteger();

        assertThat(TaskMethodRights.carries(() -> with(Right.REPORT), "Start")).isFalse();
        assertThat(TaskMethodRights.carries(() -> with(Right.START), "Start")).isTrue();
        assertThat(TaskMethodRights.carries(() -> null, "Report"))
                .as("a record that does not read holds none")
                .isFalse();
        assertThat(
                        TaskMethodRights.carries(
                                () -> {
                                    read.incrementAndGet();
                                    return null;
                                },
                                "Logs"))
                .isTrue();
        assertThat(read).as("a reading method reads no record").hasValue(0);
        assertThat(TaskMethodRights.WRITING).contains("Start", "Stop", "Done", "Report");
    }
}
