package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaCodeUnit;
import com.tngtech.archunit.core.domain.JavaMethodCall;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.util.List;
import java.util.Set;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.base.PoreloPaths;
import org.junit.jupiter.api.Test;

/**
 * Tests that the code reaches the account it runs as only where it was given no other.
 *
 * <p>The gate's helpers asked for this process's own account instead of the machine a command was
 * given, so every test that gave a gate command a machine of its own wrote mirrors into the
 * developer's account - a project 'uc' the operator cleared, and found again after the next build.
 *
 * <p>Read from every main class of Porelo: a command's default, set where it is made and replaced
 * by the factory with the machine it was given (a class the factory gives a context), and the two
 * entry points, which are the real account by definition, may ask for it; nothing else may.
 */
class RealAccountTest {

    /** The entry points, by class and method, which are the real account by definition. */
    private static final Set<String> MAINS =
            Set.of(
                    "org.fuin.porelo.app.PoreloCli.main",
                    "org.fuin.porelo.daemon.PoreloDaemon.main");

    @Test
    void nothingButACommandsDefaultAndTheTwoMainsAsksForTheRealAccount() {
        assertThat(refused(asking(porelo())))
                .as("asked for the real account where a machine was given")
                .isEmpty();
    }

    @Test
    void theReadFindsTheCommandsDefaultsAndBothMains() {
        final List<String> found = asking(porelo()).stream().map(RealAccountTest::where).toList();
        assertThat(found)
                .as("the places that ask for the real account")
                .contains("org.fuin.porelo.app.PoreloCli.main")
                .contains("org.fuin.porelo.daemon.PoreloDaemon.main")
                .contains("org.fuin.porelo.app.project.HostGatherCommand.<init>");
    }

    @Test
    void aPlantedHelperThatAsksIsFound() {
        final List<JavaMethodCall> planted =
                asking(new ClassFileImporter().importClasses(Helper.class, Command.class));
        assertThat(refused(planted))
                .as("a helper that asks, beside a command's default that may")
                .containsExactlyInAnyOrder(
                        Helper.class.getName() + ".mirror", Helper.class.getName() + ".paths");
    }

    @Test
    void aPlantedCommandThatAsksForThePathsOrTwiceInItsConstructorIsFound() {
        final List<JavaMethodCall> planted =
                asking(
                        new ClassFileImporter()
                                .importClasses(
                                        Command.class, PathsCommand.class, TwiceCommand.class));
        assertThat(refused(planted))
                .as("a constructor may ask for the real context once and for nothing else")
                .containsExactlyInAnyOrder(
                        PathsCommand.class.getName() + ".<init>",
                        TwiceCommand.class.getName() + ".<init>",
                        TwiceCommand.class.getName() + ".<init>");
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
        return calls.stream()
                .filter(call -> !allowed(call, calls))
                .map(RealAccountTest::where)
                .toList();
    }

    /**
     * A command's default is its field initializer, which the bytecode puts into its constructor
     * beside any statement, so a constructor of a class the factory gives a context may ask for the
     * real context once and for nothing else.
     */
    private static boolean allowed(final JavaMethodCall call, final List<JavaMethodCall> all) {
        final JavaCodeUnit origin = call.getOrigin();
        final var owner = origin.getOwner();
        return owner.isEquivalentTo(PoreloContext.class)
                || owner.isEquivalentTo(PoreloPaths.class)
                || origin.isConstructor()
                        && owner.isAssignableTo(PoreloFactory.ContextAware.class)
                        && call.getTargetOwner().isEquivalentTo(PoreloContext.class)
                        && all.stream().filter(other -> other.getOrigin().equals(origin)).count()
                                == 1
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

    /** A command whose default is the real account, as a command's may be. */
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

    /** A command that asks for the paths of the real account in its constructor, as none may. */
    static final class PathsCommand implements PoreloFactory.ContextAware {
        private PoreloContext context;

        PathsCommand() {
            PoreloPaths.current();
        }

        @Override
        public void setContext(final PoreloContext context) {
            this.context = context;
        }
    }

    /** A command that asks for the real context twice in its constructor, as none may. */
    static final class TwiceCommand implements PoreloFactory.ContextAware {
        private PoreloContext context = PoreloContext.real();

        TwiceCommand() {
            context = PoreloContext.real();
        }

        @Override
        public void setContext(final PoreloContext context) {
            this.context = context;
        }
    }
}
