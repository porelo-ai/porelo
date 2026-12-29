package org.fuin.porelo.app.messaging;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.fuin.porelo.app.kernel.TaskIdentity;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.mailbox.MessageFile;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.base.JsonException;
import org.fuin.porelo.core.project.Mail;
import org.fuin.porelo.gate.review.ProfileRefused;

/**
 * Decides which transport carries an accepted message, and queues it for that one.
 *
 * <p><strong>The filter never learns this.</strong> Resolving a peer name to a transport is policy,
 * and policy stays where the peer table is - which is the same reason a container never sees an
 * address. The filter writes what it accepted into one directory; this reads the peer out of the
 * message and moves it into that transport's queue.
 */
public final class MessageDispatch {

    /** Written beside a queued message: where its transport has to deliver it. */
    public static final String DESTINATION_SUFFIX = ".to";

    /**
     * What one pass did.
     *
     * @param queued Message file name to the transport it was queued for.
     * @param held Messages that reached no queue, with why.
     * @param peers Message file name to the peer it was queued for.
     * @param refused Replies to the review it refused for good, with why; their sender was answered
     *     already.
     */
    public record Outcome(
            Map<String, String> queued,
            List<MessageDelivery.Held> held,
            Map<String, String> peers,
            List<MessageDelivery.Held> refused) {}

    /**
     * Beside a message in {@code accepted/}: a person released it, so no mode or hold keeps it
     * back.
     */
    public static final String RELEASED_SUFFIX = ".released";

    /** The host's record of which task a mailbox belongs to. */
    @FunctionalInterface
    public interface Tasks {

        /**
         * Returns the task a mailbox belongs to.
         *
         * @param container The mailbox's own name, the task's container.
         * @return The task as this machine recorded it, or {@code null} when no task of this
         *     machine owns it.
         */
        @org.jspecify.annotations.Nullable
        TaskIdentity of(String container);
    }

    private final ReviewReplies replies;

    private final ReviewerComments comments;

    private final Tasks tasks;

    private final Readers readers;

    /**
     * Whether the task a mailbox belongs to reads another task's work, by the parts its start
     * recorded: its messages go to its review alone. The machine's answer is {@link
     * ReadingTasks#readsAnothersWork}.
     *
     * <p>A stand-in answers fixed tasks.
     */
    @FunctionalInterface
    public interface Readers {

        /** No task reads another task's work: said where that is known, never assumed. */
        Readers NONE = container -> false;

        /** Knows nothing of the tasks: every sender is taken as one that reads another's work. */
        Readers UNTOLD = container -> true;

        /**
         * Whether a task reads another task's work.
         *
         * @param container The mailbox's own name, the task's container.
         * @return True for such a task, and for one whose record does not read.
         */
        boolean readsAnothersWork(String container);
    }

    /**
     * Constructor for a dispatch not told which tasks read another task's work: fail closed, every
     * sender is taken as one, whose messages go to its review alone.
     *
     * @param replies Takes a task's reply to a review thread at its own gate push.
     * @param comments Takes a run's submission of comments and replies.
     * @param tasks Which task each mailbox belongs to.
     */
    public MessageDispatch(
            final ReviewReplies replies, final ReviewerComments comments, final Tasks tasks) {
        this(replies, comments, tasks, Readers.UNTOLD);
    }

    /**
     * Constructor.
     *
     * @param replies Takes a task's reply to a review thread at its own gate push.
     * @param comments Takes a run's submission of comments and replies.
     * @param tasks Which task each mailbox belongs to.
     * @param readers Which tasks read another task's work, whose messages go to their review only.
     */
    public MessageDispatch(
            final ReviewReplies replies,
            final ReviewerComments comments,
            final Tasks tasks,
            final Readers readers) {
        this.replies = replies;
        this.comments = comments;
        this.tasks = tasks;
        this.readers = java.util.Objects.requireNonNull(readers, "readers");
    }

    /**
     * Queues every accepted message whose peer a person has not held.
     *
     * @param mailbox The task's mailbox.
     * @param mail The project's peers.
     * @param moderation What a person decided about each of them.
     * @return What was queued and what was held.
     * @throws IOException Reading or moving failed.
     */
    public Outcome dispatch(final Mailbox mailbox, final Mail mail, final Moderation moderation)
            throws IOException {
        return dispatch(mailbox, mail, moderation, null);
    }

