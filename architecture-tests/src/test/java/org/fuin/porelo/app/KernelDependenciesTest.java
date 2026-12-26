package org.fuin.porelo.app;

import static com.tngtech.archunit.core.domain.Dependency.Predicates.dependencyTarget;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAnyPackage;
import static com.tngtech.archunit.lang.conditions.ArchConditions.onlyHaveDependenciesWhere;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.Dependency;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaFieldAccess;
import com.tngtech.archunit.core.domain.JavaMethodCall;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.fuin.porelo.app.kernel.PlantedKernelAdapter;
import org.fuin.porelo.app.kernel.PlantedKernelAdapterAccesses;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Keeps the kernel's bytecode dependencies to locations, reads and values. A library can hide a
 * file write or process start from {@link KernelScanTest}, so its package is admitted only when its
 * classes do neither; mixed packages contribute named classes alone.
 */
class KernelDependenciesTest {

    private static final String KERNEL = "org.fuin.porelo.app.kernel";

    private static final String ADAPTER_DIRECTORY = "org.fuin.porelo.wire.adapter.AdapterDirectory";

    private static final Set<String> PATH_METHODS = Set.of("packaged", "own");

    /**
     * General language, collections, numbers, character encodings and durations. File methods in
     * java.nio.file and process helpers in java.lang are held by KernelScanTest. The configuration
     * package holds XdgPaths and RealAccount: path resolution, reads and an account-access guard.
     */
    private static final String[] PACKAGES = {
        "java.lang",
        "java.math",
        "java.nio.charset",
        "java.nio.file",
        "java.time",
        "java.util",
        "java.util.function",
        "java.util.regex",
        "java.util.stream",
        KERNEL + "..",
        "org.jspecify..",
        "org.fuin.porelo.core.config"
    };

    /**
     * No whole I/O, network, security or library root package: each also exposes writers or
     * starters. No wire.adapter type use or AgentDirectory is admitted: discovery runs each
     * adapter's description. Only a read of AdapterDirectory.PACKAGED and a call of its packaged()
     * or own() are exempted below, so the adapters' places keep one source. The reasons for
     * individual classes are kept beside them.
     */
    private static final Set<String> VALUE_AND_READER_CLASSES =
            Set.of(
                    // The account reader's inputs and exception; the offer's existing console sink.
                    "java.io.Console",
                    "java.io.IOException",
                    "java.io.PrintWriter",
                    "java.io.Reader",
                    "java.io.StringReader",
                    // URI values and the machine's host-name lookup, never a socket or connection.
                    "java.net.InetAddress",
                    "java.net.UnknownHostException",
                    "java.net.URI",
                    "java.net.URISyntaxException",
                    // In-memory hashing, without key-store writers or external signing helpers.
                    "java.security.MessageDigest",
                    "java.security.NoSuchAlgorithmException",
                    // Instance-address validation and its refusal, beside registry file writers.
                    "org.fuin.porelo.core.credential.Credential$Instance",
                    "org.fuin.porelo.core.credential.CredentialException",
                    // Certificate locations and reads; GitCertificates beside it writes a bundle.
                    "org.fuin.porelo.core.net.TrustedCertificates",
                    // Command describes arguments, input and environment; it never runs them.
                    "org.fuin.porelo.core.process.Command",
                    // The trace a started program belongs to, read; opening one is an entry
                    // point's.
                    "org.fuin.porelo.core.process.RunningTelemetry",
                    // Project and repository values, address parsing and a refusal.
                    "org.fuin.porelo.core.project.AddressForm",
                    "org.fuin.porelo.core.project.Project",
                    "org.fuin.porelo.core.project.ProjectException",
                    "org.fuin.porelo.core.project.Repository",
                    // Environment selection and numeric limit values, beside wire's file writers.
                    "org.fuin.porelo.wire.ChosenEnvironment",
                    "org.fuin.porelo.wire.LimitFactors",
                    // Credential data and validation, beside VaultFile and process-based helpers.
                    "org.fuin.porelo.vault.VaultEntry",
                    // Reads and resolves set declarations; no firewall or file mutation.
                    "org.fuin.porelo.shield.EgressSetDirectory",
                    // Definitions, route selection and refusals, beside installed-agent starters.
                    "org.fuin.porelo.agent.api.AgentDefinition",
                    "org.fuin.porelo.agent.api.AgentException",
                    "org.fuin.porelo.agent.api.AgentProvider",
                    "org.fuin.porelo.agent.api.ProviderDefinition",
                    "org.fuin.porelo.agent.api.ProviderDirectory",
                    "org.fuin.porelo.agent.api.ProviderRoute",
                    // YAML options, parsing and in-memory nodes; no file is opened for output.
                    "org.yaml.snakeyaml.DumperOptions",
                    "org.yaml.snakeyaml.LoaderOptions",
                    "org.yaml.snakeyaml.Yaml",
                    "org.yaml.snakeyaml.constructor.BaseConstructor",
                    "org.yaml.snakeyaml.constructor.SafeConstructor",
                    "org.yaml.snakeyaml.nodes.Tag",
                    "org.yaml.snakeyaml.representer.Representer",
                    "org.yaml.snakeyaml.resolver.Resolver");

    @Test
    void everyKernelClassUsesOnlyTheAllowedDependencies() {
        dependencies().check(kernel());
    }

