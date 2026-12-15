package org.fuin.porelo.app.testsupport;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAnyPackage;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideOutsideOfPackage;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.fields;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import org.junit.jupiter.api.Test;

/**
 * Holds the test helpers to the areas their module declares and keeps their seams out of reach, as
 * {@code AreaLayersTest} and {@code MutableFieldsTest} do for the areas: those cannot import these
 * classes, which are kept off their class path.
 *
 * <p>A transitive dependency would let a helper use an area its {@code pom.xml} does not name; the
 * import here sees what the classes use.
 */
class TestSupportBoundariesTest {

    private static final String APPS = "org.fuin.porelo.app";

    private static final String OWN = APPS + ".testsupport..";

    @Test
    void theHelpersUseOnlyTheAreasTheirModuleDeclares() {
        layers().check(helpers());
    }

    @Test
    void noHelperHasAPublicMutableInstanceField() {
        fieldsRule().check(helpers());
    }

    @Test
    void theImportHoldsTheHelpers() {
        assertThat(helpers().contain(TestSshAgent.class)).as("the helpers are imported").isTrue();
    }

    @Test
    void aHelperThatUsesAnAreaItsModuleDoesNotDeclareIsFound() {
        assertThatThrownBy(() -> layers().check(helpersWith(PlantedAreaUse.class)))
                .as("the rule on a planted helper that uses the model area")
                .hasMessageContaining(PlantedAreaUse.class.getName());
    }

    @Test
    void aHelperWithAPublicMutableFieldIsFound() {
        assertThatThrownBy(() -> fieldsRule().check(helpersWith(PlantedSeam.class)))
                .as("the rule on a planted helper with a public field that is not final")
                .hasMessageContaining(PlantedSeam.class.getName() + ".reader");
    }

    private static ArchRule layers() {
        return classes()
                .that()
                .resideInAPackage(OWN)
                .should()
                .onlyDependOnClassesThat(
                        resideOutsideOfPackage(APPS + "..")
                                .or(
                                        resideInAnyPackage(
                                                OWN,
                                                APPS + ".kernel..",
                                                APPS + ".base..",
                                                APPS + ".organization..")))
                .because("the helpers use only the areas their module's pom.xml declares");
    }

    private static ArchRule fieldsRule() {
        return fields().that()
                .areDeclaredInClassesThat()
                .resideInAPackage(OWN)
                .and()
                .areNotStatic()
                .and()
                .areNotFinal()
                .should()
                .notBePublic()
                .because("a public field that is not final is a seam any caller could replace");
    }

    private static JavaClasses helpers() {
        return new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages(APPS + ".testsupport");
    }

    /** The helpers and one planted test class. */
    private static JavaClasses helpersWith(final Class<?> planted) {
        final String file = planted.getName().replace('.', '/') + ".class";
        return new ClassFileImporter()
                .withImportOption(
                        location ->
                                ImportOption.Predefined.DO_NOT_INCLUDE_TESTS.includes(location)
                                        || location.contains(file))
                .importPackages(APPS + ".testsupport");
    }

    /** A helper with a seam any caller could replace, as no helper may have. */
    static final class PlantedSeam {
        public Runnable reader = () -> {};
    }
}
