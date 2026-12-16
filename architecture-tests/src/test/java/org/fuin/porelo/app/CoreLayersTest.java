package org.fuin.porelo.app;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import org.fuin.porelo.core.project.PlantedFileFormatUse;
import org.fuin.porelo.core.project.PlantedProtocolUse;
import org.fuin.porelo.core.project.PlantedTransportUse;
import org.junit.jupiter.api.Test;

/**
 * Keeps core's domain records apart from the project file's format and from the wire protocols, and
 * core's packages free of cycles. The records are what every area builds on; when they reach the
 * file reader or the adapter protocol, every change to either rebuilds and retests all of it.
 */
class CoreLayersTest {

    private static final String CORE = "org.fuin.porelo.core";

    private static final String PROJECT = CORE + ".project";

    @Test
    void theProjectRecordsNameNeitherTheFileFormatNorAProtocol() {
        recordsStayApart().check(core());
    }

    @Test
    void coresPackagesAreFreeOfCycles() {
        cycleFree().check(core());
    }

    @Test
    void theImportHoldsCoresMainClassesWithoutPlantedClasses() {
        assertThat(core())
                .as("core's main bytecode without test fixtures")
                .extracting(JavaClass::getName)
                .contains(
                        PROJECT + ".Project",
                        PROJECT + ".file.ProjectReader",
                        CORE + ".credential.CredentialRegistry",
                        CORE + ".process.Command")
                .noneMatch(name -> name.contains(".Planted"));
    }

    @Test
    void aRecordThatReadsTheFileBreaksTheRule() {
        assertThatThrownBy(() -> recordsStayApart().check(coreWith(PlantedFileFormatUse.class)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(PlantedFileFormatUse.class.getName())
                .hasMessageContaining(PROJECT + ".file.ProjectReader");
    }

    @Test
    void aRecordThatNamesTheAdapterProtocolBreaksTheRule() {
        assertThatThrownBy(() -> recordsStayApart().check(coreWith(PlantedProtocolUse.class)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(PlantedProtocolUse.class.getName())
                .hasMessageContaining("org.fuin.porelo.wire.adapter.AdapterDescription");
    }

    @Test
    void aRecordThatNamesTheVarlinkTransportBreaksTheRule() {
        assertThatThrownBy(() -> recordsStayApart().check(coreWith(PlantedTransportUse.class)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(PlantedTransportUse.class.getName())
                .hasMessageContaining("org.fuin.porelo.wire.varlink.VarlinkServer");
    }

    @Test
    void aRecordThatReadsTheFileClosesACycle() {
        assertThatThrownBy(() -> cycleFree().check(coreWith(PlantedFileFormatUse.class)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("Cycle detected")
                .hasMessageContaining(PlantedFileFormatUse.class.getName());
    }

    private static ArchRule recordsStayApart() {
        return noClasses()
                .that()
                .resideInAPackage(PROJECT)
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage(
                        PROJECT + ".file..",
                        "org.fuin.porelo.wire.varlink..",
                        "org.fuin.porelo.wire.adapter..")
                .because("the project's records are read by the file format, never the reverse");
    }

    private static ArchRule cycleFree() {
        return slices().matching(CORE + ".(**)").should().beFreeOfCycles();
    }

    private static JavaClasses core() {
        return new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages(CORE);
    }

    /** Core's main bytecode with one planted test class beside it. */
    private static JavaClasses coreWith(final Class<?> planted) {
        final String file = planted.getName().replace('.', '/') + ".class";
        return new ClassFileImporter()
                .withImportOption(
                        location ->
                                ImportOption.Predefined.DO_NOT_INCLUDE_TESTS.includes(location)
                                        || location.contains(file))
                .importPackages(CORE);
    }
}
