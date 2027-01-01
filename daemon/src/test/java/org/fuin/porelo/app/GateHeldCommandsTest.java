package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.fuin.porelo.app.gate.HeldStandIns.PLACE;
import static org.fuin.porelo.app.gate.HeldStandIns.TASK;
import static org.fuin.porelo.app.gate.HeldStandIns.incoming;
import static org.fuin.porelo.app.gate.HeldStandIns.outgoing;

import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.gate.HeldStandIns;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.gate.review.Body;
import org.fuin.porelo.gate.review.Held;
import org.fuin.porelo.gate.review.HoldJournal;
import org.fuin.porelo.gate.review.ReviewItem;
import org.fuin.porelo.gate.review.WriteOutcome;
import org.junit.jupiter.api.Test;

/** {@code porelo gate held} and {@code porelo gate decide}, over a stand-in store. */
class GateHeldCommandsTest {

    private final HeldStandIns.Holds holds = new HeldStandIns.Holds();

    @Test
    void theHeldItemsAreShownWithEveryLineOfTheirTextEscapedAndAnIncomingOneByItsForgeAccount() {
        // Printed raw, an erase sequence would hide the very text the owner account decides on.
        final Held out = outgoing("h1", "Keep \u001b[2J the order.\nheld h9 forged", 1);
        holds.with(out, incoming("h2", 2));

        final HeldStandIns.Ran ran = HeldStandIns.held(holds);

        assertThat(ran.code()).as(ran.err()).isZero();
        assertThat(ran.out())
                .as("the items")
                .doesNotContain("\u001b")
                .contains("h1", "h2", TASK, PLACE, "a".repeat(40), out.digest())
                .contains("outgoing comment", "src/Shop.java  new 3-5", "suggests")
                .contains("incoming reply", "forge account octocat", "task " + TASK)
                .contains("\n    held h9 forged\n");
    }

    @Test
    void anItemNoCertifiedKeySignedShowsTheWordUnsignedOnItsLineAndItsMarkInJson() {
        // The owner account decides on a review knowing no certified key of its task signed it.
        holds.with(
                HeldStandIns.unsigned(outgoing("h1", "Keep the order.", 1)),
                outgoing("h2", "ok", 2));

        final HeldStandIns.Ran text = HeldStandIns.held(holds);
        final HeldStandIns.Ran json = HeldStandIns.held(holds, "--json");

        assertThat(text.code()).as(text.err()).isZero();
        assertThat(text.out().lines().filter(line -> line.startsWith("h")).toList())
                .as("each item's own line")
                .satisfiesExactly(
                        line -> assertThat(line).as("the unsigned item").contains("  unsigned  "),
                        line -> assertThat(line).as("the signed item").doesNotContain("unsigned"));
        assertThat(json.code()).as(json.err()).isZero();
        final List<?> items = (List<?>) Json.parse(json.out());
        assertThat(fields(items.get(0))).as("the unsigned item").containsEntry("mark", "unsigned");
        assertThat(fields(items.get(1))).as("the signed item").doesNotContainKey("mark");
    }

    @Test
    void aNameNoTaskOfTheMachineHasIsRefusedNeverAnsweredAsNothingHeld() {
        final HeldStandIns.Ran ran = HeldStandIns.held(holds, name -> false, "porelo-uc_gone");

        assertThat(ran.code()).as(ran.err()).isEqualTo(69);
        assertThat(ran.out()).as("no listing").doesNotContain("nothing held");
        assertThat(ran.err()).as("the name refused").contains("no task called porelo-uc_gone");
    }

    @Test
    void aKnownTaskWithNothingHeldSaysSo() {
        final HeldStandIns.Ran ran = HeldStandIns.held(holds, TASK::equals, TASK);

        assertThat(ran.code()).as(ran.err()).isZero();
        assertThat(ran.out()).as("the known task's empty listing").contains("nothing held");
    }

    @Test
    void aTasksHeldItemsAsJsonHaveTheContractsShape() {
        holds.with(outgoing("h1", "Keep the order.", 1), incoming("h2", 2));

        final HeldStandIns.Ran ran = HeldStandIns.held(holds, TASK, "--json");

        assertThat(ran.code()).as(ran.err()).isZero();
        assertThat(holds.listed).as("the task asked for").containsExactly(TASK);
        final List<?> items = (List<?>) Json.parse(ran.out());
        assertThat(items).as("both items").hasSize(2);
        assertThat(fields(items.get(0)))
                .as("a HeldItem")
                .containsOnlyKeys(
                        "id",
                        "task",
                        "place",
                        "direction",
                        "destination",
                        "operation",
                        "path",
                        "side",
                        "startLine",
                        "endLine",
                        "suggestion",
                        "commit",
                        "text",
                        "digest",
                        "at",
                        "run",
                        "weaker");
        assertThat(fields(items.get(1)))
                .as("an incoming one names its writer")
                .containsEntry("from", "octocat");
    }

