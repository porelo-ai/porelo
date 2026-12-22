package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.util.Set;
import java.util.TreeSet;
import org.fuin.porelo.shield.PlantedNamespaceRunnerUser;
import org.junit.jupiter.api.Test;

/**
 * Keeps the command that enters a task's network by a process id inside {@code TaskEntry}: every
 * other class enters through the entry, which asks whether the run goes on right before and whose
 * callers confirm the run again once the way in is fixed. A class uses {@code NamespaceRunner} when
 * it depends on it in any way; classes nested in one count for the top-level class they sit in.
 */
class NamespaceRunnerUsersTest {

    private static final String RUNNER = "org.fuin.porelo.shield.NamespaceRunner";

    /** The one class that may use it. */
    private static final Set<String> ALLOWED = Set.of("org.fuin.porelo.shield.TaskEntry");

    @Test
    void onlyTheTaskEntryBuildsAWayIntoATasksNetwork() {
        final Set<String> found = users(porelo());
        System.out.println("Users of NamespaceRunner: " + found);

        assertThat(found).as("the scan finds the known user").containsAll(ALLOWED);
        assertThat(found).as("users of NamespaceRunner").isEqualTo(ALLOWED);
    }

    @Test
    void aPlantedClassThatEntersByABareProcessIdFails() {
        final String file = PlantedNamespaceRunnerUser.class.getName().replace('.', '/') + ".class";
        final JavaClasses planted =
                new ClassFileImporter()
                        .withImportOption(
                                location ->
                                        ImportOption.Predefined.DO_NOT_INCLUDE_TESTS.includes(
                                                        location)
                                                || location.contains(file))
                        .importPackages("org.fuin.porelo");

        assertThat(users(planted))
                .as("the scan with the planted class")
                .contains(PlantedNamespaceRunnerUser.class.getName())
                .isNotEqualTo(ALLOWED);
    }

    /** The top-level classes, but the runner itself, that depend on it. */
    private static Set<String> users(final JavaClasses classes) {
        final Set<String> found = new TreeSet<>();
        for (final JavaClass type : classes) {
            final String top = topLevel(type.getName());
            if (RUNNER.equals(top)) {
                continue;
            }
            if (type.getDirectDependenciesFromSelf().stream()
                    .anyMatch(
                            dependency ->
                                    RUNNER.equals(
                                            topLevel(dependency.getTargetClass().getName())))) {
                found.add(top);
            }
        }
        return found;
    }

    private static String topLevel(final String name) {
        final int nested = name.indexOf('$');
        return nested < 0 ? name : name.substring(0, nested);
    }

    private static JavaClasses porelo() {
        return new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("org.fuin.porelo");
    }
}
