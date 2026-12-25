package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.model.MadeCheckouts;
import org.fuin.porelo.app.model.StartStep;
import org.fuin.porelo.app.model.StartSteps;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.gate.SubtreeCheckout;
import org.junit.jupiter.api.Test;

/** A start's new checkout is refused as a whole, made once, and worked in as any other. */
class CheckoutMakingTest {

    private static final Path PLACE = Path.of("/work/both");

    private static final Project SHOP =
            ProjectReader.read(
                    new java.io.StringReader(
                            """
                            project:
                              name: shop
                              security_class: guarded
                            image:
                              from: ubuntu:24.04
                            repositories:
                              app:
                                upstream: https://forge.example/you/app.git
                            """),
                    "project.yml");

    private final List<String> did = new ArrayList<>();

    private final List<StartStep> steps = new ArrayList<>();

    private List<SourceChecks.Check> checks =
            List.of(
                    check("app", SourceChecks.Outcome.READY),
                    check("lib", SourceChecks.Outcome.READY));

    private NewCheckouts.Refused unplaced;

    private SubtreeCheckout.NotAdded notAdded;

    private RuntimeException calledOff;

    @Test
    void aStartThatNamesNoneGoesOnUntouched() {
        final ProjectRead read = read(null, false);

        assertThat(run(read)).isEqualTo(new StepOutcome.GoOn<>(read));
        assertThat(did).isEmpty();
    }

    @Test
    void itIsMadeAndTheStartGoesOnInItFromItsOwnBranch() {
        final StepOutcome<ProjectRead> outcome = run(read(asked(), false));

        assertThat(outcome).isInstanceOf(StepOutcome.GoOn.class);
        final LaunchRequest goesOn = ((StepOutcome.GoOn<ProjectRead>) outcome).value().request();
        assertThat(goesOn.repository()).isEqualTo("both");
        assertThat(goesOn.base()).isNotNull();
        assertThat(goesOn.base().branch()).isEqualTo("main");
        assertThat(goesOn.base().source()).isEqualTo("CHECKOUT");
        assertThat(did).containsExactly("place", "checks", "make", "made", "again");
        assertThat(steps)
                .extracting(StartStep::step, StartStep::state, StartStep::directory)
                .containsExactly(
                        row(StartStep.State.STARTED, "app"),
                        row(StartStep.State.DONE, "app"),
                        row(StartStep.State.STARTED, "lib"),
                        row(StartStep.State.DONE, "lib"));
    }

    @Test
    void aPlaceThatDoesNotTakeItIsRefusedBeforeAnySourceIsAsked() {
        unplaced = new NewCheckouts.Refused(NewCheckouts.Reason.NAME_TAKEN, "it is there");

        refused(run(read(asked(), false)), StartRefusal.CHECKOUT_REFUSED, "it is there");
        assertThat(did).containsExactly("place", "refused NAME_TAKEN");
    }

    @Test
    void aSourceThatCannotTakePartMakesNothing() {
        checks =
                List.of(
                        check("app", SourceChecks.Outcome.READY),
                        check("lib", SourceChecks.Outcome.UNKNOWN_BRANCH));

        refused(run(read(asked(), false)), StartRefusal.SOURCES_REFUSED, "lib");
        assertThat(did).containsExactly("place", "checks", "checked [READY, UNKNOWN_BRANCH]");
        assertThat(steps).isEmpty();
    }

    @Test
    void aSourceThatCannotBeAddedFailsItsOwnStepAndIsNamed() {
        notAdded =
                new SubtreeCheckout.NotAdded("lib", SubtreeCheckout.Reason.SUBMODULE, "it has one");

        refused(run(read(asked(), false)), StartRefusal.SOURCES_REFUSED, "lib");
        assertThat(did)
                .as("the others keep their entries")
                .containsExactly("place", "checks", "make", "checked [READY, SUBMODULE]");
        assertThat(steps).last().extracting(StartStep::state).isEqualTo(StartStep.State.FAILED);
        assertThat(steps).last().extracting(StartStep::directory).isEqualTo("lib");
    }

