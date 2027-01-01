package org.fuin.porelo.app.taskstate;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.core.project.TaskRuntime;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.wire.AppArmorProfile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests that a security label is claimed only where one confines a task, and that a task's record
 * says what its last start knew, never what an earlier one did.
 */
class TaskLacksTest {

    @TempDir Path dir;

    private final RecordingRuntime runtime = new RecordingRuntime();

    private boolean labelled(final String enforce, final AppArmorProfile.State profile)
            throws IOException {
        final Path file = dir.resolve("enforce");
        Files.deleteIfExists(file);
        if (enforce != null) {
            Files.writeString(file, enforce);
        }
        return TaskLacks.labelled(runtime.facts(), file, profile);
    }

    // Harm: a person is told a label confines a task on a machine where none does.
    @Test
    void aLabelIsInForceOnlyWhereTheKernelAndTheRuntimeBothApplyIt() throws Exception {
        for (final AppArmorProfile.State profile : AppArmorProfile.State.values()) {
            assertThat(labelled(null, profile))
                    .as("no SELinux, AppArmor %s", profile)
                    .isEqualTo(profile == AppArmorProfile.State.INSTALLED);
        }
        runtime.state().selinuxLabels = true;
        assertThat(labelled("1", AppArmorProfile.State.NOT_NEEDED)).isTrue();
        assertThat(labelled("0", AppArmorProfile.State.NOT_NEEDED)).as("permissive").isFalse();
        assertThat(labelled(null, AppArmorProfile.State.NOT_NEEDED)).isFalse();
        runtime.state().selinuxLabels = false;
        assertThat(labelled("1", AppArmorProfile.State.NOT_NEEDED))
                .as("the account's settings take the labels off")
                .isFalse();
    }

    // Harm: a task without a gate, a network block or its credentials kept outside, or one nothing
    // is known of, is taken for an ordinary one.
    @Test
    void aTaskIsWeakerWithoutADecisiveProtectionOrWithoutARecord() {
        for (final String runtime : List.of("standard", "gvisor")) {
            assertThat(TaskLacks.weaker(runtime, List.of())).as(runtime).isFalse();
            assertThat(TaskLacks.weaker(runtime, List.of("security_label")))
                    .as("%s without the label alone", runtime)
                    .isFalse();
            for (final String word : List.of("gate", "egress_enforced", "credentials_outside")) {
                assertThat(TaskLacks.weaker(runtime, List.of("security_label", word)))
                        .as("%s without %s", runtime, word)
                        .isTrue();
            }
            assertThat(TaskLacks.weaker(runtime, null)).as("%s, no record", runtime).isTrue();
        }
        assertThat(TaskLacks.weaker(null, List.of())).as("no runtime recorded").isTrue();
        assertThat(TaskLacks.weaker("another", List.of())).as("a runtime not known here").isTrue();
    }

    @Test
    void aGvisorTaskLacksTheLabelAndOneNothingRecordedIsUnknownNotComplete() throws Exception {
        assertThat(TaskLacks.read(dir)).isEmpty();

        TaskLacks.record(dir, TaskRuntime.GVISOR, runtime.facts());

        assertThat(TaskLacks.read(dir)).contains(List.of("security_label"));
        Files.writeString(dir.resolve(TaskLacks.FILE), "");
        assertThat(TaskLacks.read(dir)).as("it lacks nothing").contains(List.of());
    }
}
