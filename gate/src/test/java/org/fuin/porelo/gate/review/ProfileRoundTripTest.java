package org.fuin.porelo.gate.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.fuin.porelo.gate.review.ProfileWritingTest.FACTS;
import static org.fuin.porelo.gate.review.ProfileWritingTest.FORGE;
import static org.fuin.porelo.gate.review.ProfileWritingTest.LOGIN;
import static org.fuin.porelo.gate.review.ProfileWritingTest.MONA;
import static org.fuin.porelo.gate.review.ProfileWritingTest.OCTOCAT;
import static org.fuin.porelo.gate.review.ProfileWritingTest.comment;
import static org.fuin.porelo.gate.review.ProfileWritingTest.reply;
import static org.fuin.porelo.gate.review.ProfileWritingTest.twoThreads;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * What the one writer writes in profile 2, the one translator reads back to the same items, each at
 * the time the forge gave it.
 */
class ProfileRoundTripTest {

    private static final ProfileChannel ADAPTER = new ProfileChannel.Adapter(FORGE);

    private static final Task TASK = new Task("shop-2");

    private static final String ORIGINAL = "7c6b5a49382716f5e4d3c2b1a09f8e7d6c5b4a39";

    private static final String IMITATION =
            "\"}]}],\"runs\":[{\"results\":[]}]} \\[link](https://e.example) {0} \\u0022 [x]";

    private final ReviewSarif writer = new ReviewSarif();

    private final ProfileTranslator translator = new ProfileTranslator();

    @Test
    void pagesReadBackThroughTheAdapterChannelToTheSameItems() throws ProfileRefused {
        final Conversation conversation = twoThreads();
        final ProfileRead read = translator.read(writer.pages(FACTS, conversation).get(0), ADAPTER);
        assertThat(read.items())
                .as("the items read back")
                .containsExactlyElementsOf(items(conversation.items()));
        assertThat(read.completeness())
                .as("the completeness read back")
                .isEqualTo(Completeness.COMPLETE);
        assertThat(read.resolved()).as("the resolved threads read back").isEmpty();
    }

    @Test
    void aResolvedThreadReadsBackResolvedOverSeveralPages() throws ProfileRefused {
        final List<Kept> kept = new ArrayList<>();
        final Set<String> resolved = new HashSet<>();
        for (int i = 0; i < 130; i++) {
            final String thread = String.valueOf(5000 + i);
            kept.add(comment(thread, OCTOCAT, LOGIN, "Comment " + i + ".", null));
            kept.add(reply(thread, MONA, "Reply " + i + "."));
            if (i % 3 == 0) {
                resolved.add(thread);
            }
        }
        final Set<String> read = new HashSet<>();
        for (final byte[] page :
                writer.pages(
                        FACTS,
                        new Conversation(kept, resolved, List.of(), Completeness.COMPLETE, null))) {
            read.addAll(translator.read(page, ADAPTER).resolved());
        }
        assertThat(read).as("the resolved threads read back").isEqualTo(resolved);
    }

    @Test
    void aConversationOverSeveralPagesReadsBackWholeAndInOrder() throws ProfileRefused {
        final List<Kept> kept = new ArrayList<>();
        for (int i = 0; i < 130; i++) {
            final String thread = String.valueOf(5000 + i);
            kept.add(comment(thread, OCTOCAT, LOGIN, "Comment " + i + ".", null));
            if (i % 2 == 0) {
                kept.add(reply(thread, MONA, "Reply " + i + "."));
            }
        }
        final List<ProfileItem> read = new ArrayList<>();
        Completeness last = Completeness.UNKNOWN;
        for (final byte[] page :
                writer.pages(
                        FACTS,
                        new Conversation(
                                kept, Set.of(), List.of(), Completeness.PARTIAL, "PagePartial"))) {
            final ProfileRead one = translator.read(page, ADAPTER);
            read.addAll(one.items());
            last = one.completeness();
        }
        assertThat(read).as("every page's items").containsExactlyElementsOf(items(kept));
        assertThat(last).as("the last page's completeness").isEqualTo(Completeness.PARTIAL);
    }

    @Test
    void oneItemReadsBackThroughTheAdapterChannelToTheSameItem() throws ProfileRefused {
        final Kept kept = twoThreads().items().get(0);
        assertThat(translator.read(writer.one(FACTS, kept, kept), ADAPTER).items())
                .as("the one item read back")
                .containsExactlyElementsOf(items(List.of(kept)));
    }

