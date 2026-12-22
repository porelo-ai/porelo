package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.contracts.http.Caller;
import org.fuin.porelo.gate.GateException;
import org.fuin.porelo.gate.review.Right;
import org.fuin.porelo.gate.review.TaskParts;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/** The gate's reading methods held to the caller's own push, decided over a fake gate. */
class TaskPushPlaceTest {

    private static final Caller.Task CALLER = new Caller.Task("uc", "porelo-uc-lead");

    private static final String MINE = "a".repeat(40);

    private static final String THEIRS = "b".repeat(40);

    private static final String BASE = "c".repeat(40);

    private static final TaskParts OWN =
            new TaskParts(TaskParts.Workspace.OWN, List.of(), true, Set.of(Right.PUSH), false);

    private static final RunPlace LEAD = new RunPlace(OWN, null, "lead");

    /** A gate that answers what the test sets and counts what it was asked. */
    private static final class Gate implements TaskPushPlace.Gate {
        final Map<String, String> waiting = new HashMap<>();
        final Map<String, String> bases = new HashMap<>();
        final Set<String> history = new java.util.HashSet<>();
        final List<String> asked = new ArrayList<>();
        int opened;

        @Override
        public @Nullable String waiting(final String name) {
            asked.add("waiting " + name);
            return waiting.get(name);
        }

        @Override
        public String namedBase(final String against) {
            asked.add("base " + against);
            final String base = bases.get(against);
            if (base == null) {
                throw new GateException("no such base");
            }
            return base;
        }

        @Override
        public boolean contains(final String head, final String base) {
            asked.add("contains " + base);
            return history.contains(base);
        }
    }

    private final Gate gate = new Gate();

    private TaskPushPlace.Answer admit(
            final String method, final @Nullable RunPlace place, final Map<String, Object> call) {
        return TaskPushPlace.admit(
                method,
                place,
                TaskCallScope.from(call),
                () -> {
                    gate.opened++;
                    return gate;
                });
    }

    private static TaskPushPlace.Refused refused(final TaskCallRefusal refusal) {
        return new TaskPushPlace.Refused(refusal);
    }

    @Test
    void thePlaceIsTheRecordedGatePushOfTheRepositoryTheCallNames() {
        assertThat(TaskPushPlace.place(CALLER, LEAD, null)).as("none named").isEqualTo(LEAD);
        assertThat(TaskPushPlace.place(CALLER, LEAD, "")).as("empty").isEqualTo(LEAD);
        assertThat(TaskPushPlace.place(CALLER, LEAD, "uc")).as("the project's own").isEqualTo(LEAD);
        assertThat(TaskPushPlace.place(CALLER, LEAD, "app")).as("another").isNull();
        assertThat(TaskPushPlace.place(CALLER, null, null)).as("no place").isNull();
        assertThat(
                        TaskPushPlace.place(
                                CALLER,
                                RunPlace.atPullRequest(
                                        OWN, "lead", "https://forge.example/acme/uc/pull/7"),
                                null))
                .as("a pull request is no gate push")
                .isNull();
    }

    @Test
    void anotherPushOrOneOfPorelosOwnRefsIsRefusedBeforeTheGateIsOpened() {
        // Harm: a task read another task's waiting work, or diffed against its refs.
        gate.waiting.put("other", THEIRS);

        assertThat(admit("Review", LEAD, Map.of("name", "other")))
                .isEqualTo(refused(new TaskCallRefusal.NoSuchPush()));
        assertThat(admit("Review", null, Map.of("name", "lead")))
                .isEqualTo(refused(new TaskCallRefusal.NoSuchPush()));
        assertThat(admit("ReviewPage", LEAD, Map.of("name", 7)))
                .isEqualTo(refused(new TaskCallRefusal.NoSuchPush()));
        for (final String ref :
                List.of("refs/porelo/incoming/other", "porelo/landed/x", " a/porelo/b")) {
            assertThat(admit("Review", LEAD, Map.of("name", "lead", "against", ref)))
                    .as(ref)
                    .isEqualTo(refused(new TaskCallRefusal.AgainstRefused()));
        }
        assertThat(gate.opened).as("the gate is never opened").isZero();
    }

    @Test
    void aPushThatDoesNotWaitOrMovedPastItsPinIsNoSuchPush() {
        assertThat(admit("Review", LEAD, Map.of("name", "lead")))
                .isEqualTo(refused(new TaskCallRefusal.NoSuchPush()));
        gate.waiting.put("lead", THEIRS);
        final RunPlace pinned = LEAD.pinnedTo(new RunPlace.Pin(MINE, null, null, "a".repeat(12)));

        assertThat(admit("Review", pinned, Map.of("name", "lead")))
                .isEqualTo(refused(new TaskCallRefusal.NoSuchPush()));
    }

    @Test
    void aPageNamesTheCommitWaitingAndABaseOfItsHistoryAsIs() {
        // Harm: pages of a commit nobody checked, or against another task's commit.
        gate.waiting.put("lead", MINE);
        gate.history.add(BASE);
        final Map<String, Object> page = new HashMap<>(Map.of("name", "lead", "commit", THEIRS));

        assertThat(admit("ReviewPage", LEAD, page))
                .isEqualTo(refused(new TaskCallRefusal.NoSuchPush()));
        page.put("commit", " " + MINE + " ");
        page.put("against", THEIRS);
        assertThat(admit("ReviewPage", LEAD, page))
                .isEqualTo(refused(new TaskCallRefusal.AgainstRefused()));
        page.put("against", BASE);
        assertThat(admit("ReviewPage", LEAD, page))
                .as("a page reads the base it names, a commit already")
                .isEqualTo(new TaskPushPlace.AtPush("lead", MINE, null));
        assertThat(gate.asked)
                .as("a page's base is never resolved")
                .noneMatch(a -> a.startsWith("base"));
    }

    @Test
    void aReviewIsHandedTheBaseItsRuleResolvedAndCheckedOnce() {
        // Harm: a branch moved between the check and the read compared with an unchecked commit.
        gate.waiting.put("lead", MINE);
        gate.bases.put("main", BASE);
        gate.bases.put("theirs", THEIRS);
        gate.history.add(BASE);

        assertThat(admit("Review", LEAD, Map.of("name", "lead", "against", "main")))
                .isEqualTo(new TaskPushPlace.AtPush("lead", MINE, BASE));
        assertThat(gate.asked).filteredOn(a -> a.startsWith("base")).containsExactly("base main");
        assertThat(admit("Review", LEAD, Map.of("name", "lead", "against", "theirs")))
                .isEqualTo(refused(new TaskCallRefusal.AgainstRefused()));
        assertThat(admit("Review", LEAD, Map.of("name", "lead", "against", "gone")))
                .isEqualTo(refused(new TaskCallRefusal.AgainstRefused()));
        assertThat(admit("Review", LEAD, Map.of("name", "lead", "against", " ")))
                .as("a blank base is none")
                .isEqualTo(new TaskPushPlace.AtPush("lead", MINE, null));
    }
}
