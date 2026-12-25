package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.app.base.PoreloContext;
import org.junit.jupiter.api.Test;

/**
 * Keeps the areas' test helpers off this module's class path: they lie under the areas' packages,
 * and every rule here that imports them would take them for main code of the areas.
 */
class TestSupportAbsentTest {

    /** The helpers of {@code apps/app-test-support}, by name. */
    private static final List<String> HELPERS =
            List.of(
                    "org.fuin.porelo.app.testsupport.NoAccount",
                    "org.fuin.porelo.app.testsupport.NetworkServicesStandIn",
                    "org.fuin.porelo.app.testsupport.RulesLoadedAsPrepared",
                    "org.fuin.porelo.app.testsupport.SocketPaths",
                    "org.fuin.porelo.app.testsupport.TestSshAgent",
                    "org.fuin.porelo.app.testsupport.TransportLogin",
                    "org.fuin.porelo.app.testsupport.WatcherLeakGuard",
                    "org.fuin.porelo.app.testsupport.YamlRoundTrip");

    @Test
    void noHelperOfTheAreasTestsCanBeLoaded() {
        for (final String helper : HELPERS) {
            assertThatThrownBy(() -> Class.forName(helper, false, getClass().getClassLoader()))
                    .as(helper)
                    .isInstanceOf(ClassNotFoundException.class);
        }
    }

    @Test
    void everyNamedHelperExists() {

        // A name that no longer exists can never be loaded, so the checks above would pass on it.
        final Path sources = RepositoryFiles.root().resolve("apps/app-test-support/src/main/java");
        for (final String helper : HELPERS) {
            assertThat(sources.resolve(helper.replace('.', '/') + ".java"))
                    .as("%s names a helper of apps/app-test-support", helper)
                    .isRegularFile();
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