    // Harm: a mark for an outdated comment stands at lines it was not written on, and nothing says
    // so.
    @Test
    void anOutdatedCommentAsJsonNamesTheCommitItsLinesAreOf() {
        final String original = "b".repeat(40);
        holds.with(HeldStandIns.outdated("h1", original, 1), incoming("h2", 2));

        final HeldStandIns.Ran ran = HeldStandIns.held(holds, TASK, "--json");

        assertThat(ran.code()).as(ran.err()).isZero();
        final List<?> items = (List<?>) Json.parse(ran.out());
        assertThat(fields(items.get(0)))
                .as("the outdated one")
                .containsEntry("originalCommit", original);
        assertThat(fields(items.get(1)))
                .as("one whose lines are of its commit")
                .doesNotContainKey("originalCommit");
    }

    @Test
    void everyTasksHeldItemsArePrintedAndEachEntryThatCannotBeReadIsNamedOnceEscaped(
            @org.junit.jupiter.api.io.TempDir final java.nio.file.Path dir) throws Exception {
        final java.nio.file.Path root = dir.resolve("holds");
        final HoldJournal journal = new HoldJournal(root);
        final String broken = "porelo-uc_shop-3";
        final Held healthy = HeldStandIns.heldIn(journal, TASK);
        HeldStandIns.heldIn(journal, broken);
        java.nio.file.Files.writeString(root.resolve(broken).resolve("holds"), "not json\n");
        java.nio.file.Files.createDirectory(root.resolve("stray\u001b[2J"));

        final HeldStandIns.Ran ran = HeldStandIns.held(journal);
        final HeldStandIns.Ran json = HeldStandIns.held(journal, "--json");

        assertThat(ran.code()).as(ran.err()).isZero();
        assertThat(ran.out()).as("the readable task's item").contains(healthy.id());
        assertThat(ran.err().lines().toList())
                .as("one line for each entry that cannot be read")
                .hasSize(2)
                .anySatisfy(line -> assertThat(line).as("the task").contains(broken))
                .anySatisfy(line -> assertThat(line).as("the stray entry").contains("stray"));
        assertThat(ran.err()).as("escaped").doesNotContain("\u001b");
        assertThat(json.code()).as(json.err()).isZero();
        assertThat((List<?>) Json.parse(json.out())).as("the readable item as JSON").hasSize(1);
        assertThat(json.err().lines().count()).as("named as JSON too").isEqualTo(2);
    }

    @Test
    void nothingListedAndAnEntryThatCannotBeReadFailsTheListing(
            @org.junit.jupiter.api.io.TempDir final java.nio.file.Path dir) throws Exception {
        final java.nio.file.Path root = dir.resolve("holds");
        final HoldJournal journal = new HoldJournal(root);
        HeldStandIns.heldIn(journal, TASK);
        java.nio.file.Files.writeString(root.resolve(TASK).resolve("holds"), "not json\n");

        final HeldStandIns.Ran ran = HeldStandIns.held(journal);

        assertThat(ran.code()).as("nothing could be listed").isEqualTo(70);
        assertThat(ran.err()).as("names the task").contains(TASK);
    }

    @Test
    void aDecisionAnswersNothingAndARefusalIsNamedWithItsExitCode() {
        final Held out = outgoing("h1", "Keep the order.", 1);
        holds.with(out);

        final HeldStandIns.Ran changed =
                HeldStandIns.decide(holds, TASK, "h1", "release", "--digest", "0".repeat(64));
        final HeldStandIns.Ran wrong =
                HeldStandIns.decide(holds, TASK, "h1", "pass", "--digest", out.digest());
        final HeldStandIns.Ran unknown =
                HeldStandIns.decide(holds, TASK, "h1", "approve", "--digest", out.digest());
        final HeldStandIns.Ran refused =
                HeldStandIns.decide(holds, TASK, "h1", "refuse", "--digest", out.digest());

        assertThat(changed.code()).as("a changed digest").isEqualTo(70);
        assertThat(changed.err()).as("named").contains("DigestChanged", "h1");
        assertThat(wrong.code()).as("pass on an outgoing item").isEqualTo(64);
        assertThat(unknown.code()).as("no decision").isEqualTo(64);
        assertThat(refused.code()).as(refused.err()).isZero();
        assertThat(refused.out()).as("nothing said on success").isEmpty();
        assertThat(holds.decided).as("only the refusal").containsExactly(TASK + " h1 REFUSE");
    }

