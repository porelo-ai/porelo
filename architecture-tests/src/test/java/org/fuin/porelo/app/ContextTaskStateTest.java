package org.fuin.porelo.app;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.taskstate.TaskHistory;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.junit.jupiter.api.Test;

/** Keeps the context independent of the task state that is built from it. */
class ContextTaskStateTest {

    @Test
    void theContextDoesNotDependOnTaskState() {
        rule().check(main());
    }

    @Test
    void theImportHoldsTheContextAndTaskState() {
        assertThat(main().stream().map(JavaClass::getName))
                .as("the context and the task state it must not depend on are imported")
                .contains(
                        PoreloContext.class.getName(),
                        TaskRunner.class.getName(),
                        TaskReservations.class.getName(),
                        TaskIdentities.class.getName(),
                        TaskHistory.class.getName());
    }

    @Test
    void theRuleFindsAPlantedContextThatBuildsATaskRunner() {
        final JavaClasses planted = new ClassFileImporter().importClasses(PlantedContext.class);
        assertThatThrownBy(() -> rule().check(planted))
                .as("the rule on a context that builds its task runner")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(PlantedContext.class.getName())
                .hasMessageContaining(TaskRunner.class.getName());
    }

    private static ArchRule rule() {
        return noClasses()
                .that(
                        DescribedPredicate.describe(
                                "are the context or its planted copy",
                                type ->
                                        type.isEquivalentTo(PoreloContext.class)
                                                || type.isEquivalentTo(PlantedContext.class)))
                .should()
                .dependOnClassesThat()
                .belongToAnyOf(
                        TaskRunner.class,
                        TaskReservations.class,
                        TaskIdentities.class,
                        TaskHistory.class)
                .because("task state depends on the context, so the context must not depend on it");
    }

    private static JavaClasses main() {
        return new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("org.fuin.porelo.app.base", "org.fuin.porelo.app.taskstate");
    }

    /** A copy of the context's task-runner construction, which the context must not own. */
    record PlantedContext(PoreloContext context) {
        TaskRunner tasks() {
            return new TaskRunner(
                    context.runner(), context.paths(), context.runtime(), context::limits);
        }
    }
}
