package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.Dependency;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.fuin.porelo.app.parts.PlantedHistoryMethods;
import org.fuin.porelo.app.parts.PlantedReportsMethods;
import org.fuin.porelo.testing.DaemonFunctions;
import org.junit.jupiter.api.Test;

/**
 * Holds each method class of the daemon to its function of the contract: a class that serves one
 * function uses no method class that serves another, so that whoever changes one function touches
 * no class of another, and a function can be served over another transport, or left out, by itself.
 *
 * <p>A byte code scan of the daemon's package. Every class there whose name ends in {@code Methods}
 * is mapped to the function whose methods it registers, a class another registers through to that
 * one's function, and {@code McpTaskSockets} to the task socket's own; {@code TaskMethods}, which
 * registers the classes of the task functions, and {@code TypedMethods}, which every class
 * registers through, serve none. A use is a dependency of a mapped class, its nested classes
 * included, on another mapped class of another function. A class that answers the core's calls as
 * {@code TaskListings}, as the daemon hands one to it, counts as the core's, wherever it is
 * written. A constant the compiler copies into its user is no dependency in byte code, and is not
 * seen.
 *
 * <p>Only the mapped classes and those that implement {@code TaskListings} are checked: any other
 * class of the package, such as {@code TaskStart} or {@code RestartPasses}, is held to no function,
 * and a use of one, or a use made through one, is not seen.
 *
 * <p>The frozen list of uses, pairs of the calling and the called class, is empty and pinned to
 * that size: every use found fails.
 */
class FunctionClassesTest {

    private static final String DAEMON = "org.fuin.porelo.daemon";

    /** The function of the task core. */
    private static final String CORE = DaemonFunctions.CORE;

    /** Each method class of the daemon by its simple name, with the function it serves. */
    private static final Map<String, String> FUNCTIONS = DaemonFunctions.BY_CLASS;

    /** The classes named like method classes that serve no function. */
    private static final Set<String> SERVING_NONE = Set.of("TaskMethods");

    /** What the core's calls that other areas answer are answered through. */
    private static final String LISTINGS = DAEMON + ".TaskListings";

    /** The size of the frozen list. */
    private static final int FROZEN_BOUND = 0;

    /** The uses between two functions that are let be: none. */
    private static final Set<String> FROZEN = Set.of();

    @Test
    void noMethodClassUsesOneOfAnotherFunction() {
        assertThat(
                        FrozenList.differences(
                                uses(daemon(), FUNCTIONS),
                                FROZEN,
                                "is a use between two functions the frozen list does not name",
                                "is frozen but no longer found: take it off the list"))
                .as("uses between the method classes of two functions")
                .isEmpty();
    }

    @Test
    void theFrozenListStaysEmpty() {
        assertThat(FROZEN).as("the frozen list").hasSize(FROZEN_BOUND);
    }

    @Test
    void everyMethodClassOfTheDaemonServesTheFunctionItIsMappedTo() {
        final Set<String> named = new TreeSet<>();
        for (final JavaClass type : daemon()) {
            final String name = outer(type);
            if (type.getPackageName().equals(DAEMON)
                    && (name.endsWith("Methods") || "McpTaskSockets".equals(name))) {
                named.add(name);
            }
        }
        final Set<String> mapped = new TreeSet<>(FUNCTIONS.keySet());
        mapped.addAll(SERVING_NONE);

        assertThat(named)
                .as("the daemon's method classes, each mapped to its function or to none")
                .isEqualTo(mapped);
    }

    @Test
    void theClassTheDaemonHandsTheCoreForItsListingsCountsAsTheCores() {
        final Set<String> answering = new TreeSet<>();
        for (final JavaClass type : daemon()) {
            if (!type.isInterface() && CORE.equals(function(type, Map.of()))) {
                answering.add(outer(type));
            }
        }

        assertThat(answering)
                .as("the classes that hold an answer to the core's listings")
                .containsExactly("PoreloDaemon");
    }

    @Test
    void aPlantedUseBetweenTwoOtherFunctionsIsFound() {
        final Map<String, String> functions = new HashMap<>(FUNCTIONS);
        functions.put(PlantedHistoryMethods.class.getSimpleName(), "TaskHistory");
        functions.put(PlantedReportsMethods.class.getSimpleName(), "TaskReports");

        final Set<String> found =
                uses(
                        new ClassFileImporter()
                                .importClasses(
                                        PlantedHistoryMethods.class, PlantedReportsMethods.class),
                        functions);

        assertThat(found).containsExactly("PlantedHistoryMethods -> PlantedReportsMethods");
        assertThat(
                        FrozenList.differences(
                                found, FROZEN, "is not frozen", "is frozen but not found"))
                .as("what the rule says with the planted use")
                .contains("PlantedHistoryMethods -> PlantedReportsMethods is not frozen");
    }

    /**
     * Returns each use one mapped class makes of a mapped class of another function.
     *
     * @param classes The classes read.
     * @param functions Each class by its simple name, with its function.
     * @return Each use as {@code Caller -> Called}, by the classes' simple names.
     */
    private static Set<String> uses(
            final JavaClasses classes, final Map<String, String> functions) {
        final Set<String> found = new TreeSet<>();
        for (final JavaClass type : classes) {
            final String caller = outer(type);
            final String own = function(type, functions);
            if (own == null) {
                continue;
            }
            for (final Dependency dependency : type.getDirectDependenciesFromSelf()) {
                if (!dependency.getTargetClass().getPackageName().equals(type.getPackageName())) {
                    // A method class is package-private: one of the same name elsewhere is none.
                    continue;
                }
                final String called = outer(dependency.getTargetClass());
                final String theirs = functions.get(called);
                if (theirs != null && !theirs.equals(own)) {
                    found.add(caller + " -> " + called);
                }
            }
        }
        return found;
    }

    /** The function a class serves, the core's for one that answers its listings; null for none. */
    private static String function(final JavaClass type, final Map<String, String> functions) {
        return type.isAssignableTo(LISTINGS) ? CORE : functions.get(outer(type));
    }

    /** The simple name of a class's outermost class, so a nested class counts as its own. */
    private static String outer(final JavaClass type) {
        final String name = type.getName();
        final String simple = name.substring(name.lastIndexOf('.') + 1);
        final int nested = simple.indexOf('$');
        return nested < 0 ? simple : simple.substring(0, nested);
    }

    private static JavaClasses daemon() {
        return new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages(DAEMON);
    }
}
