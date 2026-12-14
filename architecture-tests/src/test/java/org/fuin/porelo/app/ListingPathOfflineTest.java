package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition;
import java.nio.file.Path;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.gate.GateMode;
import org.fuin.porelo.gate.UpstreamDistance;
import org.junit.jupiter.api.Test;

/**
 * Keeps the listing of projects and tasks off the network: nothing on that path measures an
 * upstream.
 *
 * <p>Checked statically, not by watching a fake runner. The first version of this check asserted
 * that no "fetch" reached the injected runner - and a mutation that measured with a runner of its
 * own sailed straight past it, because the fake never saw the call. What has to be true is that
 * this code cannot reach the network at all, whichever runner it builds, and that is a question
 * about which methods it may call.
 *
 * <p>The whole reason the measuring lives on a timer: this list is re-read after every task start
 * and every approval, so a fetch hidden in it would turn ordinary use of the interface into traffic
 * nothing on screen accounts for.
 */
class ListingPathOfflineTest {

    @Test
    void nothingOnTheListingPathCanMeasureAnUpstream() {
        rule().check(apps());
    }

    @Test
    void theImportHoldsBothListings() {
        final JavaClasses apps = apps();
        assertThat(apps.contain("org.fuin.porelo.app.model.ProjectInventory"))
                .as("ProjectInventory is imported")
                .isTrue();
        for (final String part :
                java.util.List.of(
                        "ProjectRows",
                        "ProjectUsage",
                        "ProjectSummary",
                        "ProjectRepositorySummary")) {
            assertThat(apps.contain("org.fuin.porelo.app.model." + part))
                    .as("%s, a part of the project listing, is imported", part)
                    .isTrue();
        }
        assertThat(apps.contain("org.fuin.porelo.app.model.TaskInventory"))
                .as("TaskInventory is imported")
                .isTrue();
    }

    @Test
    void theRuleFindsAPlantedMeasurement() {
        final JavaClasses planted = new ClassFileImporter().importClasses(ProjectInventory.class);
        assertThatThrownBy(() -> rule().check(planted))
                .as("the rule on a listing that measures")
                .hasMessageContaining(ProjectInventory.class.getName());
    }

    private static JavaClasses apps() {
        return new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("org.fuin.porelo.app");
    }

    private static ArchRule rule() {
        return ArchRuleDefinition.noClasses()
                .that()
                .haveSimpleName("ProjectInventory")
                .or()
                .haveSimpleName("ProjectRows")
                .or()
                .haveSimpleName("ProjectUsage")
                .or()
                .haveSimpleName("ProjectSummary")
                .or()
                .haveSimpleName("ProjectRepositorySummary")
                .or()
                .haveSimpleName("TaskInventory")
                .should()
                .callMethodWhere(
                        DescribedPredicate.describe(
                                "measures an upstream over the network",
                                target ->
                                        target.getTarget()
                                                .getOwner()
                                                .getName()
                                                .equals(UpstreamDistance.class.getName())))
                .because(
                        "listing projects must never reach the network; measuring happens on a"
                                + " timer in UpstreamWatch and is only read back here");
    }

    /** A listing that measures, as none may. */
    static final class ProjectInventory {
        static Object list(final CommandRunner runner, final Path mirror, final GateMode mode) {
            return UpstreamDistance.measure(runner, mirror, mode);
        }
    }
}
