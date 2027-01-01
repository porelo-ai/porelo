package org.fuin.porelo.app.messaging;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Stream;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.mailbox.MessageFile;
import org.fuin.porelo.app.mailbox.TransportDirectory;
import org.fuin.porelo.app.model.TrustMark;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.project.Mail;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;

/**
 * One pass over a task's mailbox: everything that has to happen between an agent writing a message
 * and another agent reading it.
 *
 * <p>The order is the design and not a convenience. Nothing is queued before the filter has seen
 * it; nothing is sent before it is queued; what arrived is delivered only after its signature is
 * checked; and the filter's own answers go into the agent's inbox last, around the filter rather
 * than through it.
 *
 * <p><strong>A step that fails stops the ones after it that depend on it, and no further.</strong>
 * A filter that cannot run means nothing is dispatched or sent - but what already arrived for this
 * task is still delivered, because refusing to hand over somebody else's message is not a sensible
 * answer to our own filter being broken.
 */
public final class MessagePass {

    /**
     * What one pass did, step by step, so a person can see where it stopped.
     *
     * @param taken Messages taken out of the outbox and signed.
     * @param filtered What the filter did, or why it did not run.
     * @param dispatched What was queued, and what was held instead.
     * @param sent Per transport, what was handed over, deferred or refused.
     * @param delivered What reached the agent, and what was held on arrival.
     * @param bounced The filter's answers handed to the agent.
     * @param polled What each transport fetched, and what could not be asked.
     */
    public record Report(
            List<String> taken,
            MessageFiltering.Outcome filtered,
            MessageDispatch.Outcome dispatched,
            Map<String, TransportSend.Result> sent,
            MessageDelivery.Outcome delivered,
            List<String> bounced,
            TransportPoll.Outcome polled) {}

    private final CommandRunner runner;

    private final @Nullable Path filter;

    private final TransportDirectory transports;

    private final LimitFactors limits;

    private TransportSend.Access acting = (transport, container) -> null;

    private TransportSend.Marks marks = container -> "";

    private Function<String, @Nullable MessageSenders> senders = container -> null;

    // Until a pass is told which task a mailbox belongs to, a reply to a review is known to come
    // from no task and is refused before anything here is asked.
    private ReviewReplies replies =
            (task, thread, text) -> java.util.Optional.of("this pass takes no review replies");

    // Until a pass is told where a run's submission goes, no task has a run it could go to.
    private ReviewerComments comments = UNTOLD;

    /** Refuses every submission as the review refuses one of a task without a current run. */
    static final ReviewerComments UNTOLD =
            new ReviewerComments() {
                @Override
                public void take(final String task, final byte[] document, final boolean unsigned)
                        throws org.fuin.porelo.gate.review.ProfileRefused {
                    throw new org.fuin.porelo.gate.review.ProfileRefused("run: none for the task");
                }

                @Override
                public void reply(
                        final String task,
                        final String thread,
                        final String text,
                        final boolean unsigned)
                        throws org.fuin.porelo.gate.review.ProfileRefused {
                    throw new org.fuin.porelo.gate.review.ProfileRefused("run: none for the task");
                }
            };

    private MessageDispatch.Tasks tasks = container -> null;

    // Until a pass is told the machine's records, every sender is taken as one that reads another
    // task's work: fail closed.
    private MessageDispatch.Readers readers = MessageDispatch.Readers.UNTOLD;

    /**
     * Constructor.
     *
     * @param runner How commands are run.
     * @param filter The message filter, or {@code null} when none is installed.
     * @param transports Where the adapters are.
     * @param limits The factors of the account that runs the pass, which the filter and every
     *     transport it starts are handed.
     */
    public MessagePass(
            final CommandRunner runner,
            final @Nullable Path filter,
            final TransportDirectory transports,
            final LimitFactors limits) {
        this.runner = runner;
        this.filter = filter;
        this.transports = transports;
        this.limits = limits;
    }

