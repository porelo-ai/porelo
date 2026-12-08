package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * Tests for {@link Underway}: a step moved before the one that settles its input must not go on
 * with "none" (no workspace, so a task starts without its gate).
 */
class UnderwayTest {

    @Test
    void aValueReadBeforeItsStepSettledItFailsAndNamesIt() {
        final Underway underway = new Underway();

        assertThatThrownBy(underway::workspace)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("workspace is read before the step that settles it");
        assertThatThrownBy(underway::gated)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("gated");
        assertThatThrownBy(underway::project)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("project");
    }

    @Test
    void aValueSettledAsNoneReadsBackAsNone() {
        final Underway underway = new Underway();

        underway.workspace(null);
        underway.previewRefusal(null);
        underway.issued(null);

        assertThat(underway.workspace()).isNull();
        assertThat(underway.previewRefusal()).isNull();
        assertThat(underway.issued()).isNull();
    }

    @Test
    void aSettledValueReadsBackAsTheLastOneSet() {
        final Underway underway = new Underway();

        underway.gated(true);
        underway.projectFile(Path.of("first.yml"));
        underway.projectFile(Path.of("judged.yml"));

        assertThat(underway.gated()).isTrue();
        assertThat(underway.projectFile()).isEqualTo(Path.of("judged.yml"));
    }

    @Test
    void aNewUnderwayHoldsNothingOfTheLast() {
        final Underway last = new Underway();
        last.gated(true);

        final Underway next = new Underway();

        assertThatThrownBy(next::gated).isInstanceOf(IllegalStateException.class);
    }
}
