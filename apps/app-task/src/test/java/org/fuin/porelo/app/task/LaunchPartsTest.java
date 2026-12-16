package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.core.config.RealAccount;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Launch composition defers guarded project access until a file is requested. */
class LaunchPartsTest {

    @Test
    void compositionDoesNotReadGuardedParts() {
        assertThatCode(() -> LaunchParts.of(PoreloContext.UNSET)).doesNotThrowAnyException();
    }

    @Test
    void projectFilesRefuseTheUnassignedContextWhenUsed(@TempDir Path dir) {
        final LaunchParts parts = LaunchParts.of(PoreloContext.UNSET);

        assertThatThrownBy(() -> parts.projectFiles().apply(dir.resolve("project.yml")))
                .isInstanceOf(RealAccount.Refused.class)
                .hasMessageContaining("its project reader");
    }
}
