package org.fuin.porelo.core.hardening;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.hardening.AccessList.Entry;
import org.fuin.porelo.core.hardening.AccessList.Tag;
import org.junit.jupiter.api.Test;

/** Harm: a person's directory is left open to somebody it was closed to, during a task or after. */
class AccessChangeTest {

    private static final long AGENT = 101000;

    private static final long SECOND = 102000;

    private static final long COLLEAGUE = 1005;

    private static final AccessList PRIVATE =
            AccessList.of(PosixFilePermissions.fromString("rwx------"));

    /** A colleague may read and write by its entry, and only read by the mask. */
    private static final AccessList MASKED =
            new AccessList(
                    List.of(
                            new Entry(Tag.OWNER, 0, 7),
                            new Entry(Tag.USER, COLLEAGUE, 6),
                            new Entry(Tag.OWNING_GROUP, 0, 7),
                            new Entry(Tag.MASK, 0, 4),
                            new Entry(Tag.OTHERS, 0, 0)));

    private static int effective(final AccessList list, final Tag tag, final long id) {
        return list.effective(Objects.requireNonNull(list.entry(tag, id)));
    }

    private static AccessList list(final AccessChange.Changed changed) {
        return Objects.requireNonNull(changed.list());
    }

    @Test
    void theTasksUserGetsAllRightsAndNobodyElseAny() {
        final AccessList now = list(AccessChange.NOTHING.granting(PRIVATE, List.of(AGENT)));

        assertThat(effective(now, Tag.USER, AGENT)).as("the task's user").isEqualTo(7);
        assertThat(effective(now, Tag.OWNING_GROUP, 0)).as("the owning group").isZero();
        assertThat(effective(now, Tag.OTHERS, 0)).as("everybody else").isZero();
    }

    @Test
    void theRaisedMaskGivesNoOtherEntryMoreThanItHad() {
        final AccessList now = list(AccessChange.NOTHING.granting(MASKED, List.of(AGENT)));

        assertThat(effective(now, Tag.USER, AGENT)).as("the task's user").isEqualTo(7);
        assertThat(effective(now, Tag.USER, COLLEAGUE)).as("a colleague").isEqualTo(4);
        assertThat(effective(now, Tag.OWNING_GROUP, 0)).as("the owning group").isEqualTo(4);
    }

    @Test
    void undoingLeavesTheListAsItWas() {
        for (final AccessList before : List.of(PRIVATE, MASKED)) {
            final AccessChange.Changed changed =
                    AccessChange.NOTHING.granting(before, List.of(AGENT));

            assertThat(changed.change().undone(changed.list()))
                    .as("the list after the undo")
                    .isEqualTo(before);
        }
    }

    @Test
    void anEntryThePersonHadMadeForTheSameNumberStays() {
        final AccessList before =
                PRIVATE.with(new Entry(Tag.USER, AGENT, 5)).with(new Entry(Tag.MASK, 0, 7));

        final AccessChange.Changed changed = AccessChange.NOTHING.granting(before, List.of(AGENT));

        assertThat(changed.change().undone(changed.list()))
                .as("the person's own entry, with its own rights")
                .isEqualTo(before);
    }

    @Test
    void whatThePersonChangedMeanwhileStays() {
        final AccessChange.Changed changed = AccessChange.NOTHING.granting(PRIVATE, List.of(AGENT));
        final Entry added = new Entry(Tag.USER, COLLEAGUE, 5);

        final AccessList after =
                Objects.requireNonNull(changed.change().undone(list(changed).with(added)));

        assertThat(after.entry(Tag.USER, AGENT)).as("the task's user").isNull();
        assertThat(after.entry(Tag.USER, COLLEAGUE)).as("the entry added since").isEqualTo(added);
        assertThat(effective(after, Tag.USER, COLLEAGUE)).as("its rights").isEqualTo(5);
    }

    @Test
    void anUndoAfterACrashBeforeTheChangeTakesNothingAway() {
        for (final AccessList before : List.of(PRIVATE, MASKED)) {
            assertThat(
                            AccessChange.NOTHING
                                    .granting(before, List.of(AGENT))
                                    .change()
                                    .undone(before))
                    .as("a list that was never changed")
                    .isEqualTo(before);
        }
    }

    @Test
    void oneTaskThatGoesLeavesTheOthersRights() {
        final AccessChange.Changed one = AccessChange.NOTHING.granting(MASKED, List.of(AGENT));
        final AccessChange.Changed both = one.change().granting(one.list(), List.of(SECOND));

        final AccessChange.Changed left = both.change().takingBack(both.list(), AGENT);

        assertThat(list(left).entry(Tag.USER, AGENT)).as("the task that went").isNull();
        assertThat(effective(list(left), Tag.USER, SECOND)).as("the task that stays").isEqualTo(7);
        assertThat(left.change().undone(left.list())).as("after both").isEqualTo(MASKED);
    }

    @Test
    void anInheritedListIsMadeForPersonAndTaskAloneAndGoesWithTheLast() {
        final AccessChange.Changed made =
                AccessChange.NOTHING.granting(null, List.of(1000L, AGENT));

        assertThat(effective(list(made), Tag.USER, 1000)).as("the person").isEqualTo(7);
        assertThat(effective(list(made), Tag.USER, AGENT)).as("the task's user").isEqualTo(7);
        assertThat(effective(list(made), Tag.OWNING_GROUP, 0)).as("a group").isZero();
        assertThat(effective(list(made), Tag.OTHERS, 0)).as("everybody else").isZero();
        assertThat(made.change().undone(made.list())).as("the list Porelo made").isNull();
    }

    @Test
    void whatIsKeptReadsBackAsItWas() throws IOException {
        final AccessChange change =
                AccessChange.NOTHING.granting(MASKED, List.of(AGENT, SECOND)).change();

        assertThat(AccessChange.read(Json.parse(Json.write(change.asMap()))))
                .as("the change after a restart")
                .isEqualTo(change);
    }

    @Test
    void aRecordThatDoesNotReadIsNeverTakenForNoChange() {
        // Taken for none, the entries Porelo added would stay for good.
        assertThatThrownBy(() -> AccessChange.read(Map.of("made", false)))
                .isInstanceOf(IOException.class);
        assertThatThrownBy(() -> AccessChange.read(null)).isInstanceOf(IOException.class);
    }
}
