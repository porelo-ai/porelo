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
import com.tngtech.archunit.library.freeze.FreezingArchRule;
import java.net.URI;
import java.net.http.HttpClient;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.fuin.porelo.forge.forgejo.ForgejoClient;
import org.junit.jupiter.api.Test;

/**
 * Keeps a forge call out of every new class of Porelo's product code.
 *
 * <p>The scope is the product's main code (the apps, the daemon, the host, the organization, the
 * core and what lies below them): the daemon's main class path, which holds all of it. This
 * module's class path also holds the host tool and the hooks, which the baseline never held, so
 * their classes are left out of the import by where they were loaded from; test kits are not in it.
 *
 * <p>The forge clients ({@code org.fuin.porelo.forge..}) and a forge call over {@code
 * java.net.http} are held to the classes that make them today: a build reader and a forge's review
 * live in packages behind a versioned API, and a forge call written into the core again would bring
 * the forge's names back into it. The classes that make a forge call now are the frozen baseline,
 * kept in {@code src/test/resources/archunit-store}; the store is never written by a run (see
 * {@code archunit.properties}), so a class made clean fails the run until it is taken out of the
 * store by hand, and the baseline only shrinks. A third frozen rule keeps the debt from growing
 * through the classes that carry it: no class depends on one of them beyond today's dependents. The
 * classes that use {@code java.net.http} for something other than a named forge call are listed
 * below, each by name, since they share one package and no package list can approve them.
 */
class ForgeLayeringTest {

    private static final String FORGE_CLIENTS = "org.fuin.porelo.forge..";

    private static final String HTTP = "java.net.http..";

    /**
     * The classes that use {@code java.net.http} for something other than a named forge call: a
     * credential's sign-in and renewal, the vault's removal and a task's token purchase, which are
     * generic OAuth or token exchanges that may reach a forge's host; the model lists, a task's
     * repository proxy, the supervisor's own grants and the trust store's builder. Each is named by
     * its outermost class, and the list is held to what is imported and to what still uses {@code
     * java.net.http}, so it shrinks as the baseline does.
     */
    /** The classes that carry a forge call today, which nothing new may depend on. */
    private static final Set<String> CARRIERS =
            Set.of(
                    "org.fuin.porelo.organization.gittree.HttpForgeAdmin",
                    "org.fuin.porelo.organization.gittree.HttpForgeDirectory",
                    "org.fuin.porelo.organization.gittree.ForgeReadKey",
                    "org.fuin.porelo.app.OrganizationAccess",
                    "org.fuin.porelo.app.HostPullRequests",
                    "org.fuin.porelo.app.HostPullRequestReader",
                    "org.fuin.porelo.app.ForgeCardProposals",
                    "org.fuin.porelo.app.ForgeRepositoryMaker");

    private static final Set<String> NOT_A_FORGE =
            Stream.of(
                            names("org.fuin.porelo.core.net", "TrustedCertificates"),
                            names("org.fuin.porelo.app", "ModelLists", "CredentialRenewal"),
                            names("org.fuin.porelo.app", "TaskLaunch"),
                            names(
                                    "org.fuin.porelo.app",
                                    "AgentLogin",
                                    "ClientPick",
                                    "CredentialSignIn",
                                    "LoginRenewal",
                                    "RecordRenewal",
                                    "ServiceRegistration",
                                    "VaultAuthorizing",
                                    "VaultRemoveCommand",
                                    "VaultServeCommand"),
                            names(
                                    "org.fuin.porelo.supervisor",
                                    "ClientRegistration",
                                    "CodeGrant",
                                    "DeviceGrant",
                                    "Grants",
                                    "RepositoryProxy",
                                    "ServiceMetadata",
                                    "TokenPurchase",
                                    "UnixHttp",
                                    "VaultProxy"))
                    .flatMap(Set::stream)
                    .collect(Collectors.toUnmodifiableSet());

    @Test
    void noNewClassDependsOnAForgeClient() {
        frozenClients().check(porelo());
    }

    @Test
    void noNewClassCallsAForgeOverJavaNetHttp() {
        frozenHttp().check(porelo());
    }

    @Test
    void noNewClassDependsOnAClassThatCarriesAForgeCall() {
        frozenDependents().check(porelo());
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
        assertThat(porelo.contain("org.fuin.porelo.organization.gittree.HttpForgeAdmin"))
                .as("a class of the git tree, outside the apps' package, is imported")
                .isTrue();
        assertThat(porelo.contain("org.fuin.porelo.supervisor.VaultProxy"))
                .as("a class of the supervisor is imported")
                .isTrue();
    }

    @Test
    void theClientsRuleFindsTheClassesOfTheBaselineWhenNothingIsFrozen() {
        assertThatThrownBy(() -> clients().check(porelo()))
                .as("the clients rule without its baseline, on every Porelo class")
                .hasMessageContaining(ForgeRepositoryMaker.class.getName())
                .hasMessageContaining(ForgeCardProposals.class.getName());
    }

    @Test
    void theHttpRuleFindsTheClassesOfTheBaselineWhenNothingIsFrozen() {
        assertThatThrownBy(() -> http().check(porelo()))
                .as("the http rule without its baseline, on every Porelo class")
                .hasMessageContaining(ForgeRepositoryMaker.class.getName())
                .hasMessageContaining("HttpForgeAdmin");
    }

    @Test
    void theDependentsRuleFindsTheClassesThatDependOnABaselineClassWhenNothingIsFrozen() {
        assertThatThrownBy(() -> dependents().check(porelo()))
                .as("the dependents rule without its baseline, on every Porelo class")
                .hasMessageContaining("ProjectCreateRepositoryCommand");
    }