    /**
     * Queues every accepted message whose peer a person has not held and whose budget holds.
     *
     * @param mailbox The task's mailbox.
     * @param mail The project's peers.
     * @param moderation What a person decided about each of them.
     * @param budget How much this task and a peer may say to each other, or {@code null} for no
     *     limit.
     * @return What was queued and what was held.
     * @throws IOException Reading or moving failed.
     */
    public Outcome dispatch(
            final Mailbox mailbox,
            final Mail mail,
            final Moderation moderation,
            final @org.jspecify.annotations.Nullable MessageBudget budget)
            throws IOException {
        final Map<String, String> queued = new LinkedHashMap<>();
        final Map<String, String> addressedTo = new LinkedHashMap<>();
        final Map<String, Integer> queuedNow = new LinkedHashMap<>();
        final List<MessageDelivery.Held> held = new ArrayList<>();
        final List<MessageDelivery.Held> refused = new ArrayList<>();
        // Asked once a pass, before any message is routed: the answer is the task's, not a
        // message's.
        final boolean reader = readers.readsAnothersWork(mailbox.root().getFileName().toString());
        for (final Path message : accepted(mailbox.accepted())) {
            final String name = message.getFileName().toString();
            final @org.jspecify.annotations.Nullable Object parsed;
            try {
                parsed = Json.parse(Files.readString(message, StandardCharsets.UTF_8));
            } catch (final JsonException ex) {
                // One message no reader here takes must not stop every later one of the mailbox.
                reject(mailbox, message, name, UNREADABLE, refused);
                continue;
            }
            final List<String> addressed = addressees(parsed);
            if (!roomRouted(parsed)) {
                // Only Porelo writes the host's route, and there is no direct chat: sent on, it
                // would read as the room's talk.
                reject(mailbox, message, name, UNKNOWN_VIA, refused);
                continue;
            }
            if (reader && !List.of(Mail.REVIEW).equals(addressed)) {
                // Before a hold, a moderation or a budget: nothing of it waits to be sent later.
                refuseForGood(mailbox, message, name, READER_REFUSED, refused);
                continue;
            }
            if (addressed.size() != 1) {
                hold(mailbox, message, name);
                held.add(
                        new MessageDelivery.Held(
                                name,
                                addressed.isEmpty()
                                        ? "it addresses nobody: metadata.to is missing or empty"
                                        // Fan-out is a copy per peer and a receipt per copy.
                                        // Refusing it plainly is better than delivering to the
                                        // first name and saying nothing about the rest.
                                        : "it addresses "
                                                + addressed.size()
                                                + " peers, and sending to more than one is not built"));
                continue;
            }
            // No signature beside it in accepted/, the host's side: its task has no certified key.
            final boolean unsigned =
                    !Files.isRegularFile(
                            mailbox.accepted().resolve(name + ".sig"),
                            java.nio.file.LinkOption.NOFOLLOW_LINKS);
            // Before the peer lookup: the review is no peer, and no project can make it one.
            if (Mail.REVIEW.equals(addressed.get(0))) {
                review(mailbox, message, name, unsigned, held, refused);
                continue;
            }
            if (unsigned
                    && !Files.isRegularFile(mailbox.accepted().resolve(name + RELEASED_SUFFIX))) {
                // Fail closed: only a submission goes on unsigned, unless a person released it.
                hold(mailbox, message, name);
                held.add(new MessageDelivery.Held(name, UNSIGNED));
                continue;
            }
            final Mail.Peer peer = mail.peer(addressed.get(0));
            if (peer == null) {
                hold(mailbox, message, name);
                held.add(
                        new MessageDelivery.Held(
                                name, "this project may not address '" + addressed.get(0) + "'"));
                continue;
            }
            // Last, and after the peer is known to exist: a person's decision is about a peer, and
            // "held" is a different answer from "this project may not address that name".
            final Path released = mailbox.accepted().resolve(name + RELEASED_SUFFIX);
            final Moderation.Waiting decision = moderation.waiting(addressed.get(0));
            final String waiting =
                    Files.isRegularFile(released) && !moderation.refuses(addressed.get(0))
                            ? ""
                            : decision.reason();
            if (!waiting.isEmpty()) {
                final String cause =
                        MessageRead.filterFound(mailbox, MessageFile.id(message))
                                ? "filter"
                                : decision.cause();
                hold(mailbox, message, name);
                held.add(new MessageDelivery.Held(name, waiting, "", "", cause));
                continue;
            }
            // And what the filter flagged, though it let it through because it only reports: only
            // that waits for a person, whatever the peer's mode (the operator in walk 10,
            // 2026-10-04). Held until a person releases it.
            final String flagged =
                    Files.isRegularFile(released)
                            ? ""
                            : MessageLookup.heldBack(mailbox, MessageFile.id(message));
            if (!flagged.isEmpty()) {
                final String cause =
                        MessageRead.filterFound(mailbox, MessageFile.id(message)) ? "filter" : "";
                hold(mailbox, message, name);
                held.add(new MessageDelivery.Held(name, flagged, "", "", cause));
                continue;
            }
            final String full =
                    budget == null
                            ? ""
                            : budget.outbound(
                                    addressed.get(0), queuedNow.getOrDefault(addressed.get(0), 0));
            if (!full.isEmpty()) {
                hold(mailbox, message, name);
                held.add(new MessageDelivery.Held(name, full));
                continue;
            }
            final Path active = mailbox.queueActive(peer.transport());
            // Never the mailbox again, if its task was removed during the pass.
            mailbox.ensure(active);
            // The destination is written down here rather than resolved again at send time: the
            // peer table can change between the two, and a message must go where it was addressed
            // when it was accepted.
            Files.writeString(
                    active.resolve(name + DESTINATION_SUFFIX),
                    peer.destination(),
                    StandardCharsets.UTF_8);
            move(mailbox.accepted().resolve(name + ".sig"), active.resolve(name + ".sig"));
            Files.move(message, active.resolve(name), StandardCopyOption.ATOMIC_MOVE);
            Files.deleteIfExists(released);
            queued.put(name, peer.transport());
            addressedTo.put(name, peer.name());
            queuedNow.merge(peer.name(), 1, Integer::sum);
        }
        return new Outcome(queued, held, addressedTo, refused);
    }

