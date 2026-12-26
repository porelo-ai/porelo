package org.fuin.porelo.app;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.core.importer.Location;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import java.net.URI;
import java.net.http.HttpClient;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.fuin.porelo.app.organization.ForgeRepositoryMaker;
import org.fuin.porelo.forge.PlantedForgeClient;
import org.fuin.porelo.forge.http.HttpObserver;
import org.junit.jupiter.api.Test;

/**
 * Keeps a forge call out of every new class of Porelo's product code.
 *
 * <p>The scope is the daemon's main class path: the apps, the daemon, the organization, the core
 * and what lies below them. The host tool and the hooks are out of this rule: this module's class
 * path holds them, and they are left out of the import by where they were loaded from. The host's
 * forge client, {@code LocalForge}, is held by the host's own {@code HostForgeBoundaryTest}. Test
 * kits, build tooling and the telemetry library are on the architecture tests' class path but left
 * out of this import.
 *
 * <p>No class depends on a forge client ({@code org.fuin.porelo.forge..}, but for the HTTP block
 * {@code org.fuin.porelo.forge.http}, which knows no forge): a forge is reached through its
 * adapter, behind the build API's versioned contracts, and a client written into the core again
 * would bring the forge's names back into it. No class calls over {@code java.net.http} but the
 * forge clients and the classes that use it for something other than a forge call, which are listed
 * below, each by name, since they share one package and no package list can approve them. Each rule
 * is shown to fail on a planted class that breaks it.
 */
class ForgeLayeringTest {

    private static final String FORGE_CLIENTS = "org.fuin.porelo.forge..";

    /** Sends every call to another host and knows no forge, so it is no forge client. */
    private static final String FORGE_HTTP = "org.fuin.porelo.forge.http";

    private static final String HTTP = "java.net.http..";

    /** Today's size of {@link #NOT_A_FORGE}, which it may only fall below. */
    private static final int NOT_A_FORGE_BOUND = 17;

    /**
     * The classes that use {@code java.net.http} for something other than a named forge call: the
     * grants and token purchases, which are generic OAuth or token exchanges that may reach a
     * forge's host; the model lists, a task's two brokers, the trust store's builder and the
     * observer of a broker's calls, which is only told an answer's headers and sends nothing. Each
     * is named by its outermost class, and the list is held to what is imported and to what still
     * uses {@code java.net.http}, so it only shrinks.
     */
    private static final Set<String> NOT_A_FORGE =
            Stream.of(
                            names("org.fuin.porelo.core.net", "TrustedCertificates"),
                            Set.of("org.fuin.porelo.app.agents.ModelLists"),
                            Set.of("org.fuin.porelo.core.process.ServedTask"),
                            names(
                                    "org.fuin.porelo.supervisor",
                                    "McpExchange",
                                    "PassedOn",
                                    "ProxyRequest",
                                    "ProxyResponse",
                                    "RepositoryProxy",
                                    "UnixHttp",
                                    "VaultProxy"),
                            names(
                                    "org.fuin.porelo.vault.oauth",
                                    "ClientRegistration",
                                    "CodeGrant",
                                    "DeviceGrant",
                                    "Grants",
                                    "OAuthHttp",
                                    "ServiceMetadata",
                                    "TokenPurchase"))
                    .flatMap(Set::stream)
                    .collect(Collectors.toUnmodifiableSet());

    @Test
    void noClassDependsOnAForgeClient() {
        clients().check(porelo());
    }

    @Test
    void noClassCallsAForgeOverJavaNetHttp() {
        http().check(porelo());
    }

    @Test
    void everyClassOfTheListIsImportedAndStillUsesJavaNetHttp() {
        final JavaClasses porelo = porelo();
        final Set<String> users =
                porelo.stream()
                        .filter(type -> dependsOn(type, HTTP))
                        .map(type -> outermost(type.getName()))
                        .collect(Collectors.toSet());
        assertThat(NOT_A_FORGE)
                .as("listed classes that are not imported")
                .allMatch(porelo::contain);
        assertThat(NOT_A_FORGE)
                .as("listed classes that no longer use java.net.http")
                .isSubsetOf(users);
    }

    @Test
    void theListOfNonForgeUsersOnlyShrinks() {
        holdsAtMost(NOT_A_FORGE, NOT_A_FORGE_BOUND);
    }

    @Test
    void theListOfNonForgeUsersFailsAboveItsBound() {
        final Set<String> more = new java.util.TreeSet<>(NOT_A_FORGE);
        more.add("org.example.Added");

        assertThatThrownBy(() -> holdsAtMost(more, NOT_A_FORGE_BOUND))
                .as("the list of non-forge users with one entry more")
                .hasMessageContaining("the list of non-forge users only shrinks");
    }

