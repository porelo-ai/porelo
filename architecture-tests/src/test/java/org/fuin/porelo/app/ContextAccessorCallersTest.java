package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.AccessTarget;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.fuin.porelo.app.account.AccountContext;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.parts.PlantedAccessorCaller;
import org.fuin.porelo.app.parts.PlantedAccessorFree;
import org.fuin.porelo.app.parts.PlantedAccountCaller;
import org.junit.jupiter.api.Test;

/**
 * Freezes the main classes that reach the machine through the context's building accessors, so that
 * their number only falls as classes take a {@code Parts} record of the interfaces they need.
 *
 * <p>The accessors are {@code vault()} and {@code runtime()}, the last being what {@code podman()}
 * became: each hands out a whole subsystem, where a narrow accessor or a part hands out one role. A
 * class is named by its top-level class, a nested class or lambda counting as its own; a call
 * through a variable of any name, or a method reference, counts, since the scan reads the class
 * files. A main class not on the list that calls one fails, and so does a listed class that no
 * longer calls one, until it is taken off. The list's size is pinned, so taking an entry off lowers
 * the bound and adding one shows as a raised bound. {@code TaskRunner.of} is the adapter that
 * builds a task runner from the context's runtime.
 */
class ContextAccessorCallersTest {

    /** The context, and its part an answer about the person or the organization is given. */
    private static final Set<String> CONTEXTS =
            Set.of(PoreloContext.class.getName(), AccountContext.class.getName());

    /** The building accessors, by name; each takes no argument. */
    private static final Set<String> ACCESSORS = Set.of("vault", "runtime");

    /** The list's size, lowered with each entry taken off. */
    private static final int BOUND = 56;

    /** Each main class that calls a building accessor today, by its top-level class's name. */
    static final List<String> CALLERS =
            List.of(
                    "org.fuin.porelo.app.MachineReadiness",
                    "org.fuin.porelo.app.NetworkBlockProof",
                    "org.fuin.porelo.app.SetupCommand",
                    "org.fuin.porelo.app.agents.AgentsCommand",
                    "org.fuin.porelo.app.base.ProviderViews",
                    "org.fuin.porelo.app.taskstate.TaskReservations",
                    "org.fuin.porelo.app.taskstate.TaskRunner",
                    "org.fuin.porelo.app.account.VaultOpening",
                    "org.fuin.porelo.app.gate.RunPlaceCheck",
                    "org.fuin.porelo.app.messaging.MessageSigners",
                    "org.fuin.porelo.app.messaging.TaskRoomSweep",
                    "org.fuin.porelo.app.model.CredentialDeclarations",
                    "org.fuin.porelo.app.account.CredentialConfirmation",
                    "org.fuin.porelo.app.account.CredentialReadiness",
                    "org.fuin.porelo.app.account.CredentialRecords",
                    "org.fuin.porelo.app.account.CredentialRenewal",
                    "org.fuin.porelo.app.account.FollowCredential",
                    "org.fuin.porelo.app.model.LeftDeployKeys",
                    "org.fuin.porelo.app.model.LoginCredentials",
                    "org.fuin.porelo.app.account.NeedCredentials",
                    "org.fuin.porelo.app.model.OldForgeEntries",
                    "org.fuin.porelo.app.model.ProviderCredentials",
                    "org.fuin.porelo.app.model.TaskSecrets",
                    "org.fuin.porelo.app.organization.HostGiveUpCommand",
                    "org.fuin.porelo.app.project.Clearing",
                    "org.fuin.porelo.app.project.HostGatherPush",
                    "org.fuin.porelo.app.project.Prune",
                    "org.fuin.porelo.app.project.VaultClearing",
                    "org.fuin.porelo.app.task.AgentRunSettling",
                    "org.fuin.porelo.app.task.BuildStatus",
                    "org.fuin.porelo.app.task.CredentialWiring",
                    "org.fuin.porelo.app.task.KeyStock",
                    "org.fuin.porelo.app.task.StartCredentialChecks",
                    "org.fuin.porelo.app.task.TaskLaunch",
                    "org.fuin.porelo.app.vault.AgentLogin",
                    "org.fuin.porelo.app.vault.CredentialChange",
                    "org.fuin.porelo.app.vault.CredentialListing",
                    "org.fuin.porelo.app.vault.CredentialsForgetCommand",
                    "org.fuin.porelo.app.vault.HostForgeTokenCommand",
                    "org.fuin.porelo.app.vault.HostStopSecretsCommand",
                    "org.fuin.porelo.app.vault.HostVaultSharing",
                    "org.fuin.porelo.app.vault.Keyslots",
                    "org.fuin.porelo.app.vault.ServiceRegistration",
                    "org.fuin.porelo.app.vault.VaultAuthorizeCommand",
                    "org.fuin.porelo.app.vault.VaultAuthorizing",
                    "org.fuin.porelo.app.vault.VaultDevicesCommand",
                    "org.fuin.porelo.app.vault.VaultInitCommand",
                    "org.fuin.porelo.app.vault.VaultListCommand",
                    "org.fuin.porelo.app.vault.VaultPassphraseCommand",
                    "org.fuin.porelo.app.vault.VaultPutCommand",
                    "org.fuin.porelo.app.vault.VaultRekeyCommand",
                    "org.fuin.porelo.app.vault.VaultRemoveCommand",
                    "org.fuin.porelo.app.vault.VaultRenewCommand",
                    "org.fuin.porelo.app.vault.VaultServeCommand",
                    "org.fuin.porelo.app.vault.VaultStatusCommand",
                    "org.fuin.porelo.app.vault.VaultUnlockCommand",
                    "org.fuin.porelo.daemon.CredentialCarrying",
                    "org.fuin.porelo.daemon.VaultMethods",
                    "org.fuin.porelo.daemon.VaultRows");

