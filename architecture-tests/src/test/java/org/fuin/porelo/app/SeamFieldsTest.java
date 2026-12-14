package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaField;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.parts.PlantedSeamField;
import org.fuin.porelo.app.parts.PlantedSeamFree;
import org.junit.jupiter.api.Test;

/**
 * Freezes the package-private and protected instance fields that are not final in the areas' main
 * classes, so that their number only falls as classes take what they need as parts.
 *
 * <p>Such a field is a seam a test in the class's package replaces, which ties the test to the
 * package and leaves the class able to run with a part nobody handed it. A field picocli sets (an
 * option, a parameter, a mixin, a group, the spec or the parent command) is not a seam and is left
 * out. A field not on the list fails, and so does a listed field that is gone or no longer such a
 * field, until it is taken off. The list's size is pinned, so taking an entry off lowers the bound
 * and adding one shows as a raised bound.
 */
class SeamFieldsTest {

    /** The list's size, lowered with each entry taken off. */
    private static final int BOUND = 125;

    /** Each such field today, as {@code <class>#<field>}. */
    static final List<String> SEAMS =
            List.of(
                    "org.fuin.porelo.app.egress.ShieldDnsCommand#resolver",
                    "org.fuin.porelo.app.egress.ShieldEgressCommand#asker",
                    "org.fuin.porelo.app.egress.ShieldWatchCommand#namespace",
                    "org.fuin.porelo.app.gate.GateApproveCommand#asker",
                    "org.fuin.porelo.app.model.HostCentralStateCommand#attributes",
                    "org.fuin.porelo.app.model.HostCentralStateCommand#directory",
                    "org.fuin.porelo.app.model.MachineInstallation#login",
                    "org.fuin.porelo.app.model.MachineInstallation#rootEntry",
                    "org.fuin.porelo.app.model.ProjectInventory#centralAttributes",
                    "org.fuin.porelo.app.model.ProjectInventory#centralFiles",
                    "org.fuin.porelo.app.model.ProjectInventory#followProcesses",
                    "org.fuin.porelo.app.model.ProjectInventory#hostFiles",
                    "org.fuin.porelo.app.organization.HostGiveUpCommand#forge",
                    "org.fuin.porelo.app.organization.OrgCreateCommand#asker",
                    "org.fuin.porelo.app.organization.OrgCreateCommand#founder",
                    "org.fuin.porelo.app.organization.OrgFetchCommand#fetcher",
                    "org.fuin.porelo.app.organization.OrgHostCommand$Change#reader",
                    "org.fuin.porelo.app.organization.OrgHostRefreshCommand#reader",
                    "org.fuin.porelo.app.organization.OrgProjectCommand$Add#maker",
                    "org.fuin.porelo.app.organization.OrgProposing#actor",
                    "org.fuin.porelo.app.organization.OrgProposing#proposals",
                    "org.fuin.porelo.app.organization.OrgReadKeyCommand#forge",
                    "org.fuin.porelo.app.organization.OrgReading#displayed",
                    "org.fuin.porelo.app.organization.OrgReading#opener",
                    "org.fuin.porelo.app.organization.OrgReading#refresher",
                    "org.fuin.porelo.app.organization.OrgRefreshCommand#clock",
                    "org.fuin.porelo.app.organization.OrgRefreshCommand#limit",
                    "org.fuin.porelo.app.organization.OrgSetup#opener",
                    "org.fuin.porelo.app.organization.OrgWriting#ground",
                    "org.fuin.porelo.app.organization.OrgWriting#session",
                    "org.fuin.porelo.app.organization.ProjectAddressCommand#filed",
                    "org.fuin.porelo.app.organization.ProjectCreateRepositoryCommand#maker",
                    "org.fuin.porelo.app.organization.ProjectInitCommand#asker",
                    "org.fuin.porelo.app.organization.ProjectInitCommand#detector",
                    "org.fuin.porelo.app.organization.ProjectListCommand#hostFiles",
                    "org.fuin.porelo.app.organization.ProjectRepositoryCommand$Changing#places",
                    "org.fuin.porelo.app.organization.ProjectShowCommand#files",
                    "org.fuin.porelo.app.organization.ProjectSignCommand#looks",
                    "org.fuin.porelo.app.organization.ProjectSignRepositoryFileCommand#organization",
                    "org.fuin.porelo.app.project.ClearCommand#asker",
                    "org.fuin.porelo.app.project.HostGatherCommand#attributes",
                    "org.fuin.porelo.app.project.HostGatherCommand#context",
                    "org.fuin.porelo.app.project.HostGatherCommand#declarations",
                    "org.fuin.porelo.app.project.HostGatherCommand#files",
                    "org.fuin.porelo.app.project.HostGatherCommand#forgeConf",
                    "org.fuin.porelo.app.project.HostGatherCommand#found",
                    "org.fuin.porelo.app.project.HostGatherCommand#issuers",
                    "org.fuin.porelo.app.project.HostGatherCommand#taken",
                    "org.fuin.porelo.app.project.HostGatherCommand#terminal",
                    "org.fuin.porelo.app.project.HostGatherCommand#uid",
                    "org.fuin.porelo.app.project.HostGatherFiles#openedAttributes",
                    "org.fuin.porelo.app.project.HostGatherFiles#timeout",
                    "org.fuin.porelo.app.project.HostGatherPush#attributes",
                    "org.fuin.porelo.app.project.HostGatherPush#declarations",
                    "org.fuin.porelo.app.project.HostGatherPush#files",
                    "org.fuin.porelo.app.project.HostGatherPush#forgeConf",
                    "org.fuin.porelo.app.project.HostGatherPush#found",
                    "org.fuin.porelo.app.project.HostGatherPush#issuers",
                    "org.fuin.porelo.app.project.HostGatherPush#opener",
                    "org.fuin.porelo.app.project.HostGatherPush#taken",
                    "org.fuin.porelo.app.project.HostGatherPush#terminal",
                    "org.fuin.porelo.app.project.HostGatherPush#uid",
                    "org.fuin.porelo.app.project.ProjectRemoveCommand#asker",
                    "org.fuin.porelo.app.project.PruneCommand#asker",
                    "org.fuin.porelo.app.project.UpstreamWatch#central",
                    "org.fuin.porelo.app.project.UpstreamWatch#hostFiles",
                    "org.fuin.porelo.app.task.BuildsWiring#owned",
                    "org.fuin.porelo.app.task.CredentialWiring#namespace",
                    "org.fuin.porelo.app.task.CredentialWiring#owned",
                    "org.fuin.porelo.app.task.ProjectTaking#hostForge",
                    "org.fuin.porelo.app.task.ProjectTaking#recording",
                    "org.fuin.porelo.app.task.RunFollower#idle",
                    "org.fuin.porelo.app.task.RunFollower#taken",
                    "org.fuin.porelo.app.task.TaskAttachCommand#terminal",
                    "org.fuin.porelo.app.task.TaskControl#hosts",
                    "org.fuin.porelo.app.task.TaskPortCommand#namespace",
                    "org.fuin.porelo.app.task.TaskPortRelayCommand#until",
                    "org.fuin.porelo.app.task.TaskRunCommand#detector",
                    "org.fuin.porelo.app.task.TaskRunCommand#firstStartAsker",
                    "org.fuin.porelo.app.task.TaskRunCommand#hosts",
                    "org.fuin.porelo.app.task.TaskRunCommand#lastRefusal",
                    "org.fuin.porelo.app.task.TaskRunCommand#leaveDefaultAsker",
                    "org.fuin.porelo.app.task.TaskRunCommand#organization",
                    "org.fuin.porelo.app.task.TaskRunCommand#proposalAsker",
                    "org.fuin.porelo.app.task.TaskRunCommand#standing",
                    "org.fuin.porelo.app.task.TaskRunCommand#starting",
                    "org.fuin.porelo.app.task.TaskRunCommand#taskAsker",
                    "org.fuin.porelo.app.task.TaskRunCommand#terminal",
                    "org.fuin.porelo.app.task.TaskRunCommand#uncertifiedAsker",
                    "org.fuin.porelo.app.vault.CredentialSignIn#reading",
                    "org.fuin.porelo.app.vault.HostFollowCommand#found",
                    "org.fuin.porelo.app.vault.HostFollowCommand#taken",
                    "org.fuin.porelo.app.vault.HostForgeTokenCommand#attributes",
                    "org.fuin.porelo.app.vault.HostForgeTokenCommand#declarations",
                    "org.fuin.porelo.app.vault.HostForgeTokenCommand#forgeConf",
                    "org.fuin.porelo.app.vault.HostForgeTokenCommand#found",
                    "org.fuin.porelo.app.vault.HostForgeTokenCommand#hostProgram",
                    "org.fuin.porelo.app.vault.HostForgeTokenCommand#received",
                    "org.fuin.porelo.app.vault.HostForgeTokenCommand#taken",
                    "org.fuin.porelo.app.vault.HostForgeTokenCommand#terminal",
                    "org.fuin.porelo.app.vault.HostStopSecretsCommand#cache",
                    "org.fuin.porelo.app.vault.HostStopSecretsCommand#retryReader",
                    "org.fuin.porelo.app.vault.HostStopSecretsCommand#terminal",
                    "org.fuin.porelo.app.vault.HostUnlockCommand#asker",
                    "org.fuin.porelo.app.vault.HostUnlockCommand#identities",
                    "org.fuin.porelo.app.vault.IdentityBackupKeyCommand#opener",
                    "org.fuin.porelo.app.vault.IdentityBackupKeyCommand#terminal",
                    "org.fuin.porelo.app.vault.IdentityCreateCommand#opener",
                    "org.fuin.porelo.app.vault.IdentityCreateCommand#store",
                    "org.fuin.porelo.app.vault.IdentityKeysCommand#opener",
                    "org.fuin.porelo.app.vault.IdentityProposeCommand#directories",
                    "org.fuin.porelo.app.vault.IdentityProposeCommand#opener",
                    "org.fuin.porelo.app.vault.IdentityRenewCommand#opener",
                    "org.fuin.porelo.app.vault.IdentityRevokeCommand#opener",
                    "org.fuin.porelo.app.vault.IdentityRevokeCommand#store",
                    "org.fuin.porelo.app.vault.IdentityRotateCommand#opener",
                    "org.fuin.porelo.app.vault.IdentityRotateCommand#store",
                    "org.fuin.porelo.app.vault.IdentityShowCommand#opener",
                    "org.fuin.porelo.app.vault.VaultCredentialCommand#standardOutputIsATerminal",
                    "org.fuin.porelo.app.vault.VaultLoginCommand#asker",
                    "org.fuin.porelo.app.vault.VaultLoginCommand#importer",
                    "org.fuin.porelo.app.vault.VaultLoginCommand#login",
                    "org.fuin.porelo.app.vault.VaultRelayCommand#bind",
                    "org.fuin.porelo.app.vault.VaultServeCommand#tokenHttp",
                    "org.fuin.porelo.app.vault.VaultUnlockCommand#asker");

