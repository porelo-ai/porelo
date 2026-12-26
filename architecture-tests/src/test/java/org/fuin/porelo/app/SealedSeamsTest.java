package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaCodeUnit;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Keeps the seams that replace a check out of reach of other packages: each member listed here
 * stays package-private, and a test that needs one lives in its class's package.
 *
 * <p>A member is listed when it takes what a check would otherwise read for itself (a reader of
 * file owners and modes, a check of a program, a receiver of a secret, the adapters' descriptions,
 * an offered credential), or when it is there for tests (a record written with no check, a
 * constructor that points at another vault or program). Public, any module that links the area
 * could hand it an accepting stand-in, and the guard would pass on what the caller says.
 */
class SealedSeamsTest {

    /** Each sealed member, as {@code <class>#<name>(<parameter count>)}. */
    static final List<String> SEALED =
            List.of(
                    "org.fuin.porelo.app.egress.ShieldServeCommand#ownersFrom(1)",
                    "org.fuin.porelo.app.vault.HostForgeTokenCommand#gathering(7)",
                    "org.fuin.porelo.app.model.CredentialDeclarations#recordOnly(1)",
                    "org.fuin.porelo.app.model.CredentialDeclarations#describedBy(1)",
                    "org.fuin.porelo.app.account.NeedCredentials#describedBy(1)",
                    "org.fuin.porelo.app.account.FollowCredential#open(5)",
                    "org.fuin.porelo.app.model.HostCentral#<init>(2)",
                    "org.fuin.porelo.app.model.HostCentral#<init>(3)",
                    "org.fuin.porelo.app.model.MachineInstallation#<init>(9)",
                    "org.fuin.porelo.app.model.HostForgeAddress#<init>(3)",
                    "org.fuin.porelo.app.model.GateSupport#gate(7)",
                    "org.fuin.porelo.app.mailbox.Mailbox#<init>(2)",
                    "org.fuin.porelo.app.gate.ScannerImportRun#<init>(2)",
                    "org.fuin.porelo.app.project.VaultClearing#<init>(2)",
                    "org.fuin.porelo.app.vault.SecretsStopping#cache(3)",
                    "org.fuin.porelo.app.task.RunLimitWatch#<init>(8)",
                    "org.fuin.porelo.app.task.BuildTarget#of(5)",
                    "org.fuin.porelo.app.messaging.TransportLifecycle#enrollHeld(5)",
                    "org.fuin.porelo.app.messaging.TransportLifecycle#of(2)",
                    "org.fuin.porelo.app.messaging.TransportLifecycle$Parts#withFilesAndPrograms(2)",
                    "org.fuin.porelo.app.messaging.TransportLifecycle$Parts#withFeatures(1)",
                    "org.fuin.porelo.app.messaging.MessageWatch#of(2)",
                    "org.fuin.porelo.app.messaging.MessageWatch$Parts#withVaultOpen(1)",
                    "org.fuin.porelo.app.messaging.TransportConversations#<init>(2)",
                    "org.fuin.porelo.app.messaging.TransportConversations$Parts#withFilesAndPrograms(2)",
                    "org.fuin.porelo.app.messaging.TaskConversations#featuresAt(1)",
                    "org.fuin.porelo.app.task.TaskResumer#<init>(3)",
                    "org.fuin.porelo.app.vault.AgentLogin#<init>(2)",
                    "org.fuin.porelo.app.model.HostForgeLending#<init>(5)",
                    "org.fuin.porelo.app.account.HostForgeReviewLending#forReview(3)",
                    "org.fuin.porelo.app.task.HostForgeAccess#<init>(5)",
                    "org.fuin.porelo.app.task.HostForgeAccess#<init>(6)");

    private static final Pattern ENTRY = Pattern.compile("([\\w.$]+)#([\\w<>]+)\\((\\d+)\\)");

    @Test
    void noSealedMemberIsPublic() {
        assertThat(publicOrMissing(areas(), SEALED)).as("sealed members that are public").isEmpty();
    }

    @Test
    void aPublicSealedMemberIsFound() {
        final JavaClasses planted = new ClassFileImporter().importClasses(Planted.class);
        final String reader = Planted.class.getName() + "#withReader(1)";
        final String constructor = Planted.class.getName() + "#<init>(2)";
        assertThat(publicOrMissing(planted, List.of(reader, constructor)))
                .as("the check on a planted class with a public seam and a public constructor")
                .containsExactly(reader + " is public", constructor + " is public");
    }

    @Test
    void aSealedMemberThatIsGoneIsFound() {
        final JavaClasses planted = new ClassFileImporter().importClasses(Planted.class);
        final String gone = Planted.class.getName() + "#withReader(2)";
        assertThat(publicOrMissing(planted, List.of(gone)))
                .as("the check on a listed member the class does not have")
                .containsExactly(gone + " does not exist");
    }

    /**
     * Returns what is wrong with the listed members: each that is public, and each that does not
     * exist, since a stale entry would guard nothing.
     */
    private static List<String> publicOrMissing(
            final JavaClasses classes, final List<String> list) {
        final List<String> wrong = new ArrayList<>();
        for (final String entry : list) {
            final Matcher m = ENTRY.matcher(entry);
            assertThat(m.matches()).as("the entry %s reads", entry).isTrue();
            final String type = m.group(1);
            final String name = m.group(2);
            final int count = Integer.parseInt(m.group(3));
            final List<JavaCodeUnit> found = new ArrayList<>();
            if (classes.contain(type)) {
                final JavaClass owner = classes.get(type);
                for (final JavaCodeUnit unit : owner.getCodeUnits()) {
                    if (unit.getName().equals(name)
                            && unit.getRawParameterTypes().size() == count) {
                        found.add(unit);
                    }
                }
            }
            if (found.isEmpty()) {
                wrong.add(entry + " does not exist");
            } else if (found.stream()
                    .anyMatch(u -> u.getModifiers().contains(JavaModifier.PUBLIC))) {
                wrong.add(entry + " is public");
            }
        }
        return wrong;
    }

    private static JavaClasses areas() {
        return new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("org.fuin.porelo.app");
    }

    /**
     * A class with a public seam and a public constructor that takes one, as no listed member may
     * be.
     */
    static final class Planted {
        private final Runnable reader;

        public Planted(final Runnable reader, final String name) {
            this.reader = reader;
        }

        public Planted withReader(final Runnable other) {
            return new Planted(other, String.valueOf(reader));
        }
    }
}
