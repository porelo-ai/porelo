package org.fuin.porelo.app;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import java.lang.reflect.RecordComponent;
import org.junit.jupiter.api.Test;

/**
 * Keeps shipped code from reading a record's components by reflection.
 *
 * <p>A native image answers {@code Class.getRecordComponents} only for a record whose accessors its
 * reflection metadata lists, and fails at run time for any other: the daemon's image would refuse
 * every call it reads that way, which no test on the JVM sees. What a record's components must be
 * is therefore proven by tests over the records, never read while porelod runs.
 */
class NoRecordComponentReflectionTest {

    private static final String PORELO = "org.fuin.porelo";

    @Test
    void noShippedClassReadsARecordsComponents() {
        rule().check(shipped());
    }

    @Test
    void theImportHoldsTheDaemon() {
        assertThat(shipped().stream().filter(type -> type.getPackageName().endsWith(".daemon")))
                .as("classes of the daemon are imported")
                .isNotEmpty();
    }

    @Test
    void theRuleFindsAPlantedReader() {
        final JavaClasses planted = new ClassFileImporter().importClasses(Reads.class);
        assertThatThrownBy(() -> rule().check(planted))
                .as("the rule on a class that reads a record's components")
                .hasMessageContaining(Reads.class.getName());
    }

    private static JavaClasses shipped() {
        return new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages(PORELO);
    }

    private static ArchRule rule() {
        return noClasses()
                .should()
                .callMethod(Class.class, "getRecordComponents")
                .orShould()
                .dependOnClassesThat()
                .areAssignableTo(RecordComponent.class)
                .because(
                        "a native image answers a record's components only where its metadata lists them");
    }

    /** A class that reads a record's components, as no shipped class may. */
    static final class Reads {
        static int count(final Class<? extends Record> type) {
            return type.getRecordComponents().length;
        }
    }
}
