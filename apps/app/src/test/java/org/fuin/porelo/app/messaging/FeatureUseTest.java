package org.fuin.porelo.app.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.fuin.porelo.core.feature.FeatureHolder;
import org.fuin.porelo.core.feature.FeatureLocks;
import org.fuin.porelo.core.feature.FeatureNeeds;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What the daemon holds of the installation's features for what its pass finds. Harm guarded: a
 * feature taken out under a running task that needs it, because the daemon held nothing for it; and
 * a feature held for a task long gone, so its removal is refused for nothing.
 */
class FeatureUseTest {

    @TempDir Path dir;

    private FeatureLocks locks;

    private FeatureUse use;

    @BeforeEach
    void installed() throws IOException {
        for (final String feature : List.of("filter", "forge", "matrix", "gvisor")) {
            Files.createFile(dir.resolve(feature + ".lock"));
            Files.createDirectory(dir.resolve(feature + ".d"));
        }
        locks = FeatureLocks.at(dir);
        use = new FeatureUse(new FeatureNeeds(locks, "porelod"));
    }

    private Optional<String> why(final String feature) throws IOException {
        final List<FeatureHolder> holders = locks.holders(feature).orElseThrow();
        assertThat(holders).hasSizeLessThanOrEqualTo(1);
        return holders.stream().map(holder -> holder.record().why()).findFirst();
    }

    // Harm: gVisor is taken away under a task that runs on it.
    @Test
    void gvisorIsHeldForEachTaskThatRunsOnItAndLetGoAfterTheLast() throws Exception {
        use.keep(
                Set.of("porelo-p-a", "porelo-p-b"),
                Set.of("porelo-p-a"),
                Set.of(),
                Optional.of(Set.of()),
                Map.of());
        assertThat(why("gvisor")).contains("runs 1 task");

        use.keep(Set.of("porelo-p-b"), Set.of(), Set.of(), Optional.of(Set.of()), Map.of());
        assertThat(why("gvisor")).isEmpty();
    }

    @Test
    void theFilterIsHeldForEachRunningTaskWhoseMessagesThePassScreens() throws Exception {
        use.keep(
                Set.of("porelo-p-a", "porelo-p-b", "porelo-p-c"),
                Set.of(),
                Set.of("porelo-p-a", "porelo-p-b", "porelo-p-stopped"),
                Optional.of(Set.of()),
                Map.of());

        assertThat(why("filter")).contains("screens the messages of 2 tasks");

        use.keep(
                Set.of("porelo-p-b"),
                Set.of(),
                Set.of("porelo-p-a", "porelo-p-b"),
                Optional.of(Set.of()),
                Map.of());
        assertThat(why("filter")).contains("screens the messages of 1 task");

        use.keep(
                Set.of(),
                Set.of(),
                Set.of("porelo-p-a", "porelo-p-b"),
                Optional.of(Set.of()),
                Map.of());
        assertThat(why("filter")).as("no task runs: the filter is let go").isEmpty();
    }

    @Test
    void theForgeIsHeldForEachRunningTaskThatHoldsAForgeToken() throws Exception {
        use.keep(
                Set.of("porelo-p-a", "porelo-p-b"),
                Set.of(),
                Set.of(),
                Optional.of(Set.of("porelo-p-a", "porelo-p-gone")),
                Map.of());
        assertThat(why("forge")).contains("lends forge tokens to 1 task");

        use.keep(
                Set.of("porelo-p-a", "porelo-p-b"), Set.of(), Set.of(), Optional.empty(), Map.of());
        assertThat(why("forge"))
                .as("the vault shut: what was held for a task still running stays held")
                .contains("lends forge tokens to 1 task");

        use.keep(Set.of("porelo-p-b"), Set.of(), Set.of(), Optional.empty(), Map.of());
        assertThat(why("forge")).as("its task no longer runs").isEmpty();
    }

    @Test
    void eachConversationHoldsTheFeatureItsSettingsNamed() throws Exception {
        use.keep(
                Set.of(),
                Set.of(),
                Set.of(),
                Optional.of(Set.of()),
                Map.of("chat\np", "matrix", "chat\nq", "matrix"));
        assertThat(why("matrix")).contains("polls 2 conversations");

        use.keep(Set.of(), Set.of(), Set.of(), Optional.of(Set.of()), Map.of());
        assertThat(why("matrix")).isEmpty();
    }

    @Test
    void aFeatureBeingTakenOutIsNotHeldAndIsHeldAgainAtThePassAfterTheRemoval() throws Exception {
        final var removal = (FeatureLocks.Taken) locks.take("filter");
        try (AutoCloseable taken = removal.lock()) {
            use.keep(
                    Set.of("porelo-p-a"),
                    Set.of(),
                    Set.of("porelo-p-a"),
                    Optional.of(Set.of()),
                    Map.of());
        }
        assertThat(why("filter")).isEmpty();

        use.keep(
                Set.of("porelo-p-a"),
                Set.of(),
                Set.of("porelo-p-a"),
                Optional.of(Set.of()),
                Map.of());
        assertThat(why("filter")).contains("screens the messages of 1 task");
    }
}