    @Test
    void onlyTheFrozenClassesCallABuildingAccessor() {
        assertThat(
                        FrozenList.differences(
                                callers(main()),
                                CALLERS,
                                "is not on the list",
                                "no longer calls one: take it off the list"))
                .as("main classes that call vault() or runtime() on the context")
                .isEmpty();
    }

    @Test
    void theListOnlyShrinks() {
        assertThat(CALLERS).as("the frozen callers").hasSize(BOUND);
        assertThat(new TreeSet<>(CALLERS))
                .as("the frozen callers, each once")
                .hasSameSizeAs(CALLERS);
    }

    @Test
    void theImportHoldsTheContext() {
        assertThat(main().contain(PoreloContext.class)).as("the context is imported").isTrue();
    }

    @Test
    void aCallByMethodReferenceIsFound() {
        final JavaClasses planted =
                new ClassFileImporter()
                        .importClasses(PlantedAccessorCaller.class, PlantedAccessorFree.class);
        assertThat(
                        FrozenList.differences(
                                callers(planted), List.of(), "is not on the list", "is stale"))
                .as("the scan on a planted class that reaches runtime() by a method reference")
                .containsExactly(PlantedAccessorCaller.class.getName() + " is not on the list");
    }

    @Test
    void aCallFromANestedClassIsFoundAsItsTopLevelClass() {
        final JavaClasses planted =
                new ClassFileImporter()
                        .importClasses(
                                PlantedAccessorCaller.Inner.class, PlantedAccessorFree.class);
        assertThat(
                        FrozenList.differences(
                                callers(planted), List.of(), "is not on the list", "is stale"))
                .as("the scan on a planted nested class that calls vault()")
                .containsExactly(PlantedAccessorCaller.class.getName() + " is not on the list");
    }

    @Test
    void aCallThroughTheAccountsPartIsFound() {
        final JavaClasses planted =
                new ClassFileImporter().importClasses(PlantedAccountCaller.class);
        assertThat(
                        FrozenList.differences(
                                callers(planted), List.of(), "is not on the list", "is stale"))
                .as("the scan on a planted class that calls vault() on the account's part")
                .containsExactly(PlantedAccountCaller.class.getName() + " is not on the list");
    }

    @Test
    void aListedClassThatNoLongerCallsIsFound() {
        final JavaClasses planted =
                new ClassFileImporter().importClasses(PlantedAccessorFree.class);
        assertThat(
                        FrozenList.differences(
                                callers(planted),
                                List.of(PlantedAccessorFree.class.getName()),
                                "is not on the list",
                                "is stale"))
                .as("the scan on a listed class that calls no accessor")
                .containsExactly(PlantedAccessorFree.class.getName() + " is stale");
    }

    /** Returns the top-level classes, outside the context itself, that call a building accessor. */
    static Set<String> callers(final JavaClasses classes) {
        final Set<String> found = new TreeSet<>();
        for (final JavaClass type : classes) {
            final String top = topLevel(type.getName());
            if (CONTEXTS.contains(type.getName())) {
                continue;
            }
            final Stream<AccessTarget.CodeUnitAccessTarget> targets =
                    Stream.concat(
                            type.getMethodCallsFromSelf().stream()
                                    .map(c -> (AccessTarget.CodeUnitAccessTarget) c.getTarget()),
                            type.getMethodReferencesFromSelf().stream()
                                    .map(r -> (AccessTarget.CodeUnitAccessTarget) r.getTarget()));
            if (targets.anyMatch(ContextAccessorCallersTest::isAccessor)) {
                found.add(top);
            }
        }
        return found;
    }

    private static boolean isAccessor(final AccessTarget.CodeUnitAccessTarget target) {
        return CONTEXTS.contains(target.getOwner().getName())
                && ACCESSORS.contains(target.getName())
                && target.getRawParameterTypes().isEmpty();
    }

    private static String topLevel(final String name) {
        final int nested = name.indexOf('$');
        return nested < 0 ? name : name.substring(0, nested);
    }

    private static JavaClasses main() {
        return new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("org.fuin.porelo");
    }
}