    /**
     * Hands a task's reply or a run's submission to the review, as the task whose mailbox it came
     * through.
     *
     * <p>The message chooses the thread; nothing in it chooses the task. Its {@code metadata.from}
     * is the task's own word and is never read here: the review is told the task as the host's own
     * record gives the mailbox, its project and recorded container with its name, so a reply or a
     * submission can only ever speak for the task that wrote it.
     */
    private void review(
            final Mailbox mailbox,
            final Path message,
            final String name,
            final boolean unsigned,
            final List<MessageDelivery.Held> held,
            final List<MessageDelivery.Held> refused)
            throws IOException {
        final Path released = mailbox.accepted().resolve(name + RELEASED_SUFFIX);
        // What the filter flagged waits for a person, as any message does.
        final String flagged =
                Files.isRegularFile(released)
                        ? ""
                        : MessageLookup.heldBack(mailbox, MessageFile.id(message));
        if (!flagged.isEmpty()) {
            final String cause =
                    MessageRead.filterFound(mailbox, MessageFile.id(message)) ? "filter" : "";
            hold(mailbox, message, name);
            held.add(new MessageDelivery.Held(name, flagged, "", "", cause));
            return;
        }
        final Object parsed;
        try {
            // Exact numbers, so a submission's lines reach the review as the task wrote them.
            parsed = Json.parseExact(Files.readString(message, StandardCharsets.UTF_8));
        } catch (final JsonException ex) {
            Files.deleteIfExists(released);
            reject(mailbox, message, name, UNREADABLE, refused);
            return;
        }
        final boolean submission = Submission.claims(parsed);
        // An unsigned reply goes to the review as a submission does, marked so: at a push waiting
        // at the gate it is kept at once, toward a pull request it waits for the owner account.
        final boolean unsignedReply =
                unsigned && !submission && Reply.of(parsed).refusal().isEmpty();
        if (unsigned && !submission && !unsignedReply && !Files.isRegularFile(released)) {
            // Neither a submission nor a reply: unsigned, it waits for a person.
            hold(mailbox, message, name);
            held.add(new MessageDelivery.Held(name, UNSIGNED));
            return;
        }
        final TaskIdentity task = tasks.of(mailbox.root().getFileName().toString());
        final String why =
                submission
                        ? submit(parsed, task, unsigned)
                        : unsignedReply ? replyHeld(parsed, task) : reply(parsed, task);
        Files.deleteIfExists(released);
        if (why.isEmpty()) {
            // Kept by the review, which holds it from now on. The message first: a crash between
            // the two leaves an orphan signature, which the intake clears, never a message the
            // next dispatch takes again as unsigned.
            Files.delete(message);
            Files.deleteIfExists(mailbox.accepted().resolve(name + ".sig"));
            return;
        }
        reject(mailbox, message, name, "it was not taken by the review: " + why, refused);
    }