    @Test
    void theScanCoversTheDaemon() {
        assertThat(porelo().contain("org.fuin.porelo.daemon.PullRequestPages"))
                .as("a class of the daemon is imported")
                .isTrue();
    }

    @Test
    void theScanCoversTheModulesThatCallForges() {
        final JavaClasses porelo = porelo();
        assertThat(porelo.contain(ForgeRepositoryMaker.class))
                .as("a class of the organization's commands is imported")
                .isTrue();
        assertThat(porelo.contain("org.fuin.porelo.organization.gittree.TreeRepository"))
                .as("a class of the git tree, outside the apps' package, is imported")
                .isTrue();
        assertThat(porelo.contain("org.fuin.porelo.supervisor.VaultProxy"))
                .as("a class of the supervisor is imported")
                .isTrue();
    }

    @Test
    void theClientsRuleFailsOnAPlantedClassThatUsesAForgeClient() {
        final JavaClasses planted = new ClassFileImporter().importClasses(UsesForgeClient.class);
        assertThatThrownBy(() -> clients().check(planted))
                .as("the clients rule on a planted class that uses a forge client, imported alone")
                .hasMessageContaining(UsesForgeClient.class.getName());
    }

    @Test
    void theClientsRuleTakesAClassThatUsesTheHttpBlockAlone() {
        clients().check(new ClassFileImporter().importClasses(UsesForgeHttp.class));
    }

    @Test
    void theHttpRuleFailsOnAPlantedClassThatCallsOverJavaNetHttp() {
        final JavaClasses planted = new ClassFileImporter().importClasses(UsesHttp.class);
        assertThatThrownBy(() -> http().check(planted))
                .as("the http rule on a planted class that uses java.net.http, imported alone")
                .hasMessageContaining(UsesHttp.class.getName());
    }

    @Test
    void theScanLeavesOutTheHostToolAndTheHooks() {
        final JavaClasses porelo = porelo();
        assertThat(porelo.contain(HOST_CLASS)).as("a class of the host tool is imported").isFalse();
        assertThat(porelo.contain(HOOKS_CLASS)).as("a class of the hooks is imported").isFalse();
        assertThat(porelo.contain("org.fuin.porelo.host.LocalForge"))
                .as("the host's forge client, which HostForgeBoundaryTest holds, is imported")
                .isFalse();
        assertThat(
                        new ClassFileImporter()
                                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                                .importPackages("org.fuin.porelo")
                                .contain(HOST_CLASS))
                .as("the host tool is on the class path, so leaving it out is the filter's doing")
                .isTrue();
    }

    @Test
    void theScanLeavesOutAcceptanceAndBuildTooling() {
        final JavaClasses porelo = porelo();
        final JavaClasses all =
                new ClassFileImporter()
                        .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                        .importPackages("org.fuin.porelo");
        for (final String name :
                List.of(
                        "org.fuin.porelo.acceptance.Artifactory",
                        "org.fuin.porelo.machines.Machines",
                        "org.fuin.porelo.json.Json")) {
            assertThat(all.contain(name))
                    .as("%s is on the class path, so its exclusion is the filter's doing", name)
                    .isTrue();
            assertThat(porelo.contain(name))
                    .as("%s is build tooling, outside the daemon's forge boundary", name)
                    .isFalse();
        }
    }

    @Test
    void theFilterLeavesOutAPlantedClassOfTheHostToolAndTakesOneOfTheApps() {
        final ImportOption filter = notTheHostToolOrTheHooks();
        assertThat(filter.includes(planted(HOST_CLASS, "org/fuin/porelo/host/Planted.class")))
                .as("a planted class where the host tool's classes are loaded from")
                .isFalse();
        assertThat(filter.includes(planted(HOOKS_CLASS, "org/fuin/porelo/hooks/Planted.class")))
                .as("a planted class where the hooks' classes are loaded from")
                .isFalse();
        assertThat(
                        filter.includes(
                                planted(
                                        ForgeRepositoryMaker.class.getName(),
                                        "org/fuin/porelo/app/Planted.class")))
                .as("a planted class where an area's classes are loaded from")
                .isTrue();
    }

    /** A class of the host tool. */
    private static final String HOST_CLASS = "org.fuin.porelo.host.PoreloHost";

    /** A class of the hooks. */
    private static final String HOOKS_CLASS = "org.fuin.porelo.hooks.Hook";

    private static JavaClasses porelo() {
        return new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .withImportOption(notTheHostToolOrTheHooks())
                .withImportOption(notBuildToolingOrTelemetry())
                .importPackages("org.fuin.porelo");
    }

