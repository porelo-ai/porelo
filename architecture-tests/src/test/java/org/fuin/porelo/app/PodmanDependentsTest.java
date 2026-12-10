package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.fuin.porelo.app.task.PlantedPodmanUser;
import org.junit.jupiter.api.Test;

/**
 * Keeps a new dependent of the container runtime out of every class outside {@code
 * org.fuin.porelo.runtime}: a class depends on {@code Podman} when it names it or one of its nested
 * types, or when it calls, or refers to, a method or constructor that hands one back, as {@code
 * PoreloContext.podman()} does. Classes nested in one count for the top-level class they sit in.
 *
 * <p>Every top-level class that depends on it today is a frozen exception, named by its class; a
 * class named here that no longer depends on it fails, and the list is bounded at today's size, so
 * it only shrinks.
 */
class PodmanDependentsTest {

    private static final String RUNTIME = "org.fuin.porelo.runtime";

    private static final String PODMAN = RUNTIME + ".Podman";

    /** Today's size of the frozen list, which it may only fall below. */
    private static final int FROZEN_BOUND = 60;

    /** The top-level classes that depend on the runtime today: they only go. */
    private static final Set<String> FROZEN =
            Set.of(
                    "org.fuin.porelo.app.MachineReadiness",
                    "org.fuin.porelo.app.base.AgentBinary",
                    "org.fuin.porelo.app.base.PoreloContext",
                    "org.fuin.porelo.app.base.ScreenFile",
                    "org.fuin.porelo.app.base.TaskCertificates",
                    "org.fuin.porelo.app.base.TaskHistory",
                    "org.fuin.porelo.app.base.TaskIdentities",
                    "org.fuin.porelo.app.base.TaskReservations",
                    "org.fuin.porelo.app.base.TaskRunner",
                    "org.fuin.porelo.app.egress.RunningEgress",
                    "org.fuin.porelo.app.gate.CheckoutApproval",
                    "org.fuin.porelo.app.gate.MachineTaskRights",
                    "org.fuin.porelo.app.messaging.AgentWake",
                    "org.fuin.porelo.app.messaging.MessageWatch",
                    "org.fuin.porelo.app.messaging.TaskRoomSweep",
                    "org.fuin.porelo.app.model.AgentEnding",
                    "org.fuin.porelo.app.model.AgentWaiting",
                    "org.fuin.porelo.app.model.HandIns",
                    "org.fuin.porelo.app.model.ProjectInventory",
                    "org.fuin.porelo.app.model.ProjectNames",
                    "org.fuin.porelo.app.model.TaskCandidates",
                    "org.fuin.porelo.app.model.TaskInventory",
                    "org.fuin.porelo.app.model.TaskNames",
                    "org.fuin.porelo.app.model.TaskSession",
                    "org.fuin.porelo.app.model.TaskTarget",
                    "org.fuin.porelo.app.model.UnhandedWork",
                    "org.fuin.porelo.app.project.ProjectDeletion",
                    "org.fuin.porelo.app.project.Prune",
                    "org.fuin.porelo.app.task.AgentRun",
                    "org.fuin.porelo.app.task.CallerKeyClaims",
                    "org.fuin.porelo.app.task.GateWiring",
                    "org.fuin.porelo.app.task.LaunchCleanup",
                    "org.fuin.porelo.app.task.Preparation",
                    "org.fuin.porelo.app.task.PullRequestPins",
                    "org.fuin.porelo.app.task.RunEndedReading",
                    "org.fuin.porelo.app.task.RunLimitWatch",
                    "org.fuin.porelo.app.task.TaskAttachCommand",
                    "org.fuin.porelo.app.task.TaskBranch",
                    "org.fuin.porelo.app.task.TaskBringBack",
                    "org.fuin.porelo.app.task.TaskControl",
                    "org.fuin.porelo.app.task.TaskImageSettings",
                    "org.fuin.porelo.app.task.TaskLaunch",
                    "org.fuin.porelo.app.task.TaskLogsCommand",
                    "org.fuin.porelo.app.task.TaskPanic",
                    "org.fuin.porelo.app.task.TaskPrepareCommand",
                    "org.fuin.porelo.app.task.TaskRefresh",
                    "org.fuin.porelo.app.task.TaskResumeCommand",
                    "org.fuin.porelo.app.task.TaskResumer",
                    "org.fuin.porelo.app.task.TaskRunCommand",
                    "org.fuin.porelo.app.task.TaskStopper",
                    "org.fuin.porelo.app.task.WorkspaceSetup",
                    "org.fuin.porelo.app.vault.AgentLogin",
                    "org.fuin.porelo.app.vault.VaultLockCommand",
                    "org.fuin.porelo.app.vault.VaultPassphraseCommand",
                    "org.fuin.porelo.daemon.AgentMethods",
                    "org.fuin.porelo.daemon.PoreloDaemon",
                    "org.fuin.porelo.daemon.ReviewParts",
                    "org.fuin.porelo.daemon.TaskLifecycleMethods",
                    "org.fuin.porelo.daemon.TaskLogMethods",
                    "org.fuin.porelo.daemon.TaskStartMethods");