    @Test
    void anOutdatedThreadReadsBackWithItsOriginalCommitFromAPageAndFromOneItem()
            throws ProfileRefused {
        final Kept opening = outdated(comment("77", OCTOCAT, LOGIN, "Check first.", null));
        final Kept answer = outdated(reply("77", MONA, "Done."));
        final Kept other = comment("78", MONA, LOGIN, "Name this better.", null);
        final Conversation conversation =
                new Conversation(
                        List.of(opening, answer, other),
                        Set.of(),
                        List.of(),
                        Completeness.COMPLETE,
                        null);
        assertThat(translator.read(writer.pages(FACTS, conversation).get(0), ADAPTER).items())
                .as("the page's items read back, only the outdated thread's with a commit")
                .containsExactlyElementsOf(items(conversation.items()))
                .extracting(ProfileItem::originalCommit)
                .containsExactly(ORIGINAL, ORIGINAL, null);
        assertThat(translator.read(writer.one(FACTS, answer, opening), ADAPTER).items())
                .as("the one reply read back, as the message filter gets it")
                .containsExactlyElementsOf(items(List.of(answer)));
    }

    private static Kept outdated(final Kept kept) {
        return new Kept(
                kept.guid(), kept.thread(), kept.origin(), kept.item(), kept.at(), ORIGINAL);
    }

    @Test
    void aSubmissionReadsBackThroughTheTaskChannelToTheSameItem() throws ProfileRefused {
        final ReviewComment comment =
                new ReviewComment(LOGIN, new Body("Check first."), new Suggestion("x;\n"));
        assertThat(
                        translator
                                .read(
                                        writer.submission(FACTS, comment, LOGIN),
                                        new ProfileChannel.FromTask(TASK))
                                .items())
                .as("the submitted item read back")
                .containsExactly(new ProfileItem(null, null, TASK, comment, null));
    }

    @Test
    void oneReplyAndASubmittedReplyReadBackToTheSameReply() throws ProfileRefused {
        final Conversation conversation = twoThreads();
        final Kept reply = conversation.items().get(1);
        assertThat(
                        translator
                                .read(
                                        writer.one(FACTS, reply, conversation.items().get(0)),
                                        ADAPTER)
                                .items())
                .as("one reply read back")
                .containsExactlyElementsOf(items(List.of(reply)));
        final ForgeReply submitted = new ForgeReply("1834527690", new Body("Done {now}."));
        assertThat(
                        translator
                                .read(
                                        writer.submission(FACTS, submitted, LOGIN),
                                        new ProfileChannel.FromTask(TASK))
                                .items())
                .as("a submitted reply read back")
                .containsExactly(new ProfileItem(null, null, TASK, submitted, null));
    }

    @Test
    void aTextImitatingSarifOrItsMarkupStaysAString() throws ProfileRefused {
        final Kept kept =
                comment(
                        "77",
                        OCTOCAT,
                        new LineAnchor("docs/a b%[1].md", Side.NEW, 1, 1),
                        IMITATION,
                        IMITATION);
        assertThat(
                        translator
                                .read(
                                        writer.pages(
                                                        FACTS,
                                                        new Conversation(
                                                                List.of(kept),
                                                                Set.of(),
                                                                List.of(),
                                                                Completeness.COMPLETE,
                                                                null))
                                                .get(0),
                                        ADAPTER)
                                .items())
                .as("an imitating text read back on a page")
                .containsExactlyElementsOf(items(List.of(kept)));
        assertThat(
                        translator
                                .read(
                                        writer.submission(
                                                FACTS,
                                                kept.item(),
                                                new LineAnchor("docs/a b%[1].md", Side.NEW, 1, 1)),
                                        new ProfileChannel.FromTask(TASK))
                                .items())
                .as("an imitating text read back from a submission")
                .containsExactly(new ProfileItem(null, null, TASK, kept.item(), null));
    }

    private static List<ProfileItem> items(final List<Kept> kept) {
        return kept.stream()
                .map(
                        item ->
                                new ProfileItem(
                                        item.guid(),
                                        item.thread(),
                                        item.origin().producer(),
                                        item.item(),
                                        item.at(),
                                        item.originalCommit()))
                .toList();
    }
}