    @Test
    void theBaselineFailsWhenAClassDependsOnAClassThatCarriesAForgeCall() {
        final JavaClasses planted = poreloWithPlanted();
        assertThatThrownBy(() -> frozenDependents().check(planted))
                .as("the frozen dependents rule on a new class that holds a ForgeRepositoryMaker")
                .hasMessageContaining(UsesBaselineClass.class.getSimpleName());
    }

    @Test
    void theBaselineFailsWhenAClassUsesAForgeClient() {
        final JavaClasses planted = poreloWithPlanted();
        assertThatThrownBy(() -> frozenClients().check(planted))
                .as("the frozen clients rule on a new class that uses ForgejoClient")
                .hasMessageContaining(UsesForgejoClient.class.getSimpleName());
    }

    @Test
    void theBaselineFailsWhenAClassCallsOverJavaNetHttp() {
        final JavaClasses planted = poreloWithPlanted();
        assertThatThrownBy(() -> frozenHttp().check(planted))
                .as("the frozen http rule on a new class that uses java.net.http")
                .hasMessageContaining(UsesHttp.class.getSimpleName());
    }

    @Test
    void theScanLeavesOutTheHostToolAndTheHooks() {
        final JavaClasses porelo = porelo();
        assertThat(porelo.contain(HOST_CLASS)).as("a class of the host tool is imported").isFalse();
        assertThat(porelo.contain(HOOKS_CLASS)).as("a class of the hooks is imported").isFalse();
        assertThat(
                        new ClassFileImporter()
                                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                                .importPackages("org.fuin.porelo")
                                .contain(HOST_CLASS))
                .as("the host tool is on the class path, so leaving it out is the filter's doing")
                .isTrue();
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

    /** A class of the host tool, which the baseline never held. */
    private static final String HOST_CLASS = "org.fuin.porelo.host.PoreloHost";

    /** A class of the hooks, which the baseline never held. */
    private static final String HOOKS_CLASS = "org.fuin.porelo.hooks.Hook";

    private static JavaClasses porelo() {
        return new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .withImportOption(notTheHostToolOrTheHooks())
                .importPackages("org.fuin.porelo");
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

    /**
     * Every class of Porelo and the planted ones: a frozen rule is checked against the whole
     * baseline, since a class missing from the evaluated ones counts as fixed, and with the store
     * never written that throws a {@code StoreUpdateFailedException} instead of a violation.
     */
    private static JavaClasses poreloWithPlanted() {
        final Pattern planted = Pattern.compile(".*ForgeLayeringTest\\$Uses.*");
        return new ClassFileImporter()
                .withImportOption(
                        location ->
                                ImportOption.Predefined.DO_NOT_INCLUDE_TESTS.includes(location)
                                        || location.matches(planted))
                .withImportOption(notTheHostToolOrTheHooks())
                .importPackages("org.fuin.porelo");
    }

    private static ArchRule frozenClients() {
        return FreezingArchRule.freeze(clients());
    }

    private static ArchRule frozenDependents() {
        return FreezingArchRule.freeze(dependents());
    }

    private static ArchRule frozenHttp() {
        return FreezingArchRule.freeze(http());
    }

    private static ArchRule clients() {
        return noClasses()
                .that(DescribedPredicate.not(inPackage(FORGE_CLIENTS)))
                .should(dependOn(FORGE_CLIENTS))
                .as("No class outside the forge clients depends on a forge client")
                .because("a forge is reached through a build reader, not named in the core");
    }

    private static ArchRule http() {
        return noClasses()
                .that(DescribedPredicate.not(notAForge()))
                .and(DescribedPredicate.not(inPackage(FORGE_CLIENTS)))
                .should(dependOn(HTTP))
                .as("No class that is not named as a non-forge user calls over java.net.http")
                .because("a forge is called by a client in its own package, not by a request");
    }

    private static ArchRule dependents() {
        return noClasses()
                .that(DescribedPredicate.not(carriesAForgeCall()))
                .should(dependOnACarrier())
                .as("No class depends on a class that carries a forge call")
                .because("the classes that carry one today are a debt that only shrinks");
    }

    private static DescribedPredicate<JavaClass> carriesAForgeCall() {
        return DescribedPredicate.describe(
                "one of the classes that carry a forge call",
                type -> CARRIERS.contains(outermost(type.getName())));
    }

    private static ArchCondition<JavaClass> dependOnACarrier() {
        final DescribedPredicate<JavaClass> carrier = carriesAForgeCall();
        return new ArchCondition<>("depend on a class that carries a forge call") {
            @Override
            public void check(final JavaClass type, final ConditionEvents events) {
                type.getDirectDependenciesFromSelf().stream()
                        .map(dependency -> dependency.getTargetClass())
                        .filter(carrier)
                        .map(target -> outermost(target.getName()))
                        .distinct()
                        .forEach(
                                target ->
                                        events.add(
                                                SimpleConditionEvent.satisfied(
                                                        type,
                                                        "Class <"
                                                                + type.getName()
                                                                + "> depends on <"
                                                                + target
                                                                + ">")));
            }
        };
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
    private static ArchCondition<JavaClass> dependOn(final String pattern) {
        final DescribedPredicate<JavaClass> target = inPackage(pattern);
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
    static final class UsesForgejoClient {

        ForgejoClient client(final HttpClient http) {
            return new ForgejoClient(URI.create("https://example.invalid/api/v1/"), http);
        }
    }

    /** A class that depends on a class that carries a forge call. */
    static final class UsesBaselineClass {

        ForgeRepositoryMaker maker;
    }

    /** A class that calls over java.net.http. */
    static final class UsesHttp {

        HttpClient client() {
            return HttpClient.newHttpClient();
        }
    }
}
