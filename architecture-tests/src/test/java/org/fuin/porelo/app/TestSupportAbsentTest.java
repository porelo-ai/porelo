package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Keeps the areas' test helpers off this module's class path: they lie in the areas' package, and
 * every rule here that imports it would take them for main code of the areas.
 */
class TestSupportAbsentTest {

    /** The helpers of {@code apps/app-test-support}, by name. */
    private static final List<String> HELPERS =
            List.of(
                    "org.fuin.porelo.app.NoAccount",
                    "org.fuin.porelo.app.SocketPaths",
                    "org.fuin.porelo.app.TestSshAgent",
                    "org.fuin.porelo.app.TransportLogin",
                    "org.fuin.porelo.app.WatcherLeakGuard",
                    "org.fuin.porelo.app.YamlRoundTrip");

    @Test
    void noHelperOfTheAreasTestsCanBeLoaded() {
        for (final String helper : HELPERS) {
            assertThatThrownBy(() -> Class.forName(helper, false, getClass().getClassLoader()))
                    .as(helper)
                    .isInstanceOf(ClassNotFoundException.class);
        }
    }

    @Test
    void noHelperIsImportedWithTheAreas() {
        final var apps =
                new ClassFileImporter()
                        .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                        .importPackages("org.fuin.porelo.app");
        assertThat(apps.contain(PoreloContext.class)).as("the areas are imported").isTrue();
        assertThat(HELPERS).noneMatch(apps::contain);
    }
}
