package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.fuin.porelo.app.gate.HeldStandIns.PLACE;
import static org.fuin.porelo.app.gate.HeldStandIns.TASK;
import static org.fuin.porelo.app.gate.HeldStandIns.incoming;
import static org.fuin.porelo.app.gate.HeldStandIns.outgoing;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.gate.HeldStandIns;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.gate.review.Held;
import org.fuin.porelo.gate.review.HeldState;
import org.fuin.porelo.gate.review.HoldJournal;
import org.fuin.porelo.gate.review.ReviewHolds;
import org.fuin.porelo.gate.review.SenderProtection;
import org.fuin.porelo.testing.DaemonClient;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** HeldItems, DecideItem and EditItem over the daemon's socket, against a stand-in store. */
class GateHeldMethodsTest {

    @TempDir Path dir;

    private final HeldStandIns.Holds holds = new HeldStandIns.Holds();
    private @Nullable TestServer server;
    private @Nullable DaemonClient client;

    private DaemonClient serving() throws Exception {
        return serving(holds);
    }

    private DaemonClient serving(final ReviewHolds store) throws Exception {
        server =
                TestServer.of(
                        dir.resolve("h.sock"),
                        contracts ->
                                GateMethods.add(contracts, GateParts.holds(dir, store, () -> {})));
        Thread.ofVirtual().start(server);
        client = new DaemonClient(server.socket());
        return client;
    }

    @AfterEach
    void close() throws Exception {
        if (client != null) {
            client.close();
        }
        if (server != null) {
            server.close();
        }
    }

