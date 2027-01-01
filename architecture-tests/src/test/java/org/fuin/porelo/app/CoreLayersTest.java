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
import org.fuin.porelo.core.process.PlantedCredentialReach;
import org.fuin.porelo.core.process.PlantedRecordReach;
import org.fuin.porelo.core.process.PlantedUsageReach;
import org.fuin.porelo.core.project.PlantedFileFormatUse;
import org.fuin.porelo.core.project.PlantedForeignUse;
import org.fuin.porelo.core.project.PlantedProtocolUse;
import org.fuin.porelo.core.project.PlantedTransportUse;
import org.fuin.porelo.core.project.PlantedYamlUse;
import org.junit.jupiter.api.Test;

/**
 * Keeps core's domain records apart from the project file's format, the wire protocols, YAML and
 * the Foreign Function API; keeps the process side (process, hardening, net, config, feature) off
 * the records, the credentials and the usage records; and keeps core's packages free of cycles. The
 * records are what every area builds on; when they reach the file reader, a protocol or the process
 * side, every change to either rebuilds and retests all of it.
 */
class CoreLayersTest {

    private static final String CORE = "org.fuin.porelo.core";

    private static final String PROJECT = CORE + ".project";

    @Test
    void theProjectRecordsNameNeitherTheFileFormatNorAProtocol() {
        recordsStayApart().check(core());
    }

    @Test
    void theProjectRecordsParseNoYamlAndCallNoForeignFunction() {
        recordsStayPlain().check(core());
    }

    @Test
    void theProcessSideTakesNoRecordAndNoCredential() {
        processStaysApart().check(core());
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
                        CORE + ".UsageSums",
                        CORE + ".process.Command",
                        CORE + ".hardening.ProcessHardening",
                        CORE + ".net.TrustedCertificates",
                        CORE + ".config.XdgPaths",
                        CORE + ".feature.Features")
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
    void aRecordThatNamesTheTransportBreaksTheRule() {
        assertThatThrownBy(() -> recordsStayApart().check(coreWith(PlantedTransportUse.class)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(PlantedTransportUse.class.getName())
                .hasMessageContaining("org.fuin.porelo.contracts.http.HttpServer");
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
                        "org.fuin.porelo.contracts.http..",
                        "org.fuin.porelo.wire.adapter..")
                .because("the project's records are read by the file format, never the reverse");
    }

    @Test
    void aRecordThatParsesYamlBreaksTheRule() {
        assertThatThrownBy(() -> recordsStayPlain().check(coreWith(PlantedYamlUse.class)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(PlantedYamlUse.class.getName())
                .hasMessageContaining("org.yaml.snakeyaml.Yaml");
    }

    @Test
    void aRecordThatCallsAForeignFunctionBreaksTheRule() {
        assertThatThrownBy(() -> recordsStayPlain().check(coreWith(PlantedForeignUse.class)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(PlantedForeignUse.class.getName())
                .hasMessageContaining("java.lang.foreign.Arena");
    }

    @Test
    void aProcessClassThatTakesARecordBreaksTheRule() {
        assertThatThrownBy(() -> processStaysApart().check(coreWith(PlantedRecordReach.class)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(PlantedRecordReach.class.getName())
                .hasMessageContaining(PROJECT + ".Project");
    }

    @Test
    void aProcessClassThatTakesACredentialBreaksTheRule() {
        assertThatThrownBy(() -> processStaysApart().check(coreWith(PlantedCredentialReach.class)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(PlantedCredentialReach.class.getName())
                .hasMessageContaining(CORE + ".credential.Credential");
    }

    @Test
    void aProcessClassThatTakesTheUsageRecordsBreaksTheRule() {
        assertThatThrownBy(() -> processStaysApart().check(coreWith(PlantedUsageReach.class)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(PlantedUsageReach.class.getName())
                .hasMessageContaining(CORE + ".UsageSums");
    }

    private static ArchRule recordsStayPlain() {
        return noClasses()
                .that()
                .resideInAPackage(PROJECT)
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage("org.yaml..", "java.lang.foreign..")
                .because(
                        "the records are values; reading the file and the downcalls live beside them");
    }

    private static ArchRule processStaysApart() {
        return noClasses()
                .that()
                .resideInAnyPackage(
                        CORE + ".archive..",
                        CORE + ".process..",
                        CORE + ".hardening..",
                        CORE + ".net..",
                        CORE + ".config..",
                        CORE + ".feature..")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage(CORE, PROJECT + "..", CORE + ".credential..")
                .because("a change to the records must not rebuild the process side");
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