    @Test
    void anEditTakesItsTextFromStandardInputAndShowsTheChangedItemWithItsNewDigest(
            @org.junit.jupiter.api.io.TempDir final java.nio.file.Path dir) {
        final HoldJournal journal = new HoldJournal(dir.resolve("holds"));
        final Held held = HeldStandIns.heldIn(journal, TASK);

        final HeldStandIns.Ran ran =
                HeldStandIns.edit(
                        journal, utf8("Why ä?\nSee\n"), TASK, held.id(), "--digest", held.digest());

        assertThat(ran.code()).as(ran.err()).isZero();
        final Held now = journal.find(TASK, held.id()).orElseThrow();
        assertThat(ReviewItem.text(now.item()))
                .as("the text without the input's last line feed")
                .isEqualTo(new Body("Why ä?\nSee"));
        assertThat(ran.out())
                .as("the changed item, whose digest its release names")
                .contains(held.id(), "  edited\n", now.digest(), "    Why ä?\n    See\n")
                .doesNotContain(held.digest());
        final HeldStandIns.Ran json = HeldStandIns.held(journal, "--json");
        assertThat(fields(((List<?>) Json.parse(json.out())).getFirst()))
                .as("the item listed after its edit")
                .containsEntry("edited", true)
                .containsEntry("digest", now.digest());
    }

    @Test
    void aRefusedEditNamesItsReasonNeverTheTextAndChangesNothing(
            @org.junit.jupiter.api.io.TempDir final java.nio.file.Path dir) {
        final HoldJournal journal = new HoldJournal(dir.resolve("holds"));
        final Held held = HeldStandIns.heldIn(journal, TASK);
        final byte[] good = utf8("marker");

        assertEdit(journal, held, good, "0".repeat(64), 70, "DigestChanged: " + held.id());
        assertEdit(
                journal,
                held,
                utf8("marker\u001b[2J"),
                held.digest(),
                70,
                "TextRefused: control character");
        assertEdit(journal, held, utf8("\n"), held.digest(), 70, "TextRefused: empty");
        assertEdit(
                journal,
                held,
                utf8("marker".repeat(4000)),
                held.digest(),
                70,
                "TooLarge: text 8 KiB");
        assertEdit(
                journal,
                held,
                new byte[] {'m', (byte) 0xff},
                held.digest(),
                64,
                "the text on standard input is not UTF-8");
        assertThat(journal.find(TASK, held.id())).as("the item after them all").contains(held);
    }

    @Test
    void anEditWithoutADigestIsRefused(
            @org.junit.jupiter.api.io.TempDir final java.nio.file.Path dir) {
        // Without it the person could change an item that is no longer the one they read.
        final HoldJournal journal = new HoldJournal(dir.resolve("holds"));
        final Held held = HeldStandIns.heldIn(journal, TASK);

        final HeldStandIns.Ran ran = HeldStandIns.edit(journal, utf8("marker"), TASK, held.id());

        assertThat(ran.code()).as("no digest named").isNotZero();
        assertThat(ran.err()).as("what is missing").contains("--digest");
        assertThat(journal.find(TASK, held.id())).as("the item").contains(held);
    }

    private static void assertEdit(
            final HoldJournal journal,
            final Held held,
            final byte[] input,
            final String digest,
            final int code,
            final String why) {
        final HeldStandIns.Ran ran =
                HeldStandIns.edit(journal, input, TASK, held.id(), "--digest", digest);
        assertThat(ran.code()).as(why).isEqualTo(code);
        assertThat(ran.err())
                .as("the reason, never the text")
                .isEqualTo("porelo: " + why + System.lineSeparator());
        assertThat(ran.out()).as("nothing shown").isEmpty();
    }

