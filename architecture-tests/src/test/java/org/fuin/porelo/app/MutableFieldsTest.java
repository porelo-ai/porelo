package org.fuin.porelo.app;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.fields;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import org.fuin.porelo.app.base.PoreloContext;
import org.junit.jupiter.api.Test;

/**
 * Keeps every field a test may replace out of reach of other packages: no main class of the areas
 * has a public instance field that is not final.
 *
 * <p>Such a field is a seam, such as the reader that checks a file is root's; public, any module
 * that links the area could replace it, and a guard would pass on what the caller says.
 */
class MutableFieldsTest {

    @Test
    void noAreaClassHasAPublicMutableInstanceField() {
        rule().check(areas());
    }

    @Test
    void theImportHoldsTheAreas() {
        assertThat(areas().contain(PoreloContext.class)).as("the areas are imported").isTrue();
    }

    @Test
    void aPublicMutableFieldIsFound() {
        final JavaClasses planted = new ClassFileImporter().importClasses(Seam.class);
        assertThatThrownBy(() -> rule().check(planted))
                .as("the rule on a planted class with a public field that is not final")
                .hasMessageContaining(Seam.class.getName() + ".reader");
    }

    private static ArchRule rule() {
        return fields().that()
                .areDeclaredInClassesThat()
                .resideInAPackage("org.fuin.porelo.app..")
                .and()
                .areNotStatic()
                .and()
                .areNotFinal()
                .should()
                .notBePublic()
                .because("a public field that is not final is a seam any caller could replace");
    }

    private static JavaClasses areas() {
        return new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("org.fuin.porelo.app");
    }

    /** A class with a seam any caller could replace, as no area class may have. */
    static final class Seam {
        public Runnable reader = () -> {};
    }
}