    /**
     * Runs one pass.
     *
     * @param mailbox The task's mailbox.
     * @param mail The project's peers, for resolving where a message goes.
     * @param own The key the task signs what it sends with.
     * @param signers Whom an arriving message's key speaks for.
     * @param moderation What a person decided about the project's peers.
     * @return What happened.
     * @throws IOException A file could not be read or moved.
     */
    public Report run(
            final Mailbox mailbox,
            final Mail mail,
            final MessageSigners.Own own,
            final MessageDelivery.Signers signers,
            final Moderation moderation)
            throws IOException {
        // One pass at a time per mailbox, whoever runs it: the daemon's and a 'talk pass' ran over
        // one queue at once, sent a message twice, and the slower one's move failed halfway through
        // its pass.
        // Inside the mailbox, whose directory the lock never makes: a pass for a task removed
        // meanwhile made its mailbox again, and its retired name stayed taken.
        try {
            return FileLocks.holdingInside(
                    mailbox.root().resolve(PASS_LOCK),
                    () -> runHeld(mailbox, mail, own, signers, moderation));
        } catch (final java.nio.file.NoSuchFileException ex) {
            if (!mailbox.gone()) {
                throw ex;
            }
            // Removed before or during the pass: nothing more is moved, recorded or told.
            return removed();
        }
    }

    /** What a pass over a mailbox that is gone did: nothing. */
    private static Report removed() {
        return new Report(
                List.of(),
                new MessageFiltering.Outcome(false, 0, "the task was removed"),
                new MessageDispatch.Outcome(Map.of(), List.of(), Map.of(), List.of()),
                Map.of(),
                new MessageDelivery.Outcome(List.of(), List.of(), List.of()),
                List.of(),
                new TransportPoll.Outcome(Map.of(), Map.of()));
    }

    /**
     * The lock file a mailbox's passes and releases take, beside the box the task sees and never in
     * it.
     */
    static final String PASS_LOCK = ".pass.lock";

