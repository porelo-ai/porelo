package org.fuin.porelo.app;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaCodeUnitAccess;
import com.tngtech.archunit.core.domain.JavaConstructor;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Keeps the worker's command a test's choice alone: production starts the resolved local Porelo
 * binary, never an argv another class hands in.
 */
class ScannerImportRunCallerTest {

    private static final DescribedPredicate<JavaAccess<?>> GIVEN_COMMAND =
            DescribedPredicate.describe(
                    "a ScannerImportRun constructor that takes a command",
                    access ->
                            access.getTargetOwner().isEquivalentTo(ScannerImportRun.class)
                                    && access instanceof JavaCodeUnitAccess<?> unit
                                    && JavaConstructor.CONSTRUCTOR_NAME.equals(
                                            unit.getTarget().getName())
                                    && !unit.getTarget().getRawParameterTypes().isEmpty());

    private static final DescribedPredicate<JavaClass> THE_RUN_ITSELF =
            DescribedPredicate.describe(
                    "ScannerImportRun", type -> type.isEquivalentTo(ScannerImportRun.class));

    @Test
    void noProductionClassHandsTheWorkerACommand() {
        rule().check(porelo());
    }

    @Test
    void theScanCoversTheImporterThatStartsWorkers() {
        assertThat(porelo().contain(ScannerImports.class))
                .as("the class that starts workers is imported")
                .isTrue();
    }

    @Test
    void theRuleFindsAPlantedCall() {
        final JavaClasses planted = new ClassFileImporter().importClasses(HandsACommand.class);
        assertThatThrownBy(() -> rule().check(planted))
                .as("the rule on a class that hands the worker a command")
                .hasMessageContaining(HandsACommand.class.getSimpleName());
    }

    private static JavaClasses porelo() {
        return new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("org.fuin.porelo");
    }

    private static ArchRule rule() {
        return noClasses()
                .that(DescribedPredicate.not(THE_RUN_ITSELF))
                .should()
                .accessTargetWhere(GIVEN_COMMAND)
                .because("only a test chooses the worker's command");
    }

    /** A class that hands the worker a command of its own. */
    static final class HandsACommand {

        ScannerImportRun worker() {
            return new ScannerImportRun(List.of("/usr/bin/true"), Duration.ofSeconds(1));
        }
    }
}
