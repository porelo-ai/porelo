package org.fuin.porelo.wire;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.contracts.base.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests for {@link TaskProfile}: what a task recorded of its model, read back as it was meant. */
class TaskProfileTest {

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"false, false", "true, false", "false, true"})
    void sessionEndChoicesAreReadBackAndKeptThroughEdits(
            boolean stopOnExit, boolean endWithAgent, @TempDir Path dir) throws IOException {
        new TaskProfile(
                        TaskProfile.VERSION,
                        "agent-a",
                        TaskMode.AGENT,
                        null,
                        null,
                        "",
                        "deny",
                        null,
                        null,
                        null,
                        null,
                        0,
                        null,
                        TaskProfile.FROM_AGENT,
                        null,
                        null,
                        null,
                        null,
                        null,
                        stopOnExit,
                        endWithAgent)
                .writeTo(dir);

        final TaskProfile read = TaskProfile.readFrom(dir);
        assertThat(read).isNotNull();
        assertThat(read.stopOnExit()).isEqualTo(stopOnExit || endWithAgent);
        assertThat(read.endWithAgent()).isEqualTo(endWithAgent);
        read.withLabel("caption").withClearance("allow").writeTo(dir);
        assertThat(TaskProfile.readFrom(dir))
                .isEqualTo(read.withLabel("caption").withClearance("allow"));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(ViewKind.class)
    void theScreenATaskWasMadeWithIsReadBackAndKeptThroughEdits(ViewKind view, @TempDir Path dir)
            throws IOException {
        Files.writeString(
                dir.resolve(TaskProfile.FILE),
                "{\"version\":12,\"mode\":\"agent\",\"view\":\"" + view.wire() + "\"}");

        final TaskProfile read = TaskProfile.readFrom(dir);
        assertThat(read).isNotNull();
        assertThat(read.view()).isEqualTo(view);
        read.withLabel("caption").withClearance("allow").writeTo(dir);
        assertThat(TaskProfile.readFrom(dir)).extracting(TaskProfile::view).isEqualTo(view);
    }

    // Harm: a caption or a changed clearance takes away the name a person knows the task by.
    @Test
    void theReadableNameIsReadBackAndKeptThroughEdits(@TempDir Path dir) throws IOException {
        Files.writeString(
                dir.resolve(TaskProfile.FILE),
                "{\"version\":12,\"mode\":\"agent\",\"readable\":\"Analysis · #728\"}");

        final TaskProfile read = TaskProfile.readFrom(dir);
        assertThat(read).isNotNull();
        read.withLabel("caption").withClearance("allow").writeTo(dir);

        assertThat(TaskProfile.readFrom(dir))
                .extracting(TaskProfile::readable)
                .isEqualTo("Analysis · #728");
    }

    @Test
    void aProfileOfBeforeScreensHasNone(@TempDir Path dir) throws IOException {
        Files.writeString(dir.resolve(TaskProfile.FILE), "{\"version\":11,\"mode\":\"agent\"}");

        assertThat(TaskProfile.readFrom(dir)).isNotNull().extracting(TaskProfile::view).isNull();
    }

    @Test
    void aProfileWithoutSessionEndChoicesKeepsBothOff(@TempDir Path dir) throws IOException {
        Files.writeString(dir.resolve(TaskProfile.FILE), "{\"version\":11,\"mode\":\"agent\"}");

        final TaskProfile read = TaskProfile.readFrom(dir);
        assertThat(read).isNotNull();
        assertThat(read.stopOnExit()).isFalse();
        assertThat(read.endWithAgent()).isFalse();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(WhenSettled.class)
    void whatBecomesOfASettledTaskIsReadBackAndKeptThroughEdits(
            WhenSettled whenSettled, @TempDir Path dir) throws IOException {
        Files.writeString(
                dir.resolve(TaskProfile.FILE),
                "{\"version\":11,\"mode\":\"agent\",\"whenSettled\":\""
                        + whenSettled.wire()
                        + "\"}");

        final TaskProfile read = TaskProfile.readFrom(dir);
        assertThat(read).isNotNull();
        assertThat(read.whenSettled()).isEqualTo(whenSettled);
        assertThat(read.stopOnExit()).as("a session's end is another choice").isFalse();
        read.withLabel("caption").withClearance("allow").writeTo(dir);
        assertThat(TaskProfile.readFrom(dir))
                .isEqualTo(read.withLabel("caption").withClearance("allow"))
                .extracting(TaskProfile::whenSettled)
                .isEqualTo(whenSettled);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(
            strings = {"", ",\"whenSettled\":\"\"", ",\"whenSettled\":\"another word\""})
    void aProfileThatSaysNothingKnownOfItDoesNotEndByItself(String field, @TempDir Path dir)
            throws IOException {
        Files.writeString(
                dir.resolve(TaskProfile.FILE), "{\"version\":11,\"mode\":\"agent\"" + field + "}");

        final TaskProfile read = TaskProfile.readFrom(dir);
        assertThat(read).isNotNull();
        assertThat(read.whenSettled()).isNull();
    }

    @Test
    void changingACaptionOrClearanceKeepsTheRecordedSettingsHash(@TempDir Path dir)
            throws IOException {
        // Losing the hash in an ordinary edit erases the evidence for a later settings notice.
        Files.writeString(
                dir.resolve(TaskProfile.FILE),
                "{\"version\":9,\"mode\":\"shell\",\"settingsHash\":\"earlier-hash\"}");
        final TaskProfile read = TaskProfile.readFrom(dir);
        assertThat(read).as("the task record reads").isNotNull();
        read.withLabel("caption").withClearance("deny").writeTo(dir);
        final var saved =
                (java.util.Map<?, ?>) Json.parse(Files.readString(dir.resolve(TaskProfile.FILE)));
        assertThat(saved.get("settingsHash"))
                .as("the evidence survives both edits")
                .isEqualTo("earlier-hash");
    }

    @Test
    void aTasksModelAndWhereItCameFromAreReadBackAsRecorded(@TempDir Path dir) throws IOException {
        new TaskProfile(
                        TaskProfile.VERSION,
                        "agent-a",
                        TaskMode.UNATTENDED,
                        "do the work",
                        null,
                        "2026-11-08T00:00:00Z",
                        "deny",
                        null,
                        "provider-a",
                        "model-a",
                        null,
                        0,
                        null,
                        "project",
                        "Model A")
                .writeTo(dir);

        final TaskProfile read = TaskProfile.readFrom(dir);

        assertThat(read).as("the record is there").isNotNull();
        assertThat(read.modelFrom())
                .as("the row says the project chose it, not the start")
                .isEqualTo("project");
        assertThat(read.modelLabel()).as("the label the file gave it").isEqualTo("Model A");
        assertThat(read.model()).as("the model it runs on").isEqualTo("model-a");
    }

    @Test
    void aRecordFromBeforeSaysAModelCameFromTheStartAndNoneFromTheAgent(@TempDir Path dir)
            throws IOException {

        // Before the source was recorded only a start could name a model.
        final Path named = Files.createDirectories(dir.resolve("named"));
        Files.writeString(
                named.resolve(TaskProfile.FILE),
                "{\"version\":8,\"agent\":\"agent-a\",\"mode\":\"unattended\",\"model\":\"model-a\"}");
        final Path none = Files.createDirectories(dir.resolve("none"));
        Files.writeString(
                none.resolve(TaskProfile.FILE),
                "{\"version\":8,\"agent\":\"agent-a\",\"mode\":\"unattended\",\"model\":\"\"}");

        assertThat(TaskProfile.readFrom(named).modelFrom())
                .as("a model a task from before carries was its start's")
                .isEqualTo("start");
        assertThat(TaskProfile.readFrom(none).modelFrom())
                .as("a task from before without one runs on its agent's own")
                .isEqualTo("agent");
        assertThat(TaskProfile.readFrom(named).modelLabel()).as("nothing gave it a label").isNull();
    }

    @Test
    void aTasksEffortIsReadBackAsRecordedAndKeptThroughAnEdit(@TempDir Path dir)
            throws IOException {
        new TaskProfile(
                        TaskProfile.VERSION,
                        "agent-a",
                        TaskMode.UNATTENDED,
                        "do the work",
                        null,
                        "2026-11-08T00:00:00Z",
                        "deny",
                        null,
                        "provider-a",
                        null,
                        null,
                        0,
                        null,
                        TaskProfile.FROM_AGENT,
                        null,
                        null,
                        null,
                        null,
                        "high")
                .writeTo(dir);

        final TaskProfile read = TaskProfile.readFrom(dir);

        assertThat(read).as("the record is there").isNotNull();
        assertThat(read.effort()).as("the effort it was started with").isEqualTo("high");
        read.withLabel("caption").withClearance("allow").writeTo(dir);
        assertThat(TaskProfile.readFrom(dir).effort())
                .as("kept through both edits")
                .isEqualTo("high");
    }

    @Test
    void aRecordFromBeforeEffortsHasNone(@TempDir Path dir) throws IOException {
        Files.writeString(
                dir.resolve(TaskProfile.FILE),
                "{\"version\":11,\"agent\":\"agent-a\",\"mode\":\"unattended\"}");

        assertThat(TaskProfile.readFrom(dir).effort()).as("the agent ran on its own").isNull();
    }

    // Harm: a task brought back joins no conversation, or its peers never hear from it again.
    @Test
    void aTasksConversationIsReadBackAsItsStartNamedIt(@TempDir Path dir) throws IOException {
        new TaskProfile(
                        TaskProfile.VERSION,
                        "agent-a",
                        TaskMode.AGENT,
                        null,
                        null,
                        "2026-01-01T00:00:00Z",
                        "deny",
                        null,
                        null,
                        null,
                        null,
                        0,
                        null,
                        TaskProfile.FROM_AGENT,
                        null,
                        null,
                        null,
                        null,
                        null,
                        false,
                        false,
                        "plan-7")
                .writeTo(dir);

        final TaskProfile read = TaskProfile.readFrom(dir);

        assertThat(read).as("the record is there").isNotNull();
        assertThat(read.conversation()).as("as its start named it").isEqualTo("plan-7");
    }

    @Test
    void anEditedRecordKeepsTheTasksConversation() {
        final TaskProfile made =
                new TaskProfile(
                        TaskProfile.VERSION,
                        "agent-a",
                        TaskMode.AGENT,
                        null,
                        null,
                        "2026-01-01T00:00:00Z",
                        "deny",
                        null,
                        null,
                        null,
                        null,
                        0,
                        null,
                        TaskProfile.FROM_AGENT,
                        null,
                        null,
                        null,
                        null,
                        null,
                        false,
                        false,
                        "plan-7");

        assertThat(
                        java.util.Arrays.asList(
                                made.withLabel("caption").conversation(),
                                made.withClearance("allow").conversation()))
                .as("after a label and after a change of clearance")
                .containsExactly("plan-7", "plan-7");
    }

    @Test
    void aTaskStartedInNoConversationOrBeforeTheyWereRecordedHasNone(@TempDir Path dir)
            throws IOException {
        new TaskProfile(
                        TaskProfile.VERSION,
                        "agent-a",
                        TaskMode.AGENT,
                        null,
                        null,
                        "2026-01-01T00:00:00Z",
                        "deny",
                        null,
                        null,
                        null,
                        null,
                        0,
                        null,
                        TaskProfile.FROM_AGENT,
                        null,
                        null,
                        null,
                        null,
                        null,
                        false,
                        false,
                        null)
                .writeTo(dir);
        assertThat(TaskProfile.readFrom(dir).conversation()).as("its start named none").isNull();

        Files.writeString(
                dir.resolve(TaskProfile.FILE),
                "{\"version\":11,\"agent\":\"agent-a\",\"mode\":\"agent\"}");
        assertThat(TaskProfile.readFrom(dir).conversation()).as("recorded before").isNull();
    }
}