    private Report runHeld(
            final Mailbox mailbox,
            final Mail mail,
            final MessageSigners.Own own,
            final MessageDelivery.Signers signers,
            final Moderation moderation)
            throws IOException {
        final MessageRecord record =
                new MessageRecord(mailbox, senders.apply(mailbox.root().getFileName().toString()));
        // Each hold recorded with its mark as it is held, so the interface shows it held as
        // unsigned and offers the release a person decides - and a later message that makes the
        // intake fail cannot leave one held without its verdict.
        final MessageIntake intake =
                new MessageIntake(
                        own,
                        held ->
                                record.append(
                                        MessageRecord.HELD,
                                        held.message(),
                                        "",
                                        "",
                                        held.reason(),
                                        MessageRecord.OUT,
                                        held.mark(),
                                        held.cause()));
        // Asked here as the dispatch asks it: an unsigned message never reaches the dispatch.
        intake.reading(readers.readsAnothersWork(mailbox.root().getFileName().toString()));
        final List<String> taken = intake.take(mailbox);
        final List<String> unsigned = intake.takenUnsigned();
        for (final String message : taken) {
            // The role goes into the record: a person writing into a conversation has to be
            // distinguishable from the agent afterwards, and the message itself may be gone by the
            // time anybody asks.
            record.append(
                    MessageRecord.TAKEN,
                    message,
                    "",
                    "",
                    MessageFile.role(mailbox.incoming().resolve(message)),
                    "",
                    unsigned.contains(message) ? TrustMark.UNSIGNED : "");
        }
        final MessageFiltering.Outcome filtered =
                new MessageFiltering(runner, filter, limits).run(mailbox, mail.outgoingReported());

        // The sending task's mark on what leaves it, held or sent, so a line read later says it as
        // the room's line did. A verdict an earlier line kept for the message stays on the new
        // one: the live stream reads each line alone.
        final String sending = marks.of(mailbox.root().getFileName().toString());
        final MessageBudget budget = new MessageBudget(record, mail);
        MessageDispatch.Outcome dispatched =
                new MessageDispatch.Outcome(Map.of(), List.of(), Map.of(), List.of());
        final Map<String, TransportSend.Result> sent = new LinkedHashMap<>();
        if (filtered.ran()) {
            // Even after exit 2: accepted/ holds only what the filter checked and passed; one not
            // judged stays in incoming/.
            dispatched =
                    new MessageDispatch(replies, comments, tasks, readers)
                            .dispatch(mailbox, mail, moderation, budget);
            for (final Map.Entry<String, String> queued : dispatched.queued().entrySet()) {
                record.append(
                        MessageRecord.QUEUED,
                        queued.getKey(),
                        "",
                        dispatched.peers().getOrDefault(queued.getKey(), ""),
                        queued.getValue(),
                        "",
                        MessageRead.joined(record.markOf(queued.getKey()), sending));
            }
            for (final MessageDelivery.Held stuck : dispatched.held()) {
                record.append(
                        MessageRecord.HELD,
                        stuck.message(),
                        "",
                        "",
                        stuck.reason(),
                        MessageRecord.OUT,
                        MessageRead.joined(record.markOf(stuck.message()), sending),
                        stuck.cause());
                // The sender is told the moment it is held, not when somebody gets round to the
                // hold list: an agent with no answer waits forever or sends the same thing again.
                new HostBounce()
                        .write(
                                mailbox,
                                mailbox.hold().resolve(stuck.message()),
                                "it was not sent: " + stuck.reason(),
                                false);
            }
            for (final MessageDelivery.Held refused : dispatched.refused()) {
                // Answered already, where it was refused; recorded as a refusal of a transport is.
                record.append(
                        MessageRecord.HELD,
                        refused.message(),
                        "",
                        "",
                        refused.reason(),
                        MessageRecord.OUT,
                        MessageRead.joined(record.markOf(refused.message()), sending),
                        refused.cause());
            }
            final TransportSend send = new TransportSend(runner, transports, acting, marks, limits);
            // A project with no peer and no conversation asks no transport anything, whatever a
            // queue left here holds.
            final List<String> queued =
                    mail.peers().isEmpty() && mail.conversations().isEmpty()
                            ? List.of()
                            : queues(mailbox);
            for (final String transport : queued) {
                final TransportSend.Result result = send.send(mailbox, transport);
                final String waiting =
                        result.waiting().isEmpty() && !result.deferred().isEmpty()
                                ? TaskConversations.outside(mailbox)
                                : result.waiting();
                sent.put(transport, result);
                for (final String message : result.sent()) {
                    record.append(
                            MessageRecord.SENT,
                            message,
                            "",
                            "",
                            transport,
                            "",
                            MessageRead.joined(record.markOf(message), sending));
                }
                for (final String message : result.deferred()) {
                    record.append(
                            MessageRecord.DEFERRED,
                            message,
                            "",
                            "",
                            waiting.isEmpty()
                                    ? transport
                                    : transport + ": " + waiting.replaceAll("\\s+", " "),
                            "",
                            MessageRead.joined(record.markOf(message), sending));
                }
                for (final MessageDelivery.Held stuck : result.refused()) {
                    record.append(
                            MessageRecord.HELD,
                            stuck.message(),
                            "",
                            "",
                            stuck.reason(),
                            MessageRecord.OUT,
                            MessageRead.joined(record.markOf(stuck.message()), sending),
                            stuck.cause());
                    // A permanent transport failure is final, so the answer says so rather than
                    // leaving the agent to believe its message is still on its way.
                    new HostBounce()
                            .write(
                                    mailbox,
                                    mailbox.hold().resolve(stuck.message()),
                                    "it could not be delivered: " + stuck.reason(),
                                    true);
                }
            }
        }

        // Asked before anything is delivered: a transport that keeps its arrivals elsewhere has to
        // be given the chance to put them here, or the delivery below would walk past them.
        final TransportPoll.Outcome polled =
                new TransportPoll(runner, transports, limits).poll(mailbox, named(mail));
        for (final Map.Entry<String, String> failure : polled.failures().entrySet()) {
            record.append(
                    MessageRecord.HELD,
                    "",
                    "",
                    failure.getKey(),
                    "it could not be asked what arrived: " + failure.getValue(),
                    MessageRecord.IN);
        }

        // Independent of our own filter: what a peer sent is delivered whether or not this machine
        // can send anything today. What was held counts as seen as much as what was delivered: a
        // second copy of a held message is the same message.
        final java.util.Set<String> handed = record.delivered();
        final java.util.Set<String> seen = new java.util.LinkedHashSet<>(handed);
        seen.addAll(record.held());
        final MessageDelivery.Outcome delivered =
                new MessageDelivery()
                        .deliver(
                                mailbox,
                                signers,
                                seen,
                                new InboundCheck(runner, filter, mail, limits),
                                budget,
                                attestedBy(polled, mail));
        for (final MessageDelivery.Delivered one : delivered.delivered()) {
            record.append(
                    MessageRecord.DELIVERED,
                    one.message(),
                    one.id(),
                    one.peer(),
                    "",
                    "",
                    one.mark());
        }
        for (final MessageDelivery.Held stuck : delivered.held()) {
            record.append(
                    MessageRecord.HELD,
                    stuck.message(),
                    stuck.id(),
                    stuck.peer(),
                    stuck.reason(),
                    MessageRecord.IN,
                    stuck.mark(),
                    stuck.cause());
        }
        for (final MessageDelivery.Repeat repeat : delivered.duplicates()) {
            record.append(
                    MessageRecord.DUPLICATE,
                    repeat.message(),
                    repeat.id(),
                    handed.contains(repeat.id())
                            ? "it had been delivered before"
                            : "a copy of it is held already");
        }
        final List<String> bounced = new BounceDelivery().deliver(mailbox);
        return new Report(taken, filtered, dispatched, sent, delivered, bounced, polled);
    }