    /**
     * Said of an unsigned message that is no submission to the review, which waits for a person.
     */
    static final String UNSIGNED =
            "no certified key signed it, and only a submission or a reply to the review goes on"
                    + " without one";

    /**
     * Returns whether a message's bytes are a run's submission to the review: addressed to the
     * review alone, with a data part. Read as the dispatch reads it, so the intake passes on
     * unsigned exactly what the dispatch hands to the review; its shape is judged there.
     *
     * @param bytes The message, as taken.
     * @return Whether it is one.
     */
    static boolean submissionToReview(final byte[] bytes) {
        final Object parsed;
        try {
            parsed = Json.parse(new String(bytes, StandardCharsets.UTF_8));
        } catch (final JsonException ex) {
            return false;
        }
        return List.of(Mail.REVIEW).equals(addressees(parsed)) && Submission.claims(parsed);
    }

    /**
     * Returns whether a message's bytes are a task's reply to a review thread: addressed to the
     * review alone, in the shape the mailbox guide gives. Read as the dispatch reads it, so the
     * intake passes on unsigned exactly what the dispatch hands to the review's holds.
     *
     * @param bytes The message, as taken.
     * @return Whether it is one.
     */
    static boolean replyToReview(final byte[] bytes) {
        final Object parsed;
        try {
            parsed = Json.parse(new String(bytes, StandardCharsets.UTF_8));
        } catch (final JsonException ex) {
            return false;
        }
        return List.of(Mail.REVIEW).equals(addressees(parsed))
                && Reply.of(parsed).refusal().isEmpty();
    }

    /**
     * Whether a message addresses the review and nobody else: the one receiver a task that reads
     * another task's work may write to. A message no JSON reader here takes addresses nobody.
     *
     * @param bytes The message.
     * @return True for the review alone.
     */
    static boolean toReviewAlone(final byte[] bytes) {
        try {
            return List.of(Mail.REVIEW)
                    .equals(addressees(Json.parse(new String(bytes, StandardCharsets.UTF_8))));
        } catch (final JsonException ex) {
            return false;
        }
    }

    /** Said of a message of a task that reads another task's work, to anyone but its review. */
    static final String READER_REFUSED =
            ReadingTasks.SENDS_TO_REVIEW_ONLY + "; it was not sent, and nothing of it is kept";

    /** Said of a task's message that names a route other than the room's. */
    static final String UNKNOWN_VIA =
            "it names an unknown via: a message goes into the room, with \"via\": \"room\" or"
                    + " none";

    /** Whether a message, as read, names the room's route, or none. */
    private static boolean roomRouted(final @org.jspecify.annotations.Nullable Object parsed) {
        if (!(parsed instanceof Map<?, ?> document)
                || !(document.get("metadata") instanceof Map<?, ?> metadata)) {
            return true;
        }
        final Object via = metadata.get("via");
        return via == null || PersonsWords.VIA_ROOM.equals(via);
    }

    /** Said of a message no JSON reader here takes, whatever it holds. */
    static final String UNREADABLE =
            "it cannot be read as a message: its JSON is not one Porelo reads";

    /**
     * Refuses a message for good and tells its task why.
     *
     * <p>Final, so it lies with what the filter refused rather than with what a person may release:
     * the same message would be refused again.
     */
    private void reject(
            final Mailbox mailbox,
            final Path message,
            final String name,
            final String reason,
            final List<MessageDelivery.Held> refused)
            throws IOException {
        Files.deleteIfExists(mailbox.accepted().resolve(name + RELEASED_SUFFIX));
        move(mailbox.accepted().resolve(name + ".sig"), mailbox.rejected().resolve(name + ".sig"));
        final Path rejected = mailbox.rejected().resolve(name);
        Files.move(message, rejected, StandardCopyOption.REPLACE_EXISTING);
        new HostBounce().write(mailbox, rejected, reason, true);
        refused.add(new MessageDelivery.Held(name, reason));
    }

