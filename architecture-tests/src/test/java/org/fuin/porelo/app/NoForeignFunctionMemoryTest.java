package org.fuin.porelo.app;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import java.lang.foreign.Linker;
import org.junit.jupiter.api.Test;

/**
 * Verifies that {@code porelo-wire} and {@code porelo-hooks} make no use of the Foreign Function
 * &amp; Memory API; the import of wire's packages also covers {@code porelo-wire-varlink}, {@code
 * porelo-wire-adapter}, {@code porelo-task-records} and {@code porelo-host-files}, which share
 * them.
 *
 * <p>The three OCI hooks are built {@code --static --libc=musl}. Spike S5 showed that any FFM use
 * fails in a static image, because {@code Linker.defaultLookup()} dlopens {@code libc.so.6} on its
 * first downcall. The hooks are compiled into those binaries, and wire is on their class path, so
 * the constraint holds for both.
 *
 * <p>A violation is invisible at build time: the native image links, and the hook fails at
 * container-create time - on the fail-closed path, where a failure stops the container from
 * starting at all.
 */
class NoForeignFunctionMemoryTest {

    private static final String WIRE = "org.fuin.porelo.wire";

    private static final String HOOKS = "org.fuin.porelo.hooks";

    @Test
    void noClassOfWireOrTheHooksMayDependOnTheForeignFunctionAndMemoryApi() {
        rule().check(shipped());
    }

    @Test
    void theImportHoldsWireAndTheHooks() {
        final JavaClasses shipped = shipped();
        assertThat(shipped.stream().filter(type -> type.getPackageName().startsWith(WIRE)))
                .as("classes of wire are imported")
                .isNotEmpty();
        assertThat(shipped.stream().filter(type -> type.getPackageName().equals(WIRE + ".varlink")))
                .as("classes of wire-varlink are imported")
                .isNotEmpty();
        assertThat(shipped.stream().filter(type -> type.getPackageName().equals(WIRE + ".adapter")))
                .as("classes of wire-adapter are imported")
                .isNotEmpty();
        assertThat(shipped.stream().filter(type -> type.getPackageName().startsWith(HOOKS)))
                .as("classes of the hooks are imported")
                .isNotEmpty();
    }

    @Test
    void theRuleFindsAPlantedDowncall() {
        final JavaClasses planted = new ClassFileImporter().importClasses(Downcalls.class);
        assertThatThrownBy(() -> rule().check(planted))
                .as("the rule on a class that takes the linker")
                .hasMessageContaining(Downcalls.class.getName());
    }

    /**
     * What ships alone: a test's own helper, such as the one that sets the umask, is never in the
     * hooks' image.
     */
    private static JavaClasses shipped() {
        return new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages(WIRE, HOOKS);
    }

    private static ArchRule rule() {
        return noClasses()
                .should()
                .dependOnClassesThat()
                .resideInAPackage("java.lang.foreign..")
                .because(
                        "wire and the hooks are linked statically against musl and FFM dlopens"
                                + " libc.so.6 (S5)");
    }

    /** A class that takes the linker, as none of wire or the hooks may. */
    static final class Downcalls {
        static Linker linker() {
            return Linker.nativeLinker();
        }
    }
}
