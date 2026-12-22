package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import org.fuin.porelo.app.kernel.TaskIdentity;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.fuin.porelo.contracts.http.Caller;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/** Which task and project a call on a task's socket may name, decided over fake records. */
class TaskCallRulesTest {

    private static final String LEAD = "porelo-uc-lead";

    private static final Caller.Task CALLER = new Caller.Task("uc", LEAD);

    /** The machine's tasks as the rules read them: identities by container, parents recorded. */
    private static final class Tasks implements TaskCallRules.Tasks {
        final Map<String, TaskIdentity> identities = new HashMap<>();
        final Map<String, String> parents = new HashMap<>();

        Tasks() {
            found(LEAD, "uc", LEAD);
        }

        void found(final String name, final String project, final String container) {
            identities.put(
                    name,
                    new TaskIdentity(
                            TaskIdentity.Format.LEGACY,
                            project,
                            container.substring(container.lastIndexOf('-') + 1),
                            container,
                            "a".repeat(64)));
        }

        @Override
        public TaskIdentities.Result lookup(final String task, final @Nullable String project) {
            final TaskIdentity identity = identities.get(task);
            if (identity == null) {
                return new TaskIdentities.Refused(TaskIdentities.Reason.MISSING, task);
            }
            if (project != null && !project.equals(identity.project())) {
                return new TaskIdentities.Refused(TaskIdentities.Reason.PROJECT_MISMATCH, task);
            }
            return new TaskIdentities.Found(identity);
        }

        @Override
        public @Nullable String parentOf(final String container) {
            return parents.get(container);
        }
    }

    private final Tasks tasks = new Tasks();

    private final TaskCallRules rules = new TaskCallRules(tasks);

    @Test
    void aTaskMayNameItselfOrItsOwnChildAndAStopOnlyItsChild() {
        // Harm: a task read or stopped work that is not its own.
        tasks.found("porelo-uc-child", "uc", "porelo-uc-child");
        tasks.parents.put("porelo-uc-child", LEAD);

        assertThat(rules.own(CALLER, LEAD, true)).as("itself").isNull();
        assertThat(rules.own(CALLER, "porelo-uc-child", true)).as("its child").isNull();
        assertThat(rules.own(CALLER, "porelo-uc-child", false)).as("a stop of its child").isNull();
        assertThat(rules.own(CALLER, LEAD, false))
                .as("a stop of itself")
                .isEqualTo(new TaskCallRefusal.NotItsOwn(LEAD, ""));
    }

    @Test
    void anotherTasksChildOrATaskWithoutParentIsNotItsOwnNamingItsParent() {
        tasks.found("porelo-uc-theirs", "uc", "porelo-uc-theirs");
        tasks.parents.put("porelo-uc-theirs", "porelo-uc-other");
        tasks.found("porelo-uc-persons", "uc", "porelo-uc-persons");

        assertThat(rules.own(CALLER, "porelo-uc-theirs", true))
                .isEqualTo(new TaskCallRefusal.NotItsOwn("porelo-uc-theirs", "porelo-uc-other"));
        assertThat(rules.own(CALLER, "porelo-uc-persons", true))
                .isEqualTo(new TaskCallRefusal.NotItsOwn("porelo-uc-persons", ""));
    }

    @Test
    void noTaskAnotherProjectsOrOneNamedByAnotherSpellingIsNotItsOwnNamingNoParent() {
        // Harm: an optional task left out read every mailbox or the machine's reach; a forged
        // parent lent another project's task; a logical name passed for its container.
        tasks.found("porelo-other-work", "other", "porelo-other-work");
        tasks.parents.put("porelo-other-work", LEAD);
        tasks.found("work", "uc", "porelo-uc_work");
        tasks.parents.put("porelo-uc_work", LEAD);

        for (final String named : List.of("", " ", "porelo-other-work", "work", "../escape")) {
            assertThat(rules.own(CALLER, named, true))
                    .as("'%s'", named)
                    .isEqualTo(new TaskCallRefusal.NotItsOwn(named, ""));
        }
    }

    @Test
    void aCallerWhoseOwnIdentityDoesNotReadNamesNoTaskAsItsOwn() {
        tasks.identities.remove(LEAD);

        assertThat(rules.own(CALLER, LEAD, true))
                .isEqualTo(new TaskCallRefusal.NotItsOwn(LEAD, ""));
    }

    @Test
    void aProjectIsTheCallersOnlyAsSpelledAndAReadingHeldWholeNamesNone() {
        // Harm: a read held to the caller's project reached another, or one spelled alike.
        final Map<String, TaskCallRefusal.@Nullable ProjectNotItsOwn> asked = new HashMap<>();
        for (final String project : List.of("uc", "other", "", " uc", "UC")) {
            asked.put(project, TaskCallRules.ownProject(CALLER, project));
        }

        for (final Entry<String, TaskCallRefusal.@Nullable ProjectNotItsOwn> each :
                asked.entrySet()) {
            assertThat(each.getValue())
                    .as("'%s'", each.getKey())
                    .isEqualTo(
                            "uc".equals(each.getKey())
                                    ? null
                                    : new TaskCallRefusal.ProjectNotItsOwn(each.getKey(), "uc"));
        }
        assertThat(TaskCallRules.heldWhole(CALLER))
                .isEqualTo(new TaskCallRefusal.ProjectNotItsOwn("", "uc"));
    }

    @Test
    void theScopeReadsAFieldOfAnotherTypeAsNoneAndNeverRefuses() {
        final Map<String, Object> fields = new HashMap<>();
        fields.put("task", 7);
        fields.put("project", List.of());
        fields.put("repository", 7);
        fields.put("name", " lead ");

        final TaskCallScope scope = TaskCallScope.from(fields);

        assertThat(scope.task()).isEmpty();
        assertThat(scope.project()).isEmpty();
        assertThat(scope.repository()).as("as the gate's address reads it").isNull();
        assertThat(scope.name()).as("never stripped").isEqualTo(" lead ");
        assertThat(TaskCallScope.from(Map.of()))
                .isEqualTo(new TaskCallScope("", "", "", "", "", null, null, ""));
    }
}