    /** The telemetry library is another repository's; it sends to the collector, never a forge. */
    private static ImportOption notBuildToolingOrTelemetry() {
        final List<String> packages =
                List.of(
                        "acceptance",
                        "legs",
                        "packagecheck",
                        "machines",
                        "json",
                        "pinned",
                        "telemetry");
        return location ->
                packages.stream()
                        .noneMatch(name -> location.contains("/org/fuin/porelo/" + name + "/"));
    }

    /** Leaves out every class loaded from where the host tool's or the hooks' classes are. */
    private static ImportOption notTheHostToolOrTheHooks() {
        final List<String> left = List.of(origin(HOST_CLASS), origin(HOOKS_CLASS));
        return location -> left.stream().noneMatch(location::contains);
    }

    /** Where a class was loaded from: its jar, or its module's class folder in a reactor build. */
    private static String origin(final String className) {
        try {
            final URI source =
                    Class.forName(className, false, ForgeLayeringTest.class.getClassLoader())
                            .getProtectionDomain()
                            .getCodeSource()
                            .getLocation()
                            .toURI();
            return source.getPath();
        } catch (ReflectiveOperationException | java.net.URISyntaxException ex) {
            throw new IllegalStateException("Cannot find where " + className + " lies", ex);
        }
    }

    /** The location of a planted class file beside the classes of the named one. */
    private static Location planted(final String beside, final String file) {
        final String origin = origin(beside);
        return Location.of(
                URI.create(
                        origin.endsWith(".jar")
                                ? "jar:file:" + origin + "!/" + file
                                : "file:" + origin + file));
    }

    private static ArchRule clients() {
        return noClasses()
                .that(DescribedPredicate.not(inPackage(FORGE_CLIENTS)))
                .should(
                        dependOn(
                                FORGE_CLIENTS,
                                DescribedPredicate.and(
                                        inPackage(FORGE_CLIENTS),
                                        DescribedPredicate.not(inPackage(FORGE_HTTP)))))
                .as("No class outside the forge clients depends on a forge client")
                .because("a forge is reached through a build reader, not named in the core");
    }

    private static ArchRule http() {
        return noClasses()
                .that(DescribedPredicate.not(notAForge()))
                .and(DescribedPredicate.not(inPackage(FORGE_CLIENTS)))
                .should(dependOn(HTTP, inPackage(HTTP)))
                .as("No class that is not named as a non-forge user calls over java.net.http")
                .because("a forge is called by a client in its own package, not by a request");
    }

    /** Fails unless the list holds at most its bound, saying that it only shrinks. */
    private static void holdsAtMost(final Set<String> list, final int bound) {
        assertThat(list.size())
                .as("the list of non-forge users only shrinks: it holds at most %d entries", bound)
                .isLessThanOrEqualTo(bound);
    }

    private static boolean dependsOn(final JavaClass type, final String pattern) {
        final DescribedPredicate<JavaClass> target = inPackage(pattern);
        return type.getDirectDependenciesFromSelf().stream()
                .anyMatch(dependency -> target.test(dependency.getTargetClass()));
    }

    private static DescribedPredicate<JavaClass> inPackage(final String pattern) {
        return JavaClass.Predicates.resideInAPackage(pattern);
    }

    /** One violation for a class, not one for each member that reaches the package. */
    private static ArchCondition<JavaClass> dependOn(
            final String pattern, final DescribedPredicate<JavaClass> target) {
        return new ArchCondition<>("depend on a class in " + pattern) {
            @Override
            public void check(final JavaClass type, final ConditionEvents events) {
                final boolean depends =
                        type.getDirectDependenciesFromSelf().stream()
                                .anyMatch(dependency -> target.test(dependency.getTargetClass()));
                if (depends) {
                    events.add(
                            SimpleConditionEvent.satisfied(
                                    type, "Class <" + type.getName() + "> depends on " + pattern));
                }
            }
        };
    }

    private static DescribedPredicate<JavaClass> notAForge() {
        return DescribedPredicate.describe(
                "a class named as using java.net.http for something that is not a forge",
                type -> NOT_A_FORGE.contains(outermost(type.getName())));
    }

    private static String outermost(final String name) {
        final int nested = name.indexOf('$');
        return nested < 0 ? name : name.substring(0, nested);
    }

    private static Set<String> names(final String packageName, final String... simple) {
        return Stream.of(simple)
                .map(name -> packageName + "." + name)
                .collect(Collectors.toUnmodifiableSet());
    }

    /** A class that uses a forge client. */
    static final class UsesForgeClient {

        PlantedForgeClient client() {
            return new PlantedForgeClient();
        }
    }

    /** A class that uses the block every call to another host is sent through. */
    static final class UsesForgeHttp {

        HttpObserver observer() {
            return HttpObserver.NONE;
        }
    }

    /** A class that calls over java.net.http. */
    static final class UsesHttp {

        HttpClient client() {
            return HttpClient.newHttpClient();
        }
    }
}
