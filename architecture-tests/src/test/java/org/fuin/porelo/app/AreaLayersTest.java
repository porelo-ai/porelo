package org.fuin.porelo.app;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.library.Architectures.layeredArchitecture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import java.util.Map;
import org.fuin.porelo.app.base.PlantedLayerBreach;
import org.fuin.porelo.app.base.PlantedSigningUser;
import org.fuin.porelo.app.base.PlantedTaskStateUser;
import org.fuin.porelo.app.cli.PlantedCliBreach;
import org.fuin.porelo.app.kernel.PlantedKernelBreach;
import org.fuin.porelo.app.mailbox.PlantedMailboxBreach;
import org.fuin.porelo.app.signing.PlantedSigningBreach;
import org.fuin.porelo.app.taskstate.PlantedModelUser;
import org.fuin.porelo.app.unlisted.PlantedUnlisted;
import org.junit.jupiter.api.Test;

/**
 * Holds the area modules of the command line and the daemon to their boundaries: each area's
 * package may use only the areas its module's {@code pom.xml} declares, with no exception.
 *
 * <p>The layers are the modules' direct declarations among the app modules. {@code
 * app-test-support} is no layer here: it is kept off this module's class path ({@link
 * TestSupportAbsentTest}), so its own {@code TestSupportBoundariesTest} holds it to the areas its
 * {@code pom.xml} declares.
 */
class AreaLayersTest {

    private static final String APPS = "org.fuin.porelo.app";

    /** Each layer by its package; the command line's own package holds only itself. */
    private static final Map<String, String> LAYERS =
            Map.ofEntries(
                    Map.entry("App", APPS),
                    Map.entry("Account", APPS + ".account.."),
                    Map.entry("Kernel", APPS + ".kernel.."),
                    Map.entry("Cli", APPS + ".cli.."),
                    Map.entry("Signing", APPS + ".signing.."),
                    Map.entry("Mailbox", APPS + ".mailbox.."),
                    Map.entry("Base", APPS + ".base.."),
                    Map.entry("TaskState", APPS + ".taskstate.."),
                    Map.entry("Model", APPS + ".model.."),
                    Map.entry("Export", APPS + ".export.."),
                    Map.entry("Agents", APPS + ".agents.."),
                    Map.entry("Identity", APPS + ".identity.."),
                    Map.entry("Certify", APPS + ".certify.."),
                    Map.entry("Vault", APPS + ".vault.."),
                    Map.entry("Messaging", APPS + ".messaging.."),
                    Map.entry("Egress", APPS + ".egress.."),
                    Map.entry("Task", APPS + ".task.."),
                    Map.entry("Project", APPS + ".project.."),
                    Map.entry("Gate", APPS + ".gate.."),
                    Map.entry("Organization", APPS + ".organization.."));

    @Test
    void everyAreaUsesOnlyTheAreasItsModuleDeclares() {
        layers().check(areas());
    }

    @Test
    void everyClassOfTheAreasSitsInALayer() {
        inALayer().check(areas());
    }

    @Test
    void theImportHoldsEveryLayer() {
        final JavaClasses areas = areas();
        for (final Map.Entry<String, String> layer : LAYERS.entrySet()) {
            final String prefix = layer.getValue().replace("..", ".");
            assertThat(
                            areas.stream()
                                    .anyMatch(
                                            type ->
                                                    layer.getKey().equals("App")
                                                            ? type.getPackageName().equals(APPS)
                                                            : (type.getPackageName() + ".")
                                                                    .startsWith(prefix)))
                    .as("the layer %s holds classes", layer.getKey())
                    .isTrue();
        }
    }

    @Test
    void aBaseClassThatUsesATaskClassBreaksTheLayers() {
        assertThatThrownBy(() -> layers().check(areasWith(PlantedLayerBreach.class)))
                .as("the layers with a planted base class that uses the task area")
                .hasMessageContaining(PlantedLayerBreach.class.getName());
    }

