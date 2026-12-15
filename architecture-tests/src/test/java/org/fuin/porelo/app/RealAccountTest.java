package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaMethodCall;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.util.List;
import java.util.Set;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.junit.jupiter.api.Test;

/**
 * Tests that the code reaches the account it runs as only where it was given no other.
 *
 * <p>The gate's helpers asked for this process's own account instead of the machine a command was
 * given, so every test that gave a gate command a machine of its own wrote mirrors into the
 * developer's account - a project 'uc' the operator cleared, and found again after the next build.
 *
 * <p>Read from every main class of Porelo: only the two entry points, which are the real account by
 * definition, build the real context and hand it on; a command starts with {@link
 * PoreloContext#UNSET} and waits for the one it is given, so nothing else may ask.
 */
class RealAccountTest {

    /** The entry points, by class and method, which are the real account by definition. */
    private static final Set<String> MAINS =
            Set.of(
                    "org.fuin.porelo.app.PoreloCli.main",
                    "org.fuin.porelo.daemon.PoreloDaemon.main");

    @Test
    void nothingButTheTwoMainsAsksForTheRealAccount() {
        assertThat(refused(asking(porelo())))
                .as("asked for the real account where a machine was given")
                .isEmpty();
    }

    @Test
    void theReadFindsBothMains() {
        final List<String> found = asking(porelo()).stream().map(RealAccountTest::where).toList();
        assertThat(found)
                .as("the places that ask for the real account")
                .contains("org.fuin.porelo.app.PoreloCli.main")
                .contains("org.fuin.porelo.daemon.PoreloDaemon.main");
    }

    @Test
    void aPlantedHelperOrCommandDefaultThatAsksIsFound() {
        final List<JavaMethodCall> planted =
                asking(
                        new ClassFileImporter()
                                .importClasses(Helper.class, Command.class, Unset.class));
        assertThat(refused(planted))
                .as("a helper that asks, and a command whose default is the real context")
                .containsExactlyInAnyOrder(
                        Helper.class.getName() + ".mirror",
                        Helper.class.getName() + ".paths",
                        Command.class.getName() + ".<init>");
    }

    private static JavaClasses porelo() {
        return new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("org.fuin.porelo");
    }

    /** Every call that asks for the real account or its paths. */
    private static List<JavaMethodCall> asking(final JavaClasses classes) {
        return classes.stream()
                .flatMap(type -> type.getMethodCallsFromSelf().stream())
                .filter(
                        call ->
                                call.getTargetOwner().isEquivalentTo(PoreloContext.class)
                                                && call.getName().equals("real")
                                        || call.getTargetOwner().isEquivalentTo(PoreloPaths.class)
                                                && call.getName().equals("current"))
                .toList();
    }

    /** Where the calls that none of the rule's places allows are. */
    private static List<String> refused(final List<JavaMethodCall> calls) {
        return calls.stream().filter(call -> !allowed(call)).map(RealAccountTest::where).toList();
    }

    /** The context and the paths build themselves; the two mains build the real ones. */
    private static boolean allowed(final JavaMethodCall call) {
        final var owner = call.getOrigin().getOwner();
        return owner.isEquivalentTo(PoreloContext.class)
                || owner.isEquivalentTo(PoreloPaths.class)
                || MAINS.contains(where(call));
    }

    private static String where(final JavaMethodCall call) {
        return call.getOrigin().getOwner().getName() + "." + call.getOrigin().getName();
    }

    /** A helper that asks for the real account, as none may. */
    static final class Helper {
        static PoreloContext mirror() {
            return PoreloContext.real();
        }

        static PoreloPaths paths() {
            return PoreloPaths.current();
        }
    }

    /** A command whose default is the real context, as none may. */
    static final class Command implements PoreloFactory.ContextAware {
        private PoreloContext context = PoreloContext.real();

        @Override
        public void setContext(final PoreloContext context) {
            this.context = context;
        }

        PoreloContext context() {
            return context;
        }
    }

    /** A command that waits for its context, as every one does. */
    static final class Unset implements PoreloFactory.ContextAware {
        private PoreloContext context = PoreloContext.UNSET;

        @Override
        public void setContext(final PoreloContext context) {
            this.context = context;
        }

        PoreloContext context() {
            return context;
        }
    }
}