    /**
     * Refuses a message for good, tells its task why as {@link #reject} does, and keeps nothing of
     * it: no copy waits where a person could send it on.
     */
    private static void refuseForGood(
            final Mailbox mailbox,
            final Path message,
            final String name,
            final String reason,
            final List<MessageDelivery.Held> refused)
            throws IOException {
        // The answer names the message by its id, read before the message goes.
        new HostBounce().write(mailbox, message, reason, true);
        Files.deleteIfExists(mailbox.accepted().resolve(name + RELEASED_SUFFIX));
        Files.deleteIfExists(mailbox.accepted().resolve(name + ".sig"));
        Files.delete(message);
        refused.add(new MessageDelivery.Held(name, reason));
    }

    /** Hands a reply to the review; answers why it was not taken, or {@code ""}. */
    private String reply(
            final @org.jspecify.annotations.Nullable Object parsed,
            final @org.jspecify.annotations.Nullable TaskIdentity task) {
        final Reply reply = Reply.of(parsed);
        if (!reply.refusal().isEmpty()) {
            return reply.refusal();
        }
        if (task == null) {
            return NO_OWNER;
        }
        return replies.take(task, reply.thread(), reply.text()).orElse("");
    }

    /**
     * Hands an unsigned reply to the review: to a thread of the task's own push at the gate as a
     * signed reply goes, found without a run; else to its run's place as its mailbox's container,
     * the task's one name on this machine, where a pull request holds it. Answers why it was not
     * taken, or {@code ""}.
     */
    private String replyHeld(
            final @org.jspecify.annotations.Nullable Object parsed,
            final @org.jspecify.annotations.Nullable TaskIdentity task) {
        final Reply reply = Reply.of(parsed);
        if (task == null) {
            return NO_OWNER;
        }
        final Optional<String> own = replies.takeUnsigned(task, reply.thread(), reply.text());
        if (own.isPresent()) {
            return own.get();
        }
        try {
            comments.reply(task.container(), reply.thread(), reply.text(), true);
            return "";
        } catch (final ProfileRefused ex) {
            return SHOWN_RULE.matcher(ex.rule()).matches() ? ex.rule() : UNSHOWN_RULE;
        }
    }

    /**
     * Hands a submission to the review as its mailbox's container, the task's one name on this
     * machine; answers why it was not taken, or {@code ""}.
     */
    private String submit(
            final @org.jspecify.annotations.Nullable Object parsed,
            final @org.jspecify.annotations.Nullable TaskIdentity task,
            final boolean unsigned) {
        final Submission submission = Submission.of(parsed);
        if (!submission.refusal().isEmpty()) {
            return submission.refusal();
        }
        if (task == null) {
            return NO_OWNER;
        }
        try {
            comments.take(
                    task.container(),
                    Json.write(submission.document()).getBytes(StandardCharsets.UTF_8),
                    unsigned);
            return "";
        } catch (final ProfileRefused ex) {
            return SHOWN_RULE.matcher(ex.rule()).matches() ? ex.rule() : UNSHOWN_RULE;
        }
    }

    /**
     * A rule the task may be told as it is: short, plain, nothing a review wrote. Parentheses only
     * in the one form a missing right is said in, {@code RightMissing: <right> (<act>)}, whose
     * right and act are Porelo's own words.
     */
    private static final java.util.regex.Pattern SHOWN_RULE =
            java.util.regex.Pattern.compile(
                    "[A-Za-z0-9_./: -]{1,128}|RightMissing: [A-Za-z]{1,32} \\([a-z ]{1,64}\\)");

    /** Said in place of a review's rule that is not short plain text, which the task never sees. */
    static final String UNSHOWN_RULE = "the review refused it by a rule it cannot show";

    private static final String NO_OWNER =
            "no task of this machine owns the mailbox it came through";

    /**
     * A run's submission as its message carries it: {@code metadata.kind} {@code comment}, no
     * {@code metadata.thread}, and one data part whose value is the review document itself.
     *
     * @param document The document, or an empty one when refused.
     * @param refusal Why the message is no submission, or {@code ""} when it is one. Never quotes
     *     it.
     */
    record Submission(Map<?, ?> document, String refusal) {

        private static final String SHAPE =
                "a submission to the review has metadata.kind '"
                        + Reply.KIND
                        + "', no metadata.thread and exactly one part, a data part holding its"
                        + " review document";

        /** Whether a message to the review means to be a submission: any of its parts is data. */
        static boolean claims(final @org.jspecify.annotations.Nullable Object parsed) {
            return parsed instanceof Map<?, ?> document
                    && document.get("parts") instanceof List<?> parts
                    && parts.stream()
                            .anyMatch(
                                    part ->
                                            part instanceof Map<?, ?> each
                                                    && each.containsKey("data"));
        }

