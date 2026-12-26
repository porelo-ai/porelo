package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.fuin.porelo.app.account.GivenToken;
import org.fuin.porelo.app.identity.IdentityBackupKeyCommand;
import org.fuin.porelo.app.identity.IdentityOrganization;
import org.fuin.porelo.app.organization.OrgCreateCommand;
import org.fuin.porelo.app.organization.OrgHostCommand;
import org.fuin.porelo.app.organization.OrgWriting;
import org.fuin.porelo.app.parts.PlantedChange;
import org.fuin.porelo.organization.access.OrganizationKeeping;
import org.junit.jupiter.api.Test;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;

/**
 * Harm guarded: a command that changes a private organization and has no way to take the forge's
 * token, so that on a computer without a vault nobody can use it.
 */
class TokenOptionsTest {

    @Test
    void everyCommandThatChangesTheOrganizationTakesTheForgesToken() {
        assertThat(changing(AREAS))
                .as("the walk finds the ways to a change")
                .contains(
                        OrgHostCommand.Change.class.getName(),
                        OrgCreateCommand.class.getName(),
                        IdentityBackupKeyCommand.class.getName());
        assertThat(lacking(AREAS)).isEmpty();
    }

    @Test
    void aChangeIsOpenedInTheTwoPlacesTheWalkKnows() {
        final Set<String> opening = new TreeSet<>();
        for (final JavaClass type : AREAS) {
            if (calls(type, OrganizationKeeping.class, "writes")) {
                opening.add(type.getName());
            }
        }
        assertThat(opening)
                .containsExactlyInAnyOrder(
                        OrgWriting.class.getName(), IdentityOrganization.class.getName());
    }

    @Test
    void aPlantedChangeWithoutTheOptionsIsFound() {
        assertThat(lacking(new ClassFileImporter().importClasses(PlantedChange.class)))
                .containsExactly(PlantedChange.class.getName());
    }

    private static final JavaClasses AREAS =
            new ClassFileImporter()
                    .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                    .importPackages("org.fuin.porelo.app");

    private static Set<String> lacking(final JavaClasses classes) {
        final Set<String> found = changing(classes);
        for (final JavaClass type : classes) {
            if (type.getAllFields().stream()
                    .anyMatch(
                            field ->
                                    field.getRawType().isEquivalentTo(GivenToken.class)
                                            && field.isAnnotatedWith(Mixin.class))) {
                found.remove(type.getName());
            }
        }
        return found;
    }

    private static Set<String> changing(final JavaClasses classes) {
        final Set<String> found = new TreeSet<>();
        for (final JavaClass type : classes) {
            if (type.isAnnotatedWith(Command.class)
                    && Stream.concat(Stream.of(type), type.getAllRawSuperclasses().stream())
                            .anyMatch(TokenOptionsTest::opensAChange)) {
                found.add(type.getName());
            }
        }
        return found;
    }

    private static boolean opensAChange(final JavaClass type) {
        return calls(type, OrgWriting.class, "at")
                || calls(type, IdentityOrganization.class, "required")
                || calls(type, IdentityOrganization.Writes.class, "signingWith");
    }

    /** Whether a class calls a method of another whose name begins so, in a lambda too. */
    private static boolean calls(final JavaClass type, final Class<?> of, final String name) {
        return type.getMethodCallsFromSelf().stream()
                .anyMatch(
                        call ->
                                call.getTargetOwner().isEquivalentTo(of)
                                        && call.getTarget().getName().startsWith(name));
    }
}