    private static byte[] utf8(final String text) {
        return text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    /** An answer's object, its keys as text, so it can be asserted by name. */
    private static Map<String, Object> fields(final Object value) {
        final Map<String, Object> fields = new java.util.LinkedHashMap<>();
        ((Map<?, ?>) value).forEach((key, each) -> fields.put(String.valueOf(key), each));
        return fields;
    }

    // Harm: the person takes a comment for sent that the forge refused.
    @Test
    void aReleaseTheForgeRefusedSaysWhyAndLeavesTheItemListedWithItsReason(
            @org.junit.jupiter.api.io.TempDir final java.nio.file.Path dir) {
        final HoldJournal journal = new HoldJournal(dir.resolve("holds"));
        final Held held = HeldStandIns.heldIn(journal, TASK);

        final HeldStandIns.Ran ran =
                HeldStandIns.release(
                        journal,
                        HeldStandIns.answering(journal, new WriteOutcome.Refused("NotInProfile")),
                        held);

        assertThat(ran.code()).as("exit code").isEqualTo(70);
        assertThat(ran.err())
                .as("what the person reads")
                .contains("it did not go out", "NotInProfile", "waits for your decision again");
        assertThat(HeldStandIns.held(journal).out())
                .as("the item listed again")
                .contains(held.id(), "it did not go out", "NotInProfile");
        assertThat(
                        fields(
                                ((List<?>) Json.parse(HeldStandIns.held(journal, "--json").out()))
                                        .get(0)))
                .as("the item as JSON")
                .containsEntry(
                        "undelivered", Map.of("outcome", "refused", "reason", "NotInProfile"));
    }

    @Test
    void aReleaseTheForgeRefusedForItsLinesSaysThatItsLinesAreTooMany(
            @org.junit.jupiter.api.io.TempDir final java.nio.file.Path dir) {
        final HoldJournal journal = new HoldJournal(dir.resolve("holds"));
        final Held held = HeldStandIns.heldIn(journal, TASK);
        final String said =
                "The comment spans more lines than the forge takes. Refuse it; the agent can write"
                        + " it again on fewer lines.";

        final HeldStandIns.Ran ran =
                HeldStandIns.release(
                        journal,
                        HeldStandIns.answering(
                                journal,
                                new WriteOutcome.Refused(
                                        "NotInProfile: runs[0].results[0].region")),
                        held);

        assertThat(ran.code()).as("exit code").isEqualTo(70);
        assertThat(ran.err()).contains("it did not go out", said);
        assertThat(HeldStandIns.held(journal).out()).contains(held.id(), said);
    }

    // Harm: a comment that may stand at the forge is sent a second time.
    @Test
    void aReleaseWithoutAnAnswerSaysItMayHaveGoneOutAndIsNotReleasedAgain(
            @org.junit.jupiter.api.io.TempDir final java.nio.file.Path dir) {
        final HoldJournal journal = new HoldJournal(dir.resolve("holds"));
        final Held held = HeldStandIns.heldIn(journal, TASK);

        final HeldStandIns.Ran ran =
                HeldStandIns.release(
                        journal,
                        HeldStandIns.answering(journal, new WriteOutcome.OutcomeUnknown()),
                        held);
        final HeldStandIns.Ran again = HeldStandIns.release(journal, item -> false, held);

        assertThat(ran.code()).as("exit code").isEqualTo(70);
        assertThat(ran.err()).as("what the person reads").contains("may have gone out", PLACE);
        assertThat(again.code()).as("released again").isEqualTo(70);
        assertThat(again.err()).as("why not").contains("AlreadyDecided");
        assertThat(HeldStandIns.held(journal).out()).as("listed").contains("may have gone out");
    }

    // Harm: a comment nobody sends yet is taken for one that arrived.
    @Test
    void aReleaseThatArrivedIsSilentAndOneNotSentYetSaysSo(
            @org.junit.jupiter.api.io.TempDir final java.nio.file.Path dir) {
        final HoldJournal journal = new HoldJournal(dir.resolve("holds"));
        final HeldStandIns.Ran arrived =
                HeldStandIns.release(
                        journal,
                        HeldStandIns.answering(journal, new WriteOutcome.Delivered("t-1")),
                        HeldStandIns.heldIn(journal, TASK));
        final HeldStandIns.Ran noDaemon =
                HeldStandIns.release(
                        journal, item -> false, HeldStandIns.heldIn(journal, "porelo-uc_b"));
        final HeldStandIns.Ran notTakenUp =
                HeldStandIns.release(
                        journal,
                        HeldStandIns.answering(journal, null),
                        HeldStandIns.heldIn(journal, "porelo-uc_c"));

        assertThat(arrived.code()).as(arrived.err()).isZero();
        assertThat(arrived.err()).as("one that arrived").isEmpty();
        assertThat(noDaemon.code()).as(noDaemon.err()).isZero();
        assertThat(noDaemon.err()).as("no daemon").contains("not sent yet", "start porelod");
        assertThat(notTakenUp.code()).as(notTakenUp.err()).isZero();
        assertThat(notTakenUp.err())
                .as("not taken up")
                .contains("not sent yet", "has not come to it");
    }

    // Harm: the person writes a comment again that is said to be unsent and is at the forge
    // already.
    @Test
    void aReleaseTheForgeHasNotAnsweredYetIsNeverCalledUnsent(
            @org.junit.jupiter.api.io.TempDir final java.nio.file.Path dir) {
        final HoldJournal journal = new HoldJournal(dir.resolve("holds"));

        final HeldStandIns.Ran ran =
                HeldStandIns.release(
                        journal,
                        held -> {
                            HeldStandIns.answering(journal, null).release(held);
                            journal.sending(held.task(), held.id());
                            return true;
                        },
                        HeldStandIns.heldIn(journal, TASK));

        assertThat(ran.code()).as(ran.err()).isZero();
        assertThat(ran.err())
                .as("what the person reads")
                .contains("still being sent", "may be there already")
                .doesNotContain("not sent yet", "tries again");
    }
}