        static Submission of(final @org.jspecify.annotations.Nullable Object parsed) {
            if (!(parsed instanceof Map<?, ?> document)
                    || !(document.get("metadata") instanceof Map<?, ?> metadata)
                    || !Reply.KIND.equals(metadata.get("kind"))
                    || metadata.containsKey("thread")
                    || !(document.get("parts") instanceof List<?> parts)
                    || parts.size() != 1
                    || !(parts.get(0) instanceof Map<?, ?> part)
                    || !(part.get("data") instanceof Map<?, ?> data)
                    || part.containsKey("text")
                    || part.containsKey("raw")
                    || part.containsKey("url")
                    || part.containsKey("file")) {
                return new Submission(Map.of(), SHAPE);
            }
            return new Submission(data, "");
        }
    }

    /**
     * A reply to a review thread as its message carries it: {@code metadata.kind} {@code comment},
     * {@code metadata.thread} and one text part.
     *
     * @param thread The thread it answers, or {@code ""} when refused.
     * @param text Its text, or {@code ""} when refused.
     * @param refusal Why the message is no reply, or {@code ""} when it is one. Never quotes it.
     */
    record Reply(String thread, String text, String refusal) {

        /** The only kind a reply has. */
        static final String KIND = "comment";

        static Reply of(final @org.jspecify.annotations.Nullable Object parsed) {
            if (!(parsed instanceof Map<?, ?> document)
                    || !(document.get("metadata") instanceof Map<?, ?> metadata)) {
                return refused("a reply to the review is a message with metadata");
            }
            if (!KIND.equals(metadata.get("kind"))) {
                return refused(
                        "a reply to the review has metadata.kind '" + KIND + "', and nothing else");
            }
            if (!(metadata.get("thread") instanceof String thread) || thread.isBlank()) {
                return refused(
                        "a reply to the review names the thread it answers in metadata.thread");
            }
            // One text part and nothing else: a task never sends the review a report, only words.
            if (!(document.get("parts") instanceof List<?> parts)
                    || parts.size() != 1
                    || !(parts.get(0) instanceof Map<?, ?> part)
                    || !(part.get("text") instanceof String text)
                    || part.containsKey("data")
                    || part.containsKey("raw")
                    || part.containsKey("url")
                    || part.containsKey("file")) {
                return refused("a reply to the review has exactly one text part and no other part");
            }
            return new Reply(thread, text, "");
        }

        private static Reply refused(final String why) {
            return new Reply("", "", why);
        }
    }

    private static List<String> addressees(final @org.jspecify.annotations.Nullable Object parsed) {
        if (!(parsed instanceof Map<?, ?> document)
                || !(document.get("metadata") instanceof Map<?, ?> metadata)) {
            return List.of();
        }
        final Object to = metadata.get("to");
        if (to instanceof String one) {
            return one.isBlank() ? List.of() : List.of(one);
        }
        if (to instanceof List<?> many) {
            return many.stream().map(String::valueOf).filter(name -> !name.isBlank()).toList();
        }
        return List.of();
    }

    private void hold(final Mailbox mailbox, final Path message, final String name)
            throws IOException {
        // Held again for another reason - a full budget, say: the release was for that once.
        Files.deleteIfExists(mailbox.accepted().resolve(name + RELEASED_SUFFIX));
        move(mailbox.accepted().resolve(name + ".sig"), mailbox.hold().resolve(name + ".sig"));
        Files.move(message, mailbox.hold().resolve(name), StandardCopyOption.REPLACE_EXISTING);
    }

    /**
     * Moves a message's signature beside it; without one, removes any at the destination, so a
     * signature there always belongs to the bytes beside it: an older message's, left under the
     * name, made an unsigned one look signed once a person released it.
     */
    private void move(final Path from, final Path to) throws IOException {
        if (Files.isRegularFile(from)) {
            Files.move(from, to, StandardCopyOption.REPLACE_EXISTING);
        } else {
            Files.deleteIfExists(to);
        }
    }

    private List<Path> accepted(final Path directory) throws IOException {
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        try (Stream<Path> entries = Files.list(directory)) {
            return entries.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".json"))
                    .sorted(Comparator.comparing(path -> path.getFileName().toString()))
                    .toList();
        }
    }
}