    @Test
    void aKernelClassThatUsesTheContextBreaksTheLayers() {
        assertThatThrownBy(() -> layers().check(areasWith(PlantedKernelBreach.class)))
                .as("the layers with a planted kernel class that uses the context")
                .hasMessageContaining(PlantedKernelBreach.class.getName());
    }

    @Test
    void aCliClassThatUsesTheContextBreaksTheLayers() {
        assertThatThrownBy(() -> layers().check(areasWith(PlantedCliBreach.class)))
                .as("the layers with a planted class of app-cli that uses the context")
                .hasMessageContaining(PlantedCliBreach.class.getName());
    }

    @Test
    void aMailboxClassThatUsesTheContextBreaksTheLayers() {
        assertThatThrownBy(() -> layers().check(areasWith(PlantedMailboxBreach.class)))
                .as("the layers with a planted class of app-mailbox that uses the context")
                .hasMessageContaining(PlantedMailboxBreach.class.getName());
    }

    @Test
    void aBaseClassThatUsesTheTaskStateBreaksTheLayers() {
        assertThatThrownBy(() -> layers().check(areasWith(PlantedTaskStateUser.class)))
                .as("the layers with a planted base class that uses the task state")
                .hasMessageContaining(PlantedTaskStateUser.class.getName());
    }

    @Test
    void aBaseClassThatUsesSigningBreaksTheLayers() {
        assertThatThrownBy(() -> layers().check(areasWith(PlantedSigningUser.class)))
                .as("the layers with a planted base class that uses app-signing")
                .hasMessageContaining(PlantedSigningUser.class.getName());
    }

    @Test
    void aTaskStateClassThatUsesTheModelBreaksTheLayers() {
        assertThatThrownBy(() -> layers().check(areasWith(PlantedModelUser.class)))
                .as("the layers with a planted class of the task state that uses app-model")
                .hasMessageContaining(PlantedModelUser.class.getName());
    }

    @Test
    void aSigningClassThatUsesTheContextBreaksTheLayers() {
        assertThatThrownBy(() -> layers().check(areasWith(PlantedSigningBreach.class)))
                .as("the layers with a planted class of app-signing that uses the context")
                .hasMessageContaining(PlantedSigningBreach.class.getName());
    }

    @Test
    void aClassInAPackageOfNoLayerIsFound() {
        assertThatThrownBy(() -> inALayer().check(areasWith(PlantedUnlisted.class)))
                .as("the layer check with a planted class in a package no layer names")
                .hasMessageContaining(PlantedUnlisted.class.getName());
    }

