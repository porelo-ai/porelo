package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaCodeUnit;
import com.tngtech.archunit.core.domain.JavaType;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * Keeps writers out of what a start says: its notices, its end, the lines made of them and the
 * daemon's answer are values, and none of these classes names {@link PrintWriter}, or a class that
 * is one. A class that takes, returns, holds, extends or calls one fails here, each by its own
 * check.
 *
 * <p>The start's own class {@code TaskLaunch} is not in the rule yet: the parts it hands writers to
 * still print their own text. {@code LaunchReporter} hands those parts their writers, and the
 * daemon answer hands one to the start's steps, so the members listed in {@link #EXCEPTIONS} are
 * named, each by class, name and parameter types; they go when those parts say notices, and the
 * rule then names {@code TaskLaunch} too. An exception that matches nothing any more fails, so the
 * list shrinks when one goes.
 */
class StartWritersTest {

    /** The start's classes that name no writer, with the classes nested in them. */
    private static final Set<String> START =
            Set.of(
                    "org.fuin.porelo.app.task.StartLines",
                    "org.fuin.porelo.app.task.StartResult",
                    "org.fuin.porelo.app.task.StartRefusal",
                    "org.fuin.porelo.app.task.Notice",
                    "org.fuin.porelo.app.task.StartNotices",
                    "org.fuin.porelo.app.task.LaunchReporter",
                    "org.fuin.porelo.daemon.StartAnswer");

    private static final String REPORTER = "org.fuin.porelo.app.task.LaunchReporter";

    private static final String ANSWER = "org.fuin.porelo.daemon.StartAnswer";

    /** What may still name a writer: the reporter's, the wrapper it makes and the answer's. */
    private static final Set<String> EXCEPTIONS =
            Set.of(
                    REPORTER + "#field out",
                    REPORTER + "#field err",
                    REPORTER + "#<init>(StartNotices,PrintWriter,PrintWriter) param",
                    REPORTER + "#out() return",
                    REPORTER + "#err() return",
                    REPORTER + "#reported(PrintWriter,StartSteps) param",
                    REPORTER + "#reported(PrintWriter,StartSteps) return",
                    REPORTER + "#reported(PrintWriter,StartSteps) access",
                    // The wrapper that reported() makes: the one nested class that is a writer.
                    REPORTER + "$1#extends",
                    REPORTER + "$1#<init>(Writer,boolean,StartSteps) access",
                    REPORTER + "$1#println(String) access",
                    ANSWER + "#writer() return",
                    ANSWER + "#writer() access");

    @Test
    void noClassOfTheStartNamesAWriter() {
        final List<String> found =
                hits(porelo(), StartWritersTest::inTheStart).stream()
                        .filter(hit -> !EXCEPTIONS.contains(hit))
                        .toList();

        assertThat(found).isEmpty();
    }

    @Test
    void everyExceptionStillMatchesSomething() {
        final Set<String> hit = new TreeSet<>(hits(porelo(), StartWritersTest::inTheStart));

        final Set<String> unused = new TreeSet<>(EXCEPTIONS);
        unused.removeAll(hit);

        assertThat(unused).as("exceptions that match nothing: remove them").isEmpty();
    }

    @Test
    void theRuleFindsEveryClassItNames() {
        final JavaClasses porelo = porelo();
        for (final String name : START) {
            assertThat(porelo.contain(name)).as("%s is imported", name).isTrue();
        }
    }

    @Test
    void eachCheckFindsItsOwnPlantedMember() {
        final JavaClasses planted =
                new ClassFileImporter()
                        .importClasses(
                                PlantedStartWriter.class,
                                PlantedStartWriter.Quiet.class,
                                PlantedStartWriter.Printing.class);
        final String home = PlantedStartWriter.class.getName();

        final Set<String> found = new TreeSet<>(hits(planted, type -> true));

        assertThat(found)
                .as("each member is caught by the one check that fits it, and by no other")
                .contains(
                        home + "#takes(PrintWriter) param",
                        home + "#gives() return",
                        home + "#prints() access",
                        home + "#field held",
                        home + "#takesSubclass(Quiet) param",
                        home + "#field many",
                        home + "#field supplier",
                        home + "#takesArray(PrintWriter[]) param",
                        home + "#takesGeneric(Supplier) param",
                        home + "#givesGeneric() return",
                        home + "#literal() literal",
                        home + "$Printing#extends")
                .doesNotContain(
                        home + "#takes(PrintWriter) return",
                        home + "#takes(PrintWriter) access",
                        home + "#gives() param",
                        home + "#gives() access",
                        home + "#prints() param",
                        home + "#prints() return",
                        home + "#literal() return",
                        home + "#literal() access",
                        home + "#givesGeneric() param")
                .allMatch(hit -> !hit.startsWith(home + "#clean"), "a clean member is not caught");
    }

    private static boolean inTheStart(final JavaClass type) {
        return START.stream()
                .anyMatch(
                        name ->
                                type.getName().equals(name)
                                        || type.getName().startsWith(name + "$"));
    }

    /** Whether a type is a writer, or an array of them, however deep. */
    private static boolean writer(final JavaClass type) {
        return type.getBaseComponentType().isAssignableTo(PrintWriter.class);
    }

    /**
     * Whether a type is or holds a writer: as itself, as an array's element, as a type argument.
     */
    private static boolean names(final JavaType type) {
        return type.getAllInvolvedRawTypes().stream().anyMatch(StartWritersTest::writer);
    }

    /** Every place of the selected classes that names a writer, as {@code class#member check}. */
    private static List<String> hits(
            final JavaClasses classes, final Predicate<JavaClass> selected) {
        final List<String> found = new ArrayList<>();
        for (final JavaClass type : classes) {
            if (!selected.test(type)) {
                continue;
            }
            final String name = type.getName();
            if (type.getRawSuperclass().filter(StartWritersTest::writer).isPresent()) {
                found.add(name + "#extends");
            }
            type.getFields().stream()
                    .filter(field -> names(field.getType()))
                    .forEach(field -> found.add(name + "#field " + field.getName()));
            for (final JavaCodeUnit unit : type.getCodeUnits()) {
                final String member = name + "#" + unit.getName() + "(" + parameters(unit) + ")";
                if (unit.getParameterTypes().stream().anyMatch(StartWritersTest::names)) {
                    found.add(member + " param");
                }
                if (names(unit.getReturnType())) {
                    found.add(member + " return");
                }
                if (unit.getReferencedClassObjects().stream()
                        .anyMatch(object -> writer(object.getValue()))) {
                    found.add(member + " literal");
                }
                if (unit.getAccessesFromSelf().stream()
                        .anyMatch(access -> writer(access.getTargetOwner()))) {
                    found.add(member + " access");
                }
            }
        }
        return found;
    }

    private static String parameters(final JavaCodeUnit unit) {
        return unit.getRawParameterTypes().stream()
                .map(JavaClass::getSimpleName)
                .collect(Collectors.joining(","));
    }

    private static JavaClasses porelo() {
        return new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("org.fuin.porelo");
    }
}
