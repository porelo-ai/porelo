package org.fuin.porelo.app.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.app.FilterFixture;
import org.fuin.porelo.app.mailbox.FilterDirectory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Harm guarded: a filter not found, or the wrong one used, so a message goes out unfiltered. */
class FilterDirectoryTest {

    @TempDir Path dir;

    @Test
    void theFilterIsTheOneAdapterThatOffersTheService() throws IOException {
        final Path file = FilterFixture.install(dir, "any-name");

        assertThat(new FilterDirectory(List.of(dir)).executable()).isEqualTo(file);
    }

    @Test
    void anUnrelatedAdapterRefusedAsAWholeIsNotTakenForAFilterThatIsUnusable() {
        org.fuin.porelo.testing.Adapters.install(dir, "broken", "#!/bin/sh\necho not-json\n");

        assertThatThrownBy(() -> new FilterDirectory(List.of(dir)).executable())
                .isInstanceOf(FilterDirectory.Missing.class)
                .hasMessageContaining("no message filter is installed")
                .hasMessageNotContaining("broken");
    }

    @Test
    void noneInstalledAndTwoInstalledAreBothRefusedNamingWhy() throws IOException {
        assertThatThrownBy(() -> new FilterDirectory(List.of(dir)).executable())
                .isInstanceOf(FilterDirectory.Missing.class)
                .hasMessageContaining("no message filter is installed");

        FilterFixture.install(dir, "one");
        FilterFixture.install(dir, "two");

        assertThatThrownBy(() -> new FilterDirectory(List.of(dir)).executable())
                .isInstanceOf(FilterDirectory.Missing.class)
                .hasMessageContaining("more than one")
                .hasMessageContaining("one")
                .hasMessageContaining("two");
    }
}