    @Test
    void theImportHoldsKernelMainClassesWithoutPlantedClasses() {
        assertThat(kernel())
                .as("the kernel's main bytecode without test fixtures")
                .hasSizeGreaterThan(20)
                .extracting(JavaClass::getName)
                .contains(
                        KERNEL + ".AccountConfig",
                        KERNEL + ".HelperEnvironment",
                        KERNEL + ".PoreloPaths")
                .noneMatch(name -> name.startsWith(KERNEL + ".Planted"));
    }

    @Test
    void aKernelClassThatDiscoversAdaptersBreaksTheAllowlist() {
        assertThatThrownBy(() -> dependencies().check(kernelWith(PlantedKernelAdapter.class)))
                .as("a library call that can start adapters, unseen by the source scan")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(PlantedKernelAdapter.class.getName())
                .hasMessageContaining(ADAPTER_DIRECTORY);
    }

    @Test
    void aKernelClassMayReadThePackagedAdaptersPath() {
        dependencies().check(kernelWith(PlantedKernelAdapterAccesses.PackagedRead.class));
    }

    @ParameterizedTest
    @ValueSource(
            classes = {
                PlantedKernelAdapterAccesses.PackagedCall.class,
                PlantedKernelAdapterAccesses.OwnCall.class
            })
    void aKernelClassMayAskWhereAdaptersLie(final Class<?> planted) {
        dependencies().check(kernelWith(planted));
    }

    @Test
    void aKernelClassThatLooksForAdaptersIsStillRefused() {
        assertThatThrownBy(
                        () ->
                                dependencies()
                                        .check(
                                                kernelWith(
                                                        PlantedKernelAdapterAccesses.Discovery
                                                                .class)))
                .as("looking for adapters reads directories and starts what it finds")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(ADAPTER_DIRECTORY + ".all(");
    }

    @Test
    void everyAllowedAgentApiClassIsUsedByTheKernel() {
        final String api = "org.fuin.porelo.agent.api.";
        final Set<String> used =
                kernel().stream()
                        .flatMap(type -> type.getDirectDependenciesFromSelf().stream())
                        .map(dependency -> dependency.getTargetClass().getName())
                        .filter(name -> name.startsWith(api))
                        .collect(Collectors.toSet());
        final Set<String> allowed =
                VALUE_AND_READER_CLASSES.stream()
                        .filter(name -> name.startsWith(api))
                        .collect(Collectors.toSet());

        assertThat(allowed)
                .as("the agent API allowlist contains exactly the kernel's bytecode dependencies")
                .containsExactlyInAnyOrderElementsOf(used);
    }

    @ParameterizedTest
    @MethodSource("otherAdapterDependencies")
    void otherAdapterDependenciesRemainForbidden(final Class<?> planted) {
        assertThatThrownBy(() -> dependencies().check(kernelWith(planted)))
                .as("only a packaged-path field read is exempted, never a whole directory class")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(planted.getName());
    }

    private static Stream<Class<?>> otherAdapterDependencies() {
        return Stream.of(
                PlantedKernelAdapterAccesses.TypeUse.class,
                PlantedKernelAdapterAccesses.Construction.class,
                PlantedKernelAdapterAccesses.Call.class,
                PlantedKernelAdapterAccesses.AgentTypeUse.class);
    }

    private static ArchRule dependencies() {
        final DescribedPredicate<JavaClass> allowed =
                resideInAnyPackage(PACKAGES)
                        .or(
                                DescribedPredicate.describe(
                                        "be an allowed value or reader class",
                                        type -> VALUE_AND_READER_CLASSES.contains(type.getName())));
        return classes()
                .that()
                .resideInAPackage(KERNEL + "..")
                .should(
                        onlyHaveDependenciesWhere(dependencyTarget(allowed))
                                .ignoreDependency(
                                        DescribedPredicate.describe(
                                                "ask AdapterDirectory where adapters lie",
                                                KernelDependenciesTest::asksWhereAdaptersLie)))
                .because("a kernel dependency must not hide a file write or a process start");
    }

    /**
     * The field, and the two methods that only work out a path: neither lists a directory or starts
     * anything.
     */
    private static boolean asksWhereAdaptersLie(final Dependency dependency) {
        return readsPackagedAdapters(dependency)
                || dependency.convertTo(JavaMethodCall.class).stream()
                        .anyMatch(
                                call ->
                                        call.getTargetOwner().getName().equals(ADAPTER_DIRECTORY)
                                                && PATH_METHODS.contains(
                                                        call.getTarget().getName()));
    }

    /** A field access alone; a declaration, class literal, construction or call cannot match. */
    private static boolean readsPackagedAdapters(final Dependency dependency) {
        return dependency.convertTo(JavaFieldAccess.class).stream()
                .anyMatch(
                        access ->
                                access.getAccessType() == JavaFieldAccess.AccessType.GET
                                        && access.getTargetOwner()
                                                .getName()
                                                .equals(ADAPTER_DIRECTORY)
                                        && access.getTarget().getName().equals("PACKAGED"));
    }

    private static JavaClasses kernel() {
        return new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages(KERNEL);
    }

    /** The kernel's main bytecode and only the named planted test class. */
    private static JavaClasses kernelWith(final Class<?> planted) {
        final String file = planted.getName().replace('.', '/') + ".class";
        return new ClassFileImporter()
                .withImportOption(
                        location ->
                                ImportOption.Predefined.DO_NOT_INCLUDE_TESTS.includes(location)
                                        || location.contains(file))
                .importPackages(KERNEL);
    }
}