    /**
     * Builds the ownership check for messages this pass fetched.
     *
     * <p>Which transport brought a message decides whether it has to prove who owned it, and that
     * is known only here - the message itself does not say, and a transport's own word about it is
     * the claim that must not be trusted.
     *
     * @param polled What each transport fetched.
     * @param mail The project's peers, where an address names a Unix user.
     * @return The check, which lets through anything nobody promised anything about.
     */
    private MessageDelivery.Attested attestedBy(
            final TransportPoll.Outcome polled, final Mail mail) {
        return (mailbox, message, peer) -> {
            final String carrier = polled.arrivals().get(message.getFileName().toString());
            // Nothing fetched it in this pass means nothing was promised about it - not that
            // nothing is known. An attestation lying beside it is still read, because reading one
            // can only hold a message and never admit one. Measured on the VM on 2026-09-18: with
            // this short-circuited, a message fetched in an earlier pass reached the agent with a
            // contradicting owner file unread beside it.
            final Path adapter = carrier == null ? null : transports.find(carrier);
            final boolean attesting =
                    adapter != null
                            && TransportDescription.of(runner, adapter, limits).attestsOwner();
            return OwnerAttestation.refuse(mailbox, message, peer, mail, attesting);
        };
    }

    /**
     * Returns where the adapters are, for what runs beside the passes.
     *
     * @return The directory.
     */
    public TransportDirectory transports() {
        return transports;
    }

    /**
     * Says what a transport needs to act as the task that sends, for the passes that follow.
     *
     * @param access What a transport is given beyond the message.
     */
    public void acting(final TransportSend.Access access) {
        this.acting = access;
    }

    /**
     * Sets what this machine marks a sending task as, for the line its transport shows a person.
     *
     * @param marking Each sending task's mark.
     */
    public void marking(final TransportSend.Marks marking) {
        this.marks = marking;
    }

    /**
     * Says how sending tasks are held, for the lines the passes that follow record.
     *
     * @param machine Gives, for a mailbox by its container's name, what knows its senders.
     */
    public void holding(final Function<String, @Nullable MessageSenders> machine) {
        this.senders = machine;
    }

    /**
     * Says where a task's reply to a review thread goes, for the passes that follow.
     *
     * @param review Takes the reply.
     * @param owners Which task each mailbox belongs to, by the host's own record.
     */
    public void replying(final ReviewReplies review, final MessageDispatch.Tasks owners) {
        this.replies = review;
        this.tasks = owners;
    }

    /**
     * Says which tasks read another task's work, whose messages go to their review alone, for the
     * passes that follow.
     *
     * @param reading Which tasks they are, by the host's own record.
     */
    public void reading(final MessageDispatch.Readers reading) {
        this.readers = java.util.Objects.requireNonNull(reading, "reading");
    }

    /**
     * Says where a run's submission of comments and replies goes, for the passes that follow.
     *
     * @param review Takes the submission into the task's current run.
     */
    public void commenting(final ReviewerComments review) {
        this.comments = java.util.Objects.requireNonNull(review, "review");
    }

    /**
     * Returns what this pass marks a sending task as.
     *
     * @return Each sending task's mark; "" for every task unless {@link #marking} set it.
     */
    public TransportSend.Marks marks() {
        return marks;
    }

    /**
     * Returns the transports a mailbox's own poll asks: those a peer of its project names, less
     * those that keep a conversation, which are polled once per project beside the passes.
     *
     * @param mail The project's peers.
     * @return Their schemes.
     */
    static java.util.Set<String> named(final Mail mail) {
        final java.util.Set<String> schemes = new java.util.LinkedHashSet<>();
        mail.peers().stream()
                .filter(peer -> !peer.conversation())
                .forEach(peer -> schemes.add(peer.transport()));
        return schemes;
    }

    private List<String> queues(final Mailbox mailbox) throws IOException {
        final Path root = mailbox.root().resolve("queue");
        if (!Files.isDirectory(root)) {
            return List.of();
        }
        try (Stream<Path> entries = Files.list(root)) {
            final List<String> names =
                    new ArrayList<>(
                            entries.filter(Files::isDirectory)
                                    .map(path -> path.getFileName().toString())
                                    .toList());
            names.sort(Comparator.naturalOrder());
            return names;
        }
    }
}