    private static ArchRule layers() {
        return layeredArchitecture()
                .consideringOnlyDependenciesInLayers()
                .layer("App")
                .definedBy(LAYERS.get("App"))
                .layer("Account")
                .definedBy(LAYERS.get("Account"))
                .layer("Kernel")
                .definedBy(LAYERS.get("Kernel"))
                .layer("Cli")
                .definedBy(LAYERS.get("Cli"))
                .layer("Signing")
                .definedBy(LAYERS.get("Signing"))
                .layer("Mailbox")
                .definedBy(LAYERS.get("Mailbox"))
                .layer("Base")
                .definedBy(LAYERS.get("Base"))
                .layer("TaskState")
                .definedBy(LAYERS.get("TaskState"))
                .layer("Model")
                .definedBy(LAYERS.get("Model"))
                .layer("Export")
                .definedBy(LAYERS.get("Export"))
                .layer("Agents")
                .definedBy(LAYERS.get("Agents"))
                .layer("Identity")
                .definedBy(LAYERS.get("Identity"))
                .layer("Certify")
                .definedBy(LAYERS.get("Certify"))
                .layer("Vault")
                .definedBy(LAYERS.get("Vault"))
                .layer("Messaging")
                .definedBy(LAYERS.get("Messaging"))
                .layer("Egress")
                .definedBy(LAYERS.get("Egress"))
                .layer("Task")
                .definedBy(LAYERS.get("Task"))
                .layer("Project")
                .definedBy(LAYERS.get("Project"))
                .layer("Gate")
                .definedBy(LAYERS.get("Gate"))
                .layer("Organization")
                .definedBy(LAYERS.get("Organization"))
                .whereLayer("App")
                .mayNotBeAccessedByAnyLayer()
                .whereLayer("Account")
                .mayNotAccessAnyLayer()
                .whereLayer("Kernel")
                .mayOnlyAccessLayers("Account")
                .whereLayer("Cli")
                .mayOnlyAccessLayers("Account")
                .whereLayer("Signing")
                .mayOnlyAccessLayers("Account")
                .whereLayer("Mailbox")
                .mayOnlyAccessLayers("Kernel")
                .whereLayer("Base")
                .mayOnlyAccessLayers("Account", "Kernel")
                .whereLayer("TaskState")
                .mayOnlyAccessLayers("Account", "Kernel", "Cli", "Signing", "Mailbox", "Base")
                .whereLayer("Model")
                .mayOnlyAccessLayers(
                        "Account", "Kernel", "TaskState", "Mailbox", "Cli", "Signing", "Base")
                .whereLayer("Export")
                .mayOnlyAccessLayers("Account", "Kernel", "Cli", "Base")
                .whereLayer("Agents")
                .mayOnlyAccessLayers("Account", "Kernel", "Cli", "Base")
                .whereLayer("Identity")
                .mayOnlyAccessLayers("Account")
                .whereLayer("Certify")
                .mayOnlyAccessLayers("Account", "Identity")
                .whereLayer("Vault")
                .mayOnlyAccessLayers(
                        "Account", "Kernel", "Cli", "Signing", "Base", "Model", "Identity")
                .whereLayer("Messaging")
                .mayOnlyAccessLayers(
                        "Account", "Kernel", "TaskState", "Mailbox", "Cli", "Base", "Model")
                .whereLayer("Egress")
                .mayOnlyAccessLayers(
                        "Account", "Kernel", "TaskState", "Cli", "Base", "Model", "Agents")
                .whereLayer("Task")
                .mayOnlyAccessLayers(
                        "Account",
                        "Kernel",
                        "TaskState",
                        "Mailbox",
                        "Cli",
                        "Signing",
                        "Base",
                        "Model",
                        "Identity",
                        "Certify",
                        "Export",
                        "Agents",
                        "Vault",
                        "Messaging",
                        "Egress")
                .whereLayer("Project")
                .mayOnlyAccessLayers(
                        "Account",
                        "Kernel",
                        "TaskState",
                        "Mailbox",
                        "Cli",
                        "Signing",
                        "Base",
                        "Model",
                        "Identity",
                        "Agents",
                        "Vault",
                        "Messaging",
                        "Task")
                .whereLayer("Gate")
                .mayOnlyAccessLayers(
                        "Account",
                        "Kernel",
                        "TaskState",
                        "Cli",
                        "Signing",
                        "Base",
                        "Model",
                        "Messaging")
                .whereLayer("Organization")
                .mayOnlyAccessLayers("Account")
                .because("an area uses only the areas its module declares in its pom.xml");
    }

    private static ArchRule inALayer() {
        return classes()
                .that()
                .resideInAPackage(APPS + "..")
                .should()
                .resideInAnyPackage(LAYERS.values().toArray(String[]::new))
                .because("a package no layer names would escape the layers unseen");
    }

    private static JavaClasses areas() {
        return new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages(APPS);
    }

    /** The areas' main classes and one planted test class. */
    private static JavaClasses areasWith(final Class<?> planted) {
        final String file = planted.getName().replace('.', '/') + ".class";
        return new ClassFileImporter()
                .withImportOption(
                        location ->
                                ImportOption.Predefined.DO_NOT_INCLUDE_TESTS.includes(location)
                                        || location.contains(file))
                .importPackages(APPS);
    }
}
