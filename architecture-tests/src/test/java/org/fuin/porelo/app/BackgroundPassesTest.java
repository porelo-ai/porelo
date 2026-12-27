package org.fuin.porelo.app;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import java.util.List;
import org.fuin.porelo.app.kernel.BackgroundPass;
import org.junit.jupiter.api.Test;

/**
 * Keeps the daemon's long-lived passes off virtual threads: each starts through {@link
 * BackgroundPass}, on a platform thread of its own.
 *
 * <p>A virtual one pinned in a native call takes a carrier from every other virtual thread; two of
 * them on a two-CPU machine take both.
 */
class BackgroundPassesTest {

    /** The passes, each by its outermost class, in whichever area module holds it. */
    private static final List<String> PASSES =
            List.of(
                    "org.fuin.porelo.app.project.UpstreamWatch",
                    "org.fuin.porelo.app.messaging.MessageWatch",
                    "org.fuin.porelo.app.messaging.MailboxWatcher",
                    "org.fuin.porelo.app.export.ExportSender",
                    "org.fuin.porelo.app.task.ActivityWatch",
                    "org.fuin.porelo.app.task.SettledWatch");

    /** A pass's class or a class nested in it, from the names above. */
    private static final String A_PASS =
            PASSES.stream()
                    .map(java.util.regex.Pattern::quote)
                    .collect(java.util.stream.Collectors.joining("|", "(", ")(\\$.*)?"));

    @Test
    void noPassStartsAVirtualThread() {
        rule().check(apps());
    }

    @Test
    void everyPassStartsThroughBackgroundPass() {
        final JavaClasses apps = apps();
        for (final String pass : PASSES) {
            assertThat(apps.contain(pass)).as("%s is imported", pass).isTrue();
            assertThat(
                            apps.stream()
                                    .filter(type -> within(type, pass))
                                    .flatMap(type -> type.getMethodCallsFromSelf().stream())
                                    .anyMatch(
                                            call ->
                                                    call.getTargetOwner()
                                                                    .isEquivalentTo(
                                                                            BackgroundPass.class)
                                                            && call.getName().equals("start")))
                    .as("%s calls BackgroundPass.start", pass)
                    .isTrue();
        }
    }

    @Test
    void theRuleFindsAPlantedVirtualThread() {
        final JavaClasses planted = new ClassFileImporter().importClasses(UpstreamWatch.class);
        assertThatThrownBy(() -> rule().check(planted))
                .as("the rule on a pass that starts a virtual thread")
                .hasMessageContaining("ofVirtual");
    }

    private static boolean within(final JavaClass type, final String outer) {
        return type.getName().equals(outer) || type.getName().startsWith(outer + "$");
    }

    private static JavaClasses apps() {
        return new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("org.fuin.porelo.app");
    }

    private static ArchRule rule() {
        return noClasses()
                .that()
                .haveNameMatching(A_PASS + "|.*BackgroundPassesTest\\$UpstreamWatch")
                .should()
                .callMethod(Thread.class, "ofVirtual")
                .because("a pass runs on a platform thread of its own, through BackgroundPass");
    }

    /** A pass that starts on a virtual thread, as none may. */
    static final class UpstreamWatch {
        static Thread start(final Runnable pass) {
            return Thread.ofVirtual().start(pass);
        }
    }
}
