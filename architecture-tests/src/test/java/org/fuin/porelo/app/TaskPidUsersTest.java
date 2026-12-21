package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaCodeUnit;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.fuin.porelo.app.task.PlantedGenericTaskPidUser;
import org.fuin.porelo.app.task.PlantedTaskPidUser;
import org.junit.jupiter.api.Test;

/**
 * Keeps a task's process out of every main class outside {@code org.fuin.porelo.runtime} and {@code
 * org.fuin.porelo.shield}: a caller asks whether the same run still goes on by its mark, and only
 * the shield's one way in enters a run by its process. A class uses {@code TaskPid} when it names
 * it, or calls or refers to a method or constructor that takes or hands one back, a type argument
 * of its return or parameter types included; classes nested in one count for the top-level class
 * they sit in.
 *
 * <p>The frozen list is empty and stays so: a class found outside the two fails.
 */
class TaskPidUsersTest {

    private static final String TASK_PID = "org.fuin.porelo.runtime.container.TaskPid";

    /** Where a task's process may be named. */
    private static final List<String> HOMES =
            List.of("org.fuin.porelo.runtime", "org.fuin.porelo.shield");

    /** Each class outside the two that uses it today: none. */
    private static final Set<String> FROZEN = Set.of();

    /** A known user inside the shield, which the scan without the homes must find. */
    private static final String KNOWN_HIT = "org.fuin.porelo.shield.TaskEntry";

    @Test
    void noClassOutsideTheRuntimeAndTheShieldUsesATasksProcess() {
        final Set<String> found = users(porelo(), HOMES);
        System.out.println("Users of TaskPid outside the runtime and the shield: " + found.size());
        found.forEach(name -> System.out.println("  " + name));

        assertThat(
                        FrozenList.differences(
                                found,
                                FROZEN,
                                "is not on the list",
                                "no longer uses it: take it off the list"))
                .as("main classes outside the runtime and the shield that use TaskPid")
                .isEmpty();
    }

    @Test
    void theFrozenListIsEmpty() {
        assertThat(FROZEN).as("the frozen users").isEmpty();
    }

    @Test
    void theScanFindsAKnownUserAndReadsTheApps() {
        final JavaClasses porelo = porelo();

        assertThat(users(porelo, List.of())).as("every user found").contains(KNOWN_HIT);
        assertThat(porelo.contain("org.fuin.porelo.app.egress.ShieldWatchCommand"))
                .as("the apps' classes are imported")
                .isTrue();
    }

    @Test
    void aPlantedTaskClassThatNamesAProcessFails() {
        assertThat(withPlanted(PlantedTaskPidUser.class))
                .as("the scan with the planted class")
                .containsExactly(PlantedTaskPidUser.class.getName() + " is not on the list");
    }

    @Test
    void aPlantedTaskClassThatReachesAProcessThroughAGenericTypeFails() {
        assertThat(withPlanted(PlantedGenericTaskPidUser.class))
                .as("the scan with the planted class")
                .containsExactly(PlantedGenericTaskPidUser.class.getName() + " is not on the list");
    }

    /** What the scan finds with one planted test class among the main classes. */
    private static List<String> withPlanted(final Class<?> plant) {
        final String file = plant.getName().replace('.', '/') + ".class";
        final JavaClasses planted =
                new ClassFileImporter()
                        .withImportOption(
                                location ->
                                        ImportOption.Predefined.DO_NOT_INCLUDE_TESTS.includes(
                                                        location)
                                                || location.contains(file))
                        .importPackages("org.fuin.porelo");
        return FrozenList.differences(
                users(planted, HOMES), FROZEN, "is not on the list", "is stale");
    }

    /** The top-level classes outside the homes given that use {@code TaskPid}. */
    private static Set<String> users(final JavaClasses classes, final List<String> homes) {
        final Set<String> found = new TreeSet<>();
        for (final JavaClass type : classes) {
            final String home = type.getPackageName();
            if (homes.stream().anyMatch(each -> home.equals(each) || home.startsWith(each + "."))) {
                continue;
            }
            final boolean names =
                    type.getDirectDependenciesFromSelf().stream()
                            .anyMatch(dependency -> taskPid(dependency.getTargetClass()));
            final boolean reaches =
                    type.getCodeUnitAccessesFromSelf().stream()
                            .anyMatch(
                                    access ->
                                            taskPid(access.getTarget().getRawReturnType())
                                                    || access.getTarget()
                                                            .resolveMember()
                                                            .map(TaskPidUsersTest::involves)
                                                            .orElse(false));
            if (names || reaches) {
                found.add(topLevel(type.getName()));
            }
        }
        return found;
    }

    /** Whether a method or constructor takes or hands back one, as a type argument too. */
    private static boolean involves(final JavaCodeUnit unit) {
        return Stream.concat(Stream.of(unit.getReturnType()), unit.getParameterTypes().stream())
                .flatMap(type -> type.getAllInvolvedRawTypes().stream())
                .anyMatch(TaskPidUsersTest::taskPid);
    }

    private static boolean taskPid(final JavaClass type) {
        return type.getBaseComponentType().getName().equals(TASK_PID);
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
