package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaConstructorCall;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.util.List;
import java.util.stream.Stream;
import org.fuin.porelo.build.api.InstalledAdminWriter;
import org.fuin.porelo.build.api.InstalledBuildReader;
import org.fuin.porelo.build.api.InstalledDirectoryReader;
import org.fuin.porelo.build.api.Lending;
import org.junit.jupiter.api.Test;

/**
 * Every forge reader a person's program starts gets what holds the host's own forge. Harm guarded:
 * a command that cannot ask that forge at all, since a reader started without it refuses plain
 * http.
 */
class ForgeReaderLendingTest {

    private static final List<Class<?>> READERS =
            List.of(
                    InstalledBuildReader.class,
                    InstalledDirectoryReader.class,
                    InstalledAdminWriter.class);

    @Test
    void everyReaderAPersonsProgramStartsIsGivenALending() {
        final List<JavaConstructorCall> starts =
                starts(
                        new ClassFileImporter()
                                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                                .importPackages(
                                        "org.fuin.porelo.app",
                                        "org.fuin.porelo.daemon",
                                        "org.fuin.porelo.organization"));

        assertThat(starts.stream().map(call -> call.getTargetOwner().getName()).distinct())
                .as("the readers the scan finds started")
                .containsExactlyInAnyOrderElementsOf(READERS.stream().map(Class::getName).toList());
        assertThat(withoutLending(starts)).as("starts without a lending").isEmpty();
    }

    @Test
    void aStartWithoutALendingIsFound() {
        assertThat(withoutLending(starts(new ClassFileImporter().importClasses(Planted.class))))
                .as("the scan of a planted start")
                .singleElement()
                .asString()
                .contains("Planted");
    }

    private static List<JavaConstructorCall> starts(final JavaClasses classes) {
        return classes.stream()
                .flatMap(type -> type.getConstructorCallsFromSelf().stream())
                .filter(call -> READERS.stream().anyMatch(call.getTargetOwner()::isEquivalentTo))
                .toList();
    }

    private static List<String> withoutLending(final List<JavaConstructorCall> starts) {
        return starts.stream()
                .filter(call -> !lent(call.getTarget().getRawParameterTypes().stream()))
                .map(JavaConstructorCall::getDescription)
                .toList();
    }

    private static boolean lent(final Stream<JavaClass> parameters) {
        return parameters.anyMatch(type -> type.isEquivalentTo(Lending.class));
    }

    /** Starts a reader with nothing that holds the host's own forge. */
    static final class Planted {
        InstalledBuildReader start() {
            return new InstalledBuildReader("forge", org.fuin.porelo.wire.LimitFactors.DEFAULT);
        }
    }
}
