package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.app.model.StartRules;
import org.fuin.porelo.core.project.ToolRelease;
import org.fuin.porelo.gate.review.Right;
import org.fuin.porelo.gate.review.TaskParts;
import org.junit.jupiter.api.Test;

class StartRulesTest {

    private static final TaskParts READS_ANOTHER =
            TaskParts.anothersWork(List.of(Right.REPLY, Right.OPEN_THREADS));

    @Test
    void aTaskAtAnothersWorkIsRefusedAddedCredentials() {
        assertThat(StartRules.broken(READS_ANOTHER, true, "prompt", false))
                .as("credentials beyond the project's lead out")
                .contains(new TaskParts.Broken("foreignWorkLeadsOut", "credentials"));
    }

    @Test
    void aTaskAtAnothersWorkIsRefusedAClearanceThatLetsABlockedConnectionThrough() {
        assertThat(StartRules.broken(READS_ANOTHER, false, "allow", false))
                .as("clearance allow")
                .contains(new TaskParts.Broken("foreignWorkLeadsOut", "clearance allow"));
        assertThat(StartRules.broken(READS_ANOTHER, false, "off", false))
                .as("clearance off")
                .contains(new TaskParts.Broken("foreignWorkLeadsOut", "clearance off"));
    }

    @Test
    void aTaskAtAnothersWorkStartsWithAClearanceThatAsksOrDenies() {
        assertThat(StartRules.broken(READS_ANOTHER, false, "prompt", false)).as("prompt").isEmpty();
        assertThat(StartRules.broken(READS_ANOTHER, false, "deny", false)).as("deny").isEmpty();
        assertThat(StartRules.broken(READS_ANOTHER, false, null, false)).as("none named").isEmpty();
    }

    @Test
    void aTaskAtItsOwnWorkKeepsItsCredentialsAndEveryClearance() {
        assertThat(StartRules.broken(TaskParts.ownWork(), true, "allow", false))
                .as("own work with added credentials and clearance allow")
                .isEmpty();
        assertThat(StartRules.broken(TaskParts.withoutGate(true, false), true, "off", false))
                .as("a task that only reads landed work, with clearance off")
                .isEmpty();
    }

    @Test
    void aRuleThePartsBreakThemselvesIsNamedBeforeTheCredentials() {
        final TaskParts pushing = TaskParts.anothersWork(List.of(Right.PUSH));

        assertThat(StartRules.broken(pushing, true, "allow", false))
                .as("another task's work with push")
                .contains(new TaskParts.Broken("foreignWorkLeadsOut", "push"));
    }

    // Harm: the right to change a pull request's code brings a way out of the machine with it.
    @Test
    void whereChangesAreTakenThePushAloneIsLet() {
        final TaskParts pushing = TaskParts.anothersWork(List.of(Right.PUSH, Right.REPLY));

        assertThat(StartRules.broken(pushing, false, "deny", true)).as("push").isEmpty();
        assertThat(StartRules.broken(pushing, true, "deny", true))
                .contains(new TaskParts.Broken("foreignWorkLeadsOut", "credentials"));
        for (final String clearance : List.of("allow", "off")) {
            assertThat(StartRules.broken(pushing, false, clearance, true))
                    .contains(
                            new TaskParts.Broken("foreignWorkLeadsOut", "clearance " + clearance));
        }
        assertThat(
                        StartRules.broken(
                                new TaskParts(
                                        TaskParts.Workspace.FOREIGN,
                                        List.of(),
                                        true,
                                        Set.of(Right.PUSH),
                                        false),
                                false,
                                null,
                                true))
                .contains(new TaskParts.Broken("foreignWorkLeadsOut", "projectServices"));
        assertThat(
                        StartRules.broken(
                                pushing.granted(Map.of("tool-a", ToolRelease.NOTHING)),
                                false,
                                null,
                                true))
                .contains(new TaskParts.Broken("foreignWorkLeadsOut", "toolGrants"));
        assertThat(
                        StartRules.broken(
                                TaskParts.anothersWork(List.of(Right.PUSH, Right.REJECT)),
                                false,
                                null,
                                true))
                .contains(new TaskParts.Broken("rejectWithPush", "push"));
        assertThat(
                        StartRules.broken(
                                new TaskParts(
                                        TaskParts.Workspace.READ_ONLY,
                                        List.of(),
                                        true,
                                        Set.of(Right.PUSH),
                                        false),
                                false,
                                null,
                                true))
                .as("a task without a gate")
                .contains(new TaskParts.Broken("pushWithoutOwnWork", "readOnly"));
    }

    @Test
    void changesAreTakenAtAPullRequestInDefaultAlone() {
        final TaskParts pushing = TaskParts.anothersWork(List.of(Right.PUSH));
        final RunPlace pullRequest =
                RunPlace.atPullRequest(pushing, "fix", "https://forge.example/you/app/pull/7");

        assertThat(StartRules.takesChanges("default", pullRequest)).isTrue();
        assertThat(StartRules.takesChanges("shop", pullRequest)).as("a named project").isFalse();
        assertThat(StartRules.takesChanges("default", new RunPlace(pushing, null, "other")))
                .as("another task's waiting push")
                .isFalse();
        assertThat(StartRules.takesChanges("default", null)).as("no place recorded").isFalse();
    }

    @Test
    void aBrokenRuleIsSaidByTheContractsErrorItsRuleAndItsDetail() {
        assertThat(StartRules.said(new TaskParts.Broken("foreignWorkLeadsOut", "clearance off")))
                .as("what a person is told")
                .isEqualTo("StartRuleBroken: foreignWorkLeadsOut (clearance off)");
    }
}
