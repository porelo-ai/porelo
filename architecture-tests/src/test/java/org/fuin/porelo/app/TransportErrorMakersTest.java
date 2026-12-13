package org.fuin.porelo.app;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaConstructorCall;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import java.time.Duration;
import org.fuin.porelo.app.base.HostVaultConnection;
import org.fuin.porelo.app.model.AgentEnding;
import org.fuin.porelo.app.organization.ProposalClient;
import org.fuin.porelo.app.task.DaemonRunStarts;
import org.fuin.porelo.app.task.TaskListCommand;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkTimeoutException;
import org.junit.jupiter.api.Test;

/**
 * Keeps the transport's error out of the areas: no class under {@code org.fuin.porelo.app} makes a
 * {@link VarlinkException} or one of its kinds. A refusal is the area's own value or exception, and
 * the daemon turns it into the contract's error in one place of each part; an area that made the
 * wire's error itself would answer past that place, in a shape no contract test reads.
 *
 * <p>Catching one stays allowed: the areas' daemon clients read what a daemon answered.
 */
class TransportErrorMakersTest {

    private static final DescribedPredicate<JavaConstructorCall> MAKES =
            DescribedPredicate.describe(
                    "a constructor of VarlinkException or of a kind of it",
                    call -> call.getTargetOwner().isAssignableTo(VarlinkException.class));

    @Test
    void noAreaClassMakesATransportError() {
        rule().check(porelo());
    }

    @Test
    void theScanCoversTheAreasAndTheirDaemonClients() {
        final JavaClasses porelo = porelo();
        for (final Class<?> client :
                new Class<?>[] {
                    HostVaultConnection.class,
                    AgentEnding.class,
                    TaskListCommand.class,
                    DaemonRunStarts.class,
                    MachineReadiness.class,
                    ProposalClient.class
                }) {
            assertThat(porelo.contain(client)).as("%s is imported", client.getName()).isTrue();
        }
    }

    @Test
    void theRuleFindsAPlantedAreaClassThatMakesOne() {
        final JavaClasses planted = new ClassFileImporter().importClasses(Makes.class);

        assertThatThrownBy(() -> rule().check(planted))
                .as("the rule on an area class that makes the transport's error")
                .hasMessageContaining(Makes.class.getName() + ".refused()")
                .hasMessageContaining(Makes.class.getName() + ".late()");
    }

    @Test
    void catchingOneIsNoFault() {
        rule().check(new ClassFileImporter().importClasses(Catches.class));
    }

    private static ArchRule rule() {
        return noClasses()
                .that()
                .resideInAPackage("org.fuin.porelo.app..")
                .should()
                .callConstructorWhere(MAKES)
                .because(
                        "an area refuses with its own type; the daemon alone makes the contract's"
                                + " error");
    }

    private static JavaClasses porelo() {
        return new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("org.fuin.porelo");
    }

    /** An area class that makes the transport's error, plainly and as one of its kinds. */
    static final class Makes {

        RuntimeException refused() {
            return new VarlinkException("marker");
        }

        RuntimeException late() {
            return new VarlinkTimeoutException("Marker", Duration.ofSeconds(1));
        }
    }

    /** An area class that only reads one, as a daemon client does. */
    static final class Catches {

        String read(final Runnable call) {
            try {
                call.run();
                return "";
            } catch (final VarlinkException ex) {
                return String.valueOf(ex.getErrorName());
            }
        }
    }
}