    @Test
    void onlyTheFrozenSeamFieldsExist() {
        assertThat(
                        FrozenList.differences(
                                seams(areas()),
                                SEAMS,
                                "is not on the list",
                                "is no longer a seam field: take it off the list"))
                .as("package-private or protected instance fields that are not final")
                .isEmpty();
    }

    @Test
    void theListOnlyShrinks() {
        assertThat(SEAMS).as("the frozen seam fields").hasSize(BOUND);
        assertThat(new TreeSet<>(SEAMS))
                .as("the frozen seam fields, each once")
                .hasSameSizeAs(SEAMS);
    }

    @Test
    void theImportHoldsTheAreas() {
        assertThat(areas().contain(PoreloContext.class)).as("the areas are imported").isTrue();
    }

    @Test
    void aSeamFieldThatIsNotListedIsFound() {
        final JavaClasses planted =
                new ClassFileImporter()
                        .importClasses(PlantedSeamField.class, PlantedSeamFree.class);
        assertThat(
                        FrozenList.differences(
                                seams(planted), List.of(), "is not on the list", "is stale"))
                .as(
                        "the scan on a planted class with a seam beside an option, a final, a private and a static field")
                .containsExactly(PlantedSeamField.class.getName() + "#reader is not on the list");
    }

    @Test
    void aListedFieldThatIsNoSeamIsFound() {
        final JavaClasses planted = new ClassFileImporter().importClasses(PlantedSeamFree.class);
        final String fixed = PlantedSeamFree.class.getName() + "#fixed";
        assertThat(
                        FrozenList.differences(
                                seams(planted), List.of(fixed), "is not on the list", "is stale"))
                .as("the scan on a listed field that is final")
                .containsExactly(fixed + " is stale");
    }

    /**
     * Returns the package-private and protected instance fields that are not final and not set by
     * picocli.
     */
    static Set<String> seams(final JavaClasses classes) {
        final Set<String> found = new TreeSet<>();
        for (final JavaClass type : classes) {
            for (final JavaField field : type.getFields()) {
                final Set<JavaModifier> modifiers = field.getModifiers();
                if (modifiers.contains(JavaModifier.STATIC)
                        || modifiers.contains(JavaModifier.FINAL)
                        || modifiers.contains(JavaModifier.PUBLIC)
                        || modifiers.contains(JavaModifier.PRIVATE)
                        || modifiers.contains(JavaModifier.SYNTHETIC)
                        || setByPicocli(field)) {
                    continue;
                }
                found.add(type.getName() + "#" + field.getName());
            }
        }
        return found;
    }

    private static boolean setByPicocli(final JavaField field) {
        return field.getAnnotations().stream()
                .anyMatch(a -> a.getRawType().getName().startsWith("picocli."));
    }

    private static JavaClasses areas() {
        return new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("org.fuin.porelo.app");
    }
}