    @Test
    void aSourceWhoseAddingIsCalledOffIsCanceledInTheStepLog() {
        // Harm: a start a person called off is searched for a fault.
        calledOff =
                new IllegalStateException(
                        "stopped",
                        org.fuin.porelo.core.process.CommandException.cancelled(
                                org.fuin.porelo.core.process.Command.of("echo", "marker"), ""));
        final List<String> lines = new ArrayList<>();
        final StartSteps logged = new StartSteps(steps::add);
        logged.logged(() -> "porelo-shop_t");

        try (org.fuin.porelo.core.process.StepLog.Installed _ =
                org.fuin.porelo.core.process.StepLog.install(
                        org.fuin.porelo.core.process.StepLog.of("porelo", lines::add))) {
            org.assertj.core.api.Assertions.assertThatThrownBy(
                            () -> run(read(asked(), false), logged))
                    .isSameAs(calledOff);
        }

        assertThat(lines).hasSize(4);
        assertThat(lines.get(1)).contains(" step=1 ").contains(" start-checkout end result=ok ");
        assertThat(lines.get(3))
                .contains(" step=2 ")
                .contains(" start-checkout end result=canceled ");
        assertThat(steps).last().extracting(StartStep::state).isEqualTo(StartStep.State.FAILED);
    }

    @Test
    void aDryRunChecksAndMakesNothing() {
        refused(run(read(asked(), true)), StartRefusal.WRONG_USE, "--dry-run");
        assertThat(did).containsExactly("place", "checks");
    }

    private StepOutcome<ProjectRead> run(final ProjectRead read) {
        return run(read, new StartSteps(steps::add));
    }

    private StepOutcome<ProjectRead> run(final ProjectRead read, final StartSteps to) {
        return new CheckoutMaking(new Ports(), to)
                .run(
                        read,
                        new StartNotices() {
                            @Override
                            public void notice(final Notice notice) {
                                // What is said is not judged here.
                            }

                            @Override
                            public void ended(final StartResult result) {
                                throw new AssertionError("the step never ends the start itself");
                            }
                        });
    }

    private static NewCheckout asked() {
        return new NewCheckout(null, "both");
    }

    private static ProjectRead read(final NewCheckout checkout, final boolean dryRun) {
        return new ProjectRead(
                LaunchRequest.builder()
                        .task("t")
                        .projectFile(Path.of("/p/project.yml"))
                        .agentName("agent-a")
                        .providerName("provider-a")
                        .credentialType(null)
                        .tokenHours(5)
                        .upstream(null)
                        .noGate(false)
                        .keep(true)
                        .clearance("prompt")
                        .dryRun(dryRun)
                        .sources(
                                checkout == null
                                        ? List.of()
                                        : List.of(
                                                new ChosenSource("app", null, null),
                                                new ChosenSource("lib", null, null)))
                        .checkout(checkout)
                        .build(),
                SHOP,
                Path.of("/p/project.yml"),
                "");
    }

    private static void refused(
            final StepOutcome<ProjectRead> outcome, final StartRefusal reason, final String word) {
        assertThat(outcome).isInstanceOf(StepOutcome.Refused.class);
        final StartResult.Refused refusal = ((StepOutcome.Refused<ProjectRead>) outcome).refusal();
        assertThat(refusal.reason()).isEqualTo(reason);
        assertThat(String.join("\n", refusal.detail())).contains(word);
    }

    private static org.assertj.core.groups.Tuple row(
            final StartStep.State state, final String directory) {
        return org.assertj.core.groups.Tuple.tuple(StartStep.Step.CHECKOUT, state, directory);
    }

    private static SourceChecks.Check check(
            final String directory, final SourceChecks.Outcome outcome) {
        return new SourceChecks.Check(
                directory,
                "https://forge.example/you/" + directory + ".git",
                "main",
                outcome,
                null,
                "why",
                null,
                null,
                "",
                "");
    }

    /** What the step asks for, noted. */
    private final class Ports implements CheckoutMaking.Ports {

        @Override
        public Path place(final Project project, final NewCheckout asked) {
            did.add("place");
            if (unplaced != null) {
                throw unplaced;
            }
            return PLACE;
        }

        @Override
        public List<SourceChecks.Check> checks(
                final Project project, final String checkout, final List<ChosenSource> sources) {
            did.add("checks");
            return checks;
        }

        @Override
        public void checked(final List<SourceChecks.Check> found) {
            did.add("checked " + found.stream().map(SourceChecks.Check::outcome).toList());
        }

        @Override
        public void refused(final NewCheckouts.Refused refused) {
            did.add("refused " + refused.reason());
        }

        @Override
        public MadeCheckouts.Made make(
                final Project project,
                final Path place,
                final List<SourceChecks.Check> found,
                final SubtreeCheckout.Progress progress) {
            did.add("make");
            progress.started("app");
            progress.done("app");
            progress.started("lib");
            if (notAdded != null) {
                throw notAdded;
            }
            if (calledOff != null) {
                throw calledOff;
            }
            progress.done("lib");
            return new MadeCheckouts.Made(place.toString(), project.name(), "both");
        }

        @Override
        public void made(final MadeCheckouts.Made made) {
            did.add("made");
        }

        @Override
        public Project again(final Path projectFile) {
            did.add("again");
            return SHOP;
        }
    }
}