    /** A known dependent, which the rule must find. */
    private static final String KNOWN_HIT = "org.fuin.porelo.app.base.PoreloContext";

    @Test
    void noClassOutsideTheRuntimeDependsOnPodmanBeyondTheFrozenOnes() {
        final Set<String> found = dependents(porelo());
        System.out.println("Dependents of Podman outside the runtime: " + found.size());
        found.forEach(name -> System.out.println("  " + name));

        assertThat(misfits(found, FROZEN))
                .as(
                        "the classes that depend on Podman and are not listed, and the listed"
                                + " ones that no longer do")
                .isEmpty();
    }

    @Test
    void theFrozenListOnlyShrinks() {
        holdsAtMost(FROZEN, FROZEN_BOUND);
    }

    @Test
    void aFrozenListAboveItsBoundFails() {
        final Set<String> more = new TreeSet<>(FROZEN);
        more.add("org.fuin.porelo.app.Added");

        assertThatThrownBy(() -> holdsAtMost(more, FROZEN_BOUND))
                .as("the frozen list with one entry more")
                .hasMessageContaining("the frozen list only shrinks");
    }

    @Test
    void theRuleFindsAKnownDependentAndReadsTheDaemon() {
        final JavaClasses porelo = porelo();

        assertThat(dependents(porelo)).as("the dependents found").contains(KNOWN_HIT);
        assertThat(porelo.contain("org.fuin.porelo.daemon.PoreloDaemon"))
                .as("the daemon's classes are imported")
                .isTrue();
    }

    @Test
    void aListedClassThatNoLongerDependsFails() {
        assertThat(misfits(Set.of(), Set.of("org.fuin.porelo.app.Gone")))
                .containsExactly("listed, but depends on none: org.fuin.porelo.app.Gone");
    }

    @Test
    void aPlantedTaskClassThatCallsTheContextsRuntimeFails() {
        final String file = PlantedPodmanUser.class.getName().replace('.', '/') + ".class";
        final JavaClasses planted =
                new ClassFileImporter()
                        .withImportOption(
                                location ->
                                        ImportOption.Predefined.DO_NOT_INCLUDE_TESTS.includes(
                                                        location)
                                                || location.contains(file))
                        .importPackages("org.fuin.porelo");

        assertThat(misfits(dependents(planted), FROZEN))
                .as("the misfits with the planted class")
                .contains("not listed: " + PlantedPodmanUser.class.getName());
    }

    /** The top-level classes outside the runtime that depend on {@code Podman}. */
    private static Set<String> dependents(final JavaClasses classes) {
        final Set<String> found = new TreeSet<>();
        for (final JavaClass type : classes) {
            final String home = type.getPackageName();
            if (home.equals(RUNTIME) || home.startsWith(RUNTIME + ".")) {
                continue;
            }
            final boolean names =
                    type.getDirectDependenciesFromSelf().stream()
                            .anyMatch(dependency -> podman(dependency.getTargetClass()));
            final boolean reaches =
                    type.getCodeUnitAccessesFromSelf().stream()
                            .anyMatch(access -> podman(access.getTarget().getRawReturnType()));
            if (names || reaches) {
                found.add(topLevel(type.getName()));
            }
        }
        return found;
    }

    private static boolean podman(final JavaClass type) {
        final String name = type.getBaseComponentType().getName();
        return name.equals(PODMAN) || name.startsWith(PODMAN + "$");
    }

    private static String topLevel(final String name) {
        final int nested = name.indexOf('$');
        return nested < 0 ? name : name.substring(0, nested);
    }

    /** The classes found and not listed, and the listed ones not found. */
    private static List<String> misfits(final Set<String> found, final Set<String> frozen) {
        final List<String> misfits = new ArrayList<>();
        found.stream()
                .filter(name -> !frozen.contains(name))
                .forEach(name -> misfits.add("not listed: " + name));
        frozen.stream()
                .filter(name -> !found.contains(name))
                .sorted()
                .forEach(name -> misfits.add("listed, but depends on none: " + name));
        return misfits;
    }

    /** Fails unless the list holds at most its bound, saying that it only shrinks. */
    private static void holdsAtMost(final Set<String> list, final int bound) {
        assertThat(list.size())
                .as("the frozen list only shrinks: it holds at most %d entries", bound)
                .isLessThanOrEqualTo(bound);
    }

    private static JavaClasses porelo() {
        return new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("org.fuin.porelo");
    }
}