    private static Map<String, Object> call(final String... pairs) {
        final Map<String, Object> call = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            call.put(pairs[i], pairs[i + 1]);
        }
        return call;
    }

    private Map<String, Object> decide(final Held held, final String decision) {
        return call(
                "task",
                held.task(),
                "id",
                held.id(),
                "digest",
                held.digest(),
                "decision",
                decision);
    }

    @Test
    void heldItemsListsEachItemWithItsDestinationOperationCommitAndExactText() throws Exception {
        // The owner account decides on exactly what it was shown, control characters included.
        final Held out = outgoing("h1", "Keep \u001b[2J the order.", 10);
        final Held in = incoming("h2", 20);
        holds.with(out, in);

        final Map<String, Object> answer = serving().call("HeldItems", Map.of());

        assertThat(answer).as("the last page").doesNotContainKey("cursor");
        final List<?> items = (List<?>) answer.get("items");
        assertThat(items).as("both items, oldest first").hasSize(2);
        final Map<String, Object> first = fields(items.get(0));
        assertThat(first)
                .as("the outgoing comment")
                .containsEntry("id", "h1")
                .containsEntry("task", TASK)
                .containsEntry("place", PLACE)
                .containsEntry("direction", "outgoing")
                .containsEntry("destination", PLACE)
                .containsEntry("operation", "comment")
                .containsEntry("path", "src/Shop.java")
                .containsEntry("side", "new")
                .containsEntry("suggestion", "orders.sort();\n")
                .containsEntry("commit", "a".repeat(40))
                .containsEntry("text", "Keep \u001b[2J the order.")
                .containsEntry("digest", out.digest())
                .containsEntry("at", "1970-01-01T00:00:10Z")
                .doesNotContainKeys("thread", "from");
        assertThat(((Number) first.get("startLine")).intValue()).as("first line").isEqualTo(3);
        assertThat(((Number) first.get("endLine")).intValue()).as("last line").isEqualTo(5);
        assertThat(((Number) first.get("run")).intValue()).as("run").isEqualTo(1);
        final Map<String, Object> second = fields(items.get(1));
        assertThat(second)
                .as("the incoming reply")
                .containsEntry("direction", "incoming")
                .containsEntry("destination", "task " + TASK)
                .containsEntry("operation", "reply")
                .containsEntry("thread", "1834527690")
                .containsEntry("from", "octocat")
                .doesNotContainKeys("path", "side", "startLine", "endLine", "suggestion");
    }

    @Test
    void heldItemsMarksAnItemNoCertifiedKeySignedAndLeavesTheMarkOutOfEveryOther()
            throws Exception {
        holds.with(
                org.fuin.porelo.app.gate.HeldStandIns.unsigned(
                        outgoing("h1", "Keep the order.", 10)),
                outgoing("h2", "ok", 20),
                incoming("h3", 30));

        final Map<String, Object> answer = serving().call("HeldItems", Map.of());

        final List<?> items = (List<?>) answer.get("items");
        assertThat(fields(items.get(0))).as("the unsigned item").containsEntry("mark", "unsigned");
        assertThat(fields(items.get(1))).as("the signed item").doesNotContainKey("mark");
        assertThat(fields(items.get(2))).as("the incoming item").doesNotContainKey("mark");
    }

    // Harm: an item of a task with less protection is released as any other.
    @Test
    @org.junit.jupiter.api.Timeout(60)
    void heldItemsSaysHowTheWritingTaskWasHeldAndNothingOfThatOnAnIncomingOne() throws Exception {
        holds.with(
                outgoing("h1", "Keep the order.", 10),
                outgoing("h2", "ok", 20)
                        .writtenUnder(new SenderProtection("standard", List.of(), false)),
                outgoing("h3", "ok", 25)
                        .writtenUnder(new SenderProtection("standard", List.of("gate"), true)),
                incoming("h4", 30));

        final List<?> items = (List<?>) serving().call("HeldItems", Map.of()).get("items");

        assertThat(fields(items.get(0)))
                .as("nothing is recorded of its task")
                .containsEntry("weaker", true)
                .doesNotContainKeys("runtime", "lacks");
        assertThat(fields(items.get(1)))
                .containsEntry("runtime", "standard")
                .containsEntry("lacks", List.of())
                .containsEntry("weaker", false);
        assertThat(fields(items.get(2)))
                .containsEntry("lacks", List.of("gate"))
                .containsEntry("weaker", true);
        assertThat(fields(items.get(3)))
                .as("a forge account's item")
                .doesNotContainKeys("runtime", "lacks", "weaker");
    }

    // Harm: an editor marks an outdated comment at lines it was not written on.
    @Test
    void heldItemsNamesTheCommitAnOutdatedCommentsLinesAreOfAndLeavesItOutOfEveryOther()
            throws Exception {
        final String original = "b".repeat(40);
        holds.with(
                org.fuin.porelo.app.gate.HeldStandIns.outdated("h1", original, 10),
                incoming("h2", 20));

        final List<?> items = (List<?>) serving().call("HeldItems", Map.of()).get("items");

        assertThat(fields(items.get(0)))
                .as("the outdated comment")
                .containsEntry("originalCommit", original);
        assertThat(fields(items.get(1)))
                .as("one whose lines are of its commit")
                .doesNotContainKey("originalCommit");
    }

    @Test
    void heldItemsPagesOldestFirstAndRefusesACursorNoPageGave() throws Exception {
        for (int i = 0; i < 30; i++) {
            holds.with(outgoing("h" + i, "Item " + i, i));
        }
        final DaemonClient client = serving();
        final String method = "HeldItems";

        final Map<String, Object> first = client.call(method, call("task", TASK));
        final List<Object> ids = new ArrayList<>();
        ((List<?>) first.get("items")).forEach(item -> ids.add(((Map<?, ?>) item).get("id")));
        final Map<String, Object> second =
                client.call(method, call("task", TASK, "cursor", (String) first.get("cursor")));
        ((List<?>) second.get("items")).forEach(item -> ids.add(((Map<?, ?>) item).get("id")));

        assertThat(ids)
                .as("every item once, oldest first")
                .containsExactlyElementsOf(
                        java.util.stream.IntStream.range(0, 30).mapToObj(i -> "h" + i).toList());
        assertThat(second).as("the last page").doesNotContainKey("cursor");
        assertThat(holds.listed).as("the task asked for").containsOnly(TASK);
        assertThatThrownBy(() -> client.call(method, call("cursor", "7.0123456789abcdef")))
                .as("a cursor no page gave")
                .isInstanceOfSatisfying(
                        ContractException.class,
                        ex -> assertThat(ex.error()).as("the error").isEqualTo("CursorRefused"));
    }

    @Test
    void aCursorIsRefusedOnceAnEarlierItemWasDecided() throws Exception {
        for (int i = 0; i < 30; i++) {
            holds.with(outgoing("h" + i, "Item " + i, i));
        }
        final DaemonClient client = serving();
        final String method = "HeldItems";
        final String cursor = (String) client.call(method, call("task", TASK)).get("cursor");
        final Held third = holds.items.get("h3");

        client.call("DecideItem", decide(third, "release"));

        assertThatThrownBy(() -> client.call(method, call("task", TASK, "cursor", cursor)))
                .as("the cursor after a decision among the items before it")
                .isInstanceOfSatisfying(
                        ContractException.class,
                        ex -> assertThat(ex.error()).as("the error").isEqualTo("CursorRefused"));
    }

    @Test
    void aCursorOfOneTasksListingIsRefusedForAnotherTaskAndForEveryTask() throws Exception {
        final String other = "porelo-uc_shop-3";
        for (int i = 0; i < 30; i++) {
            holds.with(outgoing("a" + i, "Item " + i, i));
        }
        for (int i = 0; i < 30; i++) {
            holds.with(outgoing(other, "b" + i, "Item " + i, 100 + i));
        }
        final DaemonClient client = serving();
        final String method = "HeldItems";
        final String cursor = (String) client.call(method, call("task", TASK)).get("cursor");

        for (final Map<String, Object> asked :
                List.of(call("task", other, "cursor", cursor), call("cursor", cursor))) {
            assertThatThrownBy(() -> client.call(method, asked))
                    .as("task %s's cursor in %s", TASK, asked)
                    .isInstanceOfSatisfying(
                            ContractException.class,
                            ex ->
                                    assertThat(ex.error())
                                            .as("the error")
                                            .isEqualTo("CursorRefused"));
        }
    }

    @Test
    void everyTasksHeldItemsAreListedAndATaskWhoseJournalCannotBeReadIsNamed() throws Exception {
        final Path root = dir.resolve("holds");
        final HoldJournal journal = new HoldJournal(root);
        final String broken = "porelo-uc_shop-3";
        final Held healthy = HeldStandIns.heldIn(journal, TASK);
        HeldStandIns.heldIn(journal, broken);
        java.nio.file.Files.writeString(root.resolve(broken).resolve("holds"), "not json\n");

        final Map<String, Object> answer = serving(journal).call("HeldItems", Map.of());

        final List<?> items = (List<?>) answer.get("items");
        assertThat(items).as("the readable task's item").hasSize(1);
        assertThat(fields(items.getFirst())).as("that item").containsEntry("id", healthy.id());
        assertThat(answer.get("unreadable"))
                .as("the task whose journal cannot be read")
                .isEqualTo(List.of(broken));
    }

    @Test
    void eachRefusedDecisionIsAnsweredByItsOwnNameWithTheItemsId() throws Exception {
        final Held fresh = outgoing("h1", "Keep the order.", 1);
        final Held decided = outgoing("h2", "Keep it.", 2);
        final Held lapsed = outgoing("h3", "Late.", 3).in(HeldState.LAPSED, null, null);
        holds.with(fresh, decided, lapsed);
        final DaemonClient client = serving();
        final String method = "DecideItem";
        client.call(method, decide(decided, "release"));

        final Map<String, Map<String, Object>> calls = new LinkedHashMap<>();
        calls.put("NoSuchItem", decide(outgoing("h9", "Gone.", 9), "release"));
        final Map<String, Object> changed = decide(fresh, "release");
        changed.put("digest", "0".repeat(64));
        calls.put("DigestChanged", changed);
        calls.put("AlreadyDecided", decide(decided, "refuse"));
        calls.put("Lapsed", decide(lapsed, "release"));
        for (final Map.Entry<String, Map<String, Object>> each : calls.entrySet()) {
            assertThatThrownBy(() -> client.call(method, each.getValue()))
                    .as(each.getKey())
                    .isInstanceOfSatisfying(
                            ContractException.class,
                            ex -> {
                                assertThat(ex.error()).as("the error").isEqualTo(each.getKey());
                                assertThat(ex.parameters())
                                        .as("names the item")
                                        .containsEntry("id", each.getValue().get("id"));
                            });
        }
        assertThat(holds.decided)
                .as("only the one decision that fit")
                .containsExactly(TASK + " h2 RELEASE");
    }

    @Test
    void aDecisionThatDoesNotFitTheItemOrIsNoneIsAnInvalidParameter() throws Exception {
        final Held in = incoming("h1", 1);
        holds.with(in);
        final DaemonClient client = serving();
        final String method = "DecideItem";

        for (final String decision : List.of("release", "approve")) {
            assertThatThrownBy(() -> client.call(method, decide(in, decision)))
                    .as(decision + " on an incoming item")
                    .isInstanceOfSatisfying(
                            ContractException.class,
                            ex -> {
                                assertThat(ex.error())
                                        .as("the error")
                                        .isEqualTo("InvalidParameter");
                                assertThat(ex.parameters())
                                        .as("names the decision")
                                        .containsEntry("parameter", "decision");
                            });
        }
        client.call(method, decide(in, "pass"));
        assertThat(holds.decided).as("pass fits").containsExactly(TASK + " h1 PASS");
    }

    @Test
    void aReleaseThroughTheCommandLineAndOneThroughTheSocketReachTheSameStore() throws Exception {
        final Held one = outgoing("h1", "Keep the order.", 1);
        final Held two = outgoing("h2", "Keep it.", 2);
        holds.with(one, two);
        serving().call("DecideItem", decide(one, "release"));

        final HeldStandIns.Ran ran =
                HeldStandIns.decide(holds, TASK, "h2", "release", "--digest", two.digest());

        assertThat(ran.code()).as(ran.err()).isZero();
        assertThat(ran.out()).as("nothing said on success").isEmpty();
        assertThat(holds.decided)
                .as("both decisions in the one store")
                .containsExactly(TASK + " h1 RELEASE", TASK + " h2 RELEASE");
    }

    @Test
    void aReleaseIsHandedOnToBeSentAndARefusalIsNot() throws Exception {
        final Held one = outgoing("h1", "Keep the order.", 1);
        final Held two = outgoing("h2", "Keep it.", 2);
        holds.with(one, two);
        final List<String> sent = new java.util.concurrent.CopyOnWriteArrayList<>();
        final java.util.concurrent.CountDownLatch passed =
                new java.util.concurrent.CountDownLatch(1);
        server =
                TestServer.of(
                        dir.resolve("h.sock"),
                        contracts ->
                                GateMethods.add(
                                        contracts,
                                        GateParts.holds(
                                                dir,
                                                holds,
                                                () -> {
                                                    sent.add("pass");
                                                    passed.countDown();
                                                })));
        Thread.ofVirtual().start(server);
        client = new DaemonClient(server.socket());

        client.call("DecideItem", decide(one, "refuse"));
        assertThat(sent).as("nothing sent after a refusal").isEmpty();
        client.call("DecideItem", decide(two, "release"));

        assertThat(passed.await(10, java.util.concurrent.TimeUnit.SECONDS))
                .as("a pass ran after the answer")
                .isTrue();
        assertThat(sent).as("one sending pass after the release").containsExactly("pass");
    }

    /** A reply or a refusal, compared as a client sees either. */
    private record Outcome(@Nullable String error, Map<String, Object> fields) {}

    private static Outcome outcome(
            final DaemonClient client, final String method, final Map<String, Object> fields) {
        try {
            return new Outcome(null, client.call(method, fields));
        } catch (org.fuin.porelo.contracts.http.CallFailedException ex) {
            throw new java.io.UncheckedIOException(ex);
        } catch (ContractException ex) {
            return new Outcome(ex.error(), new LinkedHashMap<>(ex.parameters()));
        }
    }

    private static Map<String, Object> with(
            final Map<String, Object> call, final String name, final @Nullable Object value) {
        final Map<String, Object> changed = new LinkedHashMap<>(call);
        if (value == null) {
            changed.remove(name);
        } else {
            changed.put(name, value);
        }
        return changed;
    }

    private static Outcome invalid(final String parameter) {
        return new Outcome("InvalidParameter", Map.of("parameter", parameter));
    }

    // Harm: a malformed task or cursor lists another task's items, or names another field.
    @Test
    void heldItemsRefusesAMalformedTaskFirstAndReadsAnEmptyOneAsEveryTask() throws Exception {
        holds.with(outgoing("h1", "Keep the order.", 1));
        final DaemonClient client = serving();

        final Outcome every = outcome(client, "HeldItems", Map.of());
        assertThat(every.error()).isNull();
        assertThat(outcome(client, "HeldItems", Map.of("task", ""))).isEqualTo(every);
        assertThat(outcome(client, "HeldItems", Map.of("cursor", ""))).isEqualTo(every);
        assertThat(outcome(client, "HeldItems", Map.of("task", 5))).isEqualTo(invalid("task"));
        assertThat(outcome(client, "HeldItems", Map.of("task", "no task")))
                .isEqualTo(invalid("task"));
        assertThat(outcome(client, "HeldItems", Map.of("cursor", 5))).isEqualTo(invalid("cursor"));
        assertThat(outcome(client, "HeldItems", Map.of("task", TASK, "cursor", List.of())))
                .isEqualTo(invalid("cursor"));
        assertThat(outcome(client, "HeldItems", Map.of("task", 5, "cursor", 5)))
                .as("the task before the cursor")
                .isEqualTo(invalid("task"));
    }

    // Harm: a task's journal that cannot be read goes unsaid, or a malformed call is read past
    // it.
    @Test
    void aTaskWhoseJournalCannotBeReadIsSaidAndAMalformedCursorRefusedBeforeIt() throws Exception {
        final Path root = dir.resolve("holds");
        final HoldJournal journal = new HoldJournal(root);
        final String broken = "porelo-uc_shop-3";
        HeldStandIns.heldIn(journal, broken);
        java.nio.file.Files.writeString(root.resolve(broken).resolve("holds"), "not json\n");
        final DaemonClient client = serving(journal);

        final Outcome unreadable = outcome(client, "HeldItems", Map.of("task", broken));
        assertThat(unreadable.error()).as("the journal's failure").isNotNull();
        assertThat(unreadable.error()).isNotEqualTo(invalid("cursor").error());
        // The call is read before any journal is.
        assertThat(outcome(client, "HeldItems", Map.of("task", broken, "cursor", 5)))
                .isEqualTo(invalid("cursor"));
    }

    // Harm: a malformed decision decides something, or names another field than the first.
    @Test
    void decideItemRefusesItsMalformedFieldsInOrder() throws Exception {
        final Held one = outgoing("h1", "Keep the order.", 1);
        holds.with(one);
        final DaemonClient client = serving();
        final Map<String, Object> asked = decide(one, "refuse");

        assertThat(outcome(client, "DecideItem", with(asked, "task", 5)))
                .isEqualTo(invalid("task"));
        assertThat(outcome(client, "DecideItem", with(asked, "task", null)))
                .isEqualTo(invalid("task"));
        assertThat(outcome(client, "DecideItem", with(asked, "task", "no task")))
                .isEqualTo(invalid("task"));
        assertThat(outcome(client, "DecideItem", with(asked, "decision", 5)))
                .isEqualTo(invalid("decision"));
        assertThat(outcome(client, "DecideItem", with(asked, "decision", null)))
                .isEqualTo(invalid("decision"));
        assertThat(outcome(client, "DecideItem", with(asked, "decision", "Release")))
                .isEqualTo(invalid("decision"));
        assertThat(
                        outcome(
                                client,
                                "DecideItem",
                                with(with(asked, "task", 5), "decision", "approve")))
                .as("the task before the decision")
                .isEqualTo(invalid("task"));
        assertThat(outcome(client, "DecideItem", with(asked, "id", 5)))
                .as("an id of another type")
                .isEqualTo(invalid("id"));
        assertThat(outcome(client, "DecideItem", with(asked, "id", "")))
                .as("an empty id names none")
                .isEqualTo(new Outcome("NoSuchItem", Map.of("id", "")));
        assertThat(outcome(client, "DecideItem", with(asked, "digest", 5)))
                .as("a digest of another type")
                .isEqualTo(invalid("digest"));
        assertThat(holds.decided).as("nothing decided").isEmpty();
        assertThat(outcome(client, "DecideItem", asked)).isEqualTo(new Outcome(null, Map.of()));
    }

    private static Map<String, Object> edit(final Held held, final String text) {
        return call("task", held.task(), "id", held.id(), "digest", held.digest(), "text", text);
    }

    // Harm: the person's words are not the ones released, or an earlier digest releases them.
    @Test
    void editItemAnswersTheChangedItemMarkedEditedAndOnlyItsNewDigestReleasesIt() throws Exception {
        final HoldJournal journal = new HoldJournal(dir.resolve("holds"));
        final Held held = HeldStandIns.heldIn(journal, TASK);
        final DaemonClient client = serving(journal);

        final Map<String, Object> item =
                fields(client.call("EditItem", edit(held, "Because of the order.")).get("item"));

        final Held kept = journal.find(TASK, held.id()).orElseThrow();
        assertThat(kept.digest()).as("the new digest").isNotEqualTo(held.digest());
        assertThat(item)
                .as("the changed item")
                .containsEntry("id", held.id())
                .containsEntry("text", "Because of the order.")
                .containsEntry("thread", "t-1")
                .containsEntry("digest", kept.digest())
                .containsEntry("edited", true);
        final List<?> listed = (List<?>) client.call("HeldItems", Map.of()).get("items");
        assertThat(fields(listed.getFirst())).as("the same item listed").isEqualTo(item);
        assertThat(outcome(client, "DecideItem", decide(held, "release")))
                .as("a release naming the digest from before the change")
                .isEqualTo(new Outcome("DigestChanged", Map.of("id", held.id())));
        assertThat(outcome(client, "DecideItem", decide(kept, "release")).error())
                .as("a release naming the new one")
                .isNull();
    }

    // Harm: a client shows a comment the forge refused as one nobody has decided yet.
    @Test
    void anItemThatDidNotArriveIsListedWithWhyAndAnUndecidedOneWithout() throws Exception {
        holds.with(
                outgoing("h1", "One.", 1)
                        .in(
                                org.fuin.porelo.gate.review.HeldState.NOT_DELIVERED,
                                "NotInProfile",
                                null),
                outgoing("h2", "Two.", 2)
                        .in(org.fuin.porelo.gate.review.HeldState.OUTCOME_UNKNOWN, null, null),
                outgoing("h3", "Three.", 3));

        final List<?> items = (List<?>) serving().call("HeldItems", Map.of()).get("items");

        assertThat(items)
                .as("why each did not arrive")
                .extracting(item -> fields(item).get("undelivered"))
                .containsExactly(
                        Map.of("outcome", "refused", "reason", "NotInProfile"),
                        Map.of("outcome", "unknown"),
                        null);
    }

    @Test
    void anItemNobodyChangedIsListedWithoutTheEditedMark() throws Exception {
        holds.with(outgoing("h1", "Keep the order.", 1));

        final List<?> items = (List<?>) serving().call("HeldItems", Map.of()).get("items");

        assertThat(fields(items.getFirst())).as("the item").doesNotContainKey("edited");
    }

    // Harm: a refused change changes the item, or its refusal repeats the text.
    @Test
    void eachRefusedEditIsAnsweredByItsOwnNameAndChangesNothing() throws Exception {
        final HoldJournal journal = new HoldJournal(dir.resolve("holds"));
        final Held held = HeldStandIns.heldIn(journal, TASK);
        final DaemonClient client = serving(journal);
        final Map<String, Object> asked = edit(held, "marker");

        assertThat(outcome(client, "EditItem", with(asked, "id", "h-none")))
                .isEqualTo(new Outcome("NoSuchItem", Map.of("id", "h-none")));
        assertThat(outcome(client, "EditItem", with(asked, "digest", "0".repeat(64))))
                .isEqualTo(new Outcome("DigestChanged", Map.of("id", held.id())));
        final Outcome refused = outcome(client, "EditItem", with(asked, "text", "marker \u202e"));
        assertThat(refused.error()).as("a format character").isEqualTo("TextRefused");
        assertThat(refused.fields().toString())
                .as("the rule, never the text")
                .contains("format character")
                .doesNotContain("marker");
        assertThat(outcome(client, "EditItem", with(asked, "text", "x".repeat(8193))).error())
                .as("a text past 8 KiB")
                .isEqualTo("TooLarge");
        assertThat(journal.find(TASK, held.id())).as("the item").contains(held);

        client.call("DecideItem", decide(held, "refuse"));
        assertThat(outcome(client, "EditItem", asked))
                .isEqualTo(new Outcome("AlreadyDecided", Map.of("id", held.id())));
    }

    @Test
    void editItemRefusesItsMalformedFieldsTheTaskFirst() throws Exception {
        final HoldJournal journal = new HoldJournal(dir.resolve("holds"));
        final Held held = HeldStandIns.heldIn(journal, TASK);
        final DaemonClient client = serving(journal);
        final Map<String, Object> asked = edit(held, "marker");

        assertThat(outcome(client, "EditItem", with(with(asked, "text", 5), "task", "no task")))
                .as("the task before the text")
                .isEqualTo(invalid("task"));
        for (final String member : List.of("task", "id", "digest", "text")) {
            assertThat(outcome(client, "EditItem", with(asked, member, 5)))
                    .as("%s of another type", member)
                    .isEqualTo(invalid(member));
            assertThat(outcome(client, "EditItem", with(asked, member, null)))
                    .as("%s left out", member)
                    .isEqualTo(invalid(member));
        }
        assertThat(journal.find(TASK, held.id())).as("the item").contains(held);
    }

    /** An answer's object, its keys as text, so it can be asserted by name. */
    private static Map<String, Object> fields(final Object value) {
        final Map<String, Object> fields = new java.util.LinkedHashMap<>();
        ((Map<?, ?>) value).forEach((key, each) -> fields.put(String.valueOf(key), each));
        return fields;
    }
}
