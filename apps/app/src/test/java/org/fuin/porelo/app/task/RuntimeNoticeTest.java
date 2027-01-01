package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.contracts.http.Caller;
import org.fuin.porelo.core.config.XdgPaths;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests the notice before the first task under a runtime with less protection. Harm: a person
 * starts such tasks and was never told, or is told of every start until nobody reads it.
 */
class RuntimeNoticeTest {

    private static final List<String> TWO = List.of("gate", "egress_enforced");

    @TempDir Path dir;

    private PoreloPaths paths() {
        return new PoreloPaths(
                new XdgPaths(
                        dir.resolve("config"),
                        dir.resolve("data"),
                        dir.resolve("state"),
                        dir.resolve("run"),
                        dir),
                dir.resolve("bin"));
    }

    @Test
    void itIsDueOnceForARuntimeAndAgainOnlyForOtherMissingProtections() throws Exception {
        final RuntimeNotice first = RuntimeNotice.due(paths(), "another", TWO).orElseThrow();
        assertThat(first.line())
                .isEqualTo(
                        "porelo: tasks here run under another, without a network block and without"
                                + " a git gate. This is said once.");

        first.said(paths(), first.id());

        assertThat(RuntimeNotice.due(paths(), "another", List.of("egress_enforced", "gate")))
                .as("the same protections in another order")
                .isEmpty();
        assertThat(RuntimeNotice.due(paths(), "third", TWO)).as("another runtime").isPresent();
        final RuntimeNotice other =
                RuntimeNotice.due(paths(), "another", List.of("gate")).orElseThrow();
        other.said(paths(), other.id());
        assertThat(Files.readAllLines(paths().xdg().state().resolve("runtime-notices")))
                .as("one line for each runtime")
                .containsExactly("another gate");
    }

    @Test
    void anIdOfAnotherNoticeKeepsNothing() throws Exception {
        final RuntimeNotice due = RuntimeNotice.due(paths(), "another", TWO).orElseThrow();

        due.said(paths(), "another gate");
        due.said(paths(), "");

        assertThat(RuntimeNotice.due(paths(), "another", TWO)).as("still owed").isPresent();
    }

    @Test
    void aStandardOrGvisorTaskIsNeverSpokenOf() {
        assertThat(RuntimeNotice.due(paths(), "standard", List.of())).isEmpty();
        assertThat(RuntimeNotice.due(paths(), "standard", List.of("security_label"))).isEmpty();
        assertThat(RuntimeNotice.due(paths(), "gvisor", List.of("security_label"))).isEmpty();
    }

    // Harm: a task marks as said what the person was never shown.
    @Test
    void onlyThePersonsOwnStartKeepsItAndOnlyByTheIdOfThatStartsNotice() throws Exception {
        final Caller person = new Caller.Owner("person");
        final String own = RuntimeNotice.due(paths(), "another", TWO).orElseThrow().id();

        RuntimeNotice.shown(paths(), new Caller.Task("uc", "porelo-uc-lead"), own, "another", TWO);
        assertThat(RuntimeNotice.due(paths(), "another", TWO)).as("a task's word").isPresent();
        RuntimeNotice.shown(paths(), person, "invented", "another", TWO);
        assertThat(RuntimeNotice.due(paths(), "another", TWO)).as("an invented id").isPresent();
        RuntimeNotice.shown(paths(), person, null, "another", TWO);
        assertThat(RuntimeNotice.due(paths(), "another", TWO)).as("no id").isPresent();

        RuntimeNotice.shown(paths(), person, own, "another", TWO);
        assertThat(RuntimeNotice.due(paths(), "another", TWO)).as("its own id").isEmpty();

        RuntimeNotice.shown(paths(), person, own, "another", List.of("gate"));
        assertThat(RuntimeNotice.due(paths(), "another", List.of("gate")))
                .as("a stale id: the task lacks something else by now")
                .isPresent();
    }
}
