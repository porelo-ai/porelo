package org.fuin.porelo.app.messaging;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.stream.Stream;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.project.Mail;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;

/**
 * Puts a message from an {@code external} peer through the filter before any agent sees it.
 *
 * <p>Trust is a property of the peer. A <strong>vouched</strong> peer is a machine that runs this
 * same filter on the way out, and checking its messages again would be doing twice what was already
 * done. Everybody else is checked here, before the message reaches the agent, with the same program
 * and the same rules that check what leaves - and <strong>"everybody else" includes a peer this
 * project does not list at all</strong>, because not knowing whether to trust somebody is not a
 * reason to trust them.
 *
 * <p><strong>Fail closed, again.</strong> No filter installed means a message from an external peer
 * is held, not delivered. A machine that cannot check is not a machine that may skip checking.
 *
 * <p><strong>A refusal is not answered to the sender.</strong> What the filter refused came from
 * outside; replying with what was wrong with it would tell somebody unvouched exactly what this
 * machine looks for. It is held together with the filter's own answer, which is redacted by
 * construction and is the only record of why - the operator deciding on a release needs it.
 *
 * <p><strong>And here the filter is asked to block, which is the one place it is.</strong> On the
 * way out it runs in reporting mode, because thresholds fitted to nobody's traffic would refuse an
 * agent's ordinary work before anybody had seen what it normally says. That argument is about the
 * sender's own traffic and does not reach this direction: here the sender is the peer this machine
 * does not vouch for. Without it the check would be worthless rather than lenient - the filter's
 * agent measured that in reporting mode only a malformed envelope moves a message to {@code
 * rejected/}, so text full of base64 or a message hidden in zero-width characters lands in {@code
 * accepted/} with the finding in a receipt nobody here reads.
 */
public final class InboundCheck {

    private final CommandRunner runner;

    private final @Nullable Path filter;

    private final Mail mail;

    private final LimitFactors limits;
    private String cause = "";

    String cause() {
        return cause;
    }

    /**
     * Constructor.
     *
     * @param runner How commands are run.
     * @param filter The filter's executable, or {@code null} when this machine has none.
     * @param mail The project's peers, which is where trust is written down.
     * @param limits The factors of the account that runs the check, which the filter is handed.
     */
    public InboundCheck(
            final CommandRunner runner,
            final @org.jspecify.annotations.Nullable Path filter,
            final Mail mail,
            final LimitFactors limits) {
        this.runner = runner;
        this.filter = filter;
        this.mail = mail;
        this.limits = limits;
    }

    private static final String NO_FILTER =
            "it is from a peer this machine does not vouch for, and no message filter is"
                    + " installed to check it";

    private static final String NOT_CHECKED = "it is from an external peer and the filter ";

    static final String REFUSED = "the filter refused it on the way in";

    /**
     * Returns whether a reason a message was held for is this check's, and not one about who sent
     * it or how much was sent.
     *
     * @param reason What the record says.
     * @return Whether this check stopped it.
     */
    static boolean stopped(final String reason) {
        return reason.equals(REFUSED) || reason.equals(NO_FILTER) || reason.startsWith(NOT_CHECKED);
    }

    static boolean stopped(final java.util.Map<String, Object> line) {
        final String reason = String.valueOf(line.getOrDefault("detail", ""));
        if (line.get("cause") instanceof String cause) {
            return "filter".equals(cause) || (cause.isEmpty() && stopped(reason));
        }
        return stopped(reason);
    }

    /**
     * Checks one message, if its peer is one whose messages are checked.
     *
     * @param mailbox The task's mailbox.
     * @param message The message, still in {@code inbound}.
     * @param peer The peer whose key signed it.
     * @return An empty string when it may be delivered, otherwise why it may not.
     * @throws IOException Reading or moving failed.
     */
    public String refuse(final Mailbox mailbox, final Path message, final String peer)
            throws IOException {
        cause = "";
        final Mail.Peer known = mail.peer(peer);
        if (known != null && !known.external()) {
            // Vouched, and a vouched peer's machine has already done this.
            return "";
        }
        // A peer the project does not list is checked, not waved through. Measured on the VM on
        // 2026-09-18: the daemon walks every mailbox on the machine and cannot always find the
        // project a mailbox belongs to - a project file that moved, a task older than its project.
        // It then knows no peers at all, and "not listed" meant "not external" meant "delivered
        // unchecked". Not knowing whether to trust somebody is not a reason to trust them, and An
        // omitted trust level already reads as external.
        if (filter == null) {
            return NO_FILTER;
        }

        final String name = message.getFileName().toString();
        InboundFilterRun.clear(mailbox);
        Files.copy(
                message,
                mailbox.checkIncoming().resolve(name),
                StandardCopyOption.REPLACE_EXISTING);
        final CommandResult result;
        try {
            result = runner.run(InboundFilterRun.command(filter, limits, mailbox.check()));
        } catch (final RuntimeException e) {
            return NOT_CHECKED + "could not be run: " + e.getMessage();
        }
        if (!InboundFilterRun.ran(result)) {
            return NOT_CHECKED + InboundFilterRun.stopped(result);
        }
        if (Files.isRegularFile(mailbox.checkAccepted().resolve(name))) {
            InboundFilterRun.clear(mailbox);
            return "";
        }
        final boolean unreadable = Files.isRegularFile(mailbox.checkError().resolve(name));
        keepTheAnswer(mailbox, name);
        InboundFilterRun.clear(mailbox);
        cause = unreadable ? "" : "filter";
        return unreadable ? NOT_CHECKED + "could not read it" : REFUSED;
    }

    /**
     * Keeps the filter's own answer to the message that is about to be held.
     *
     * <p>It is never sent - it would tell an unvouched sender what this machine looks for - but it
     * is the only record of why, and an operator deciding whether to release the message needs it.
     * Nothing in it holds what a rule matched: the filter redacts before it writes.
     *
     * @param mailbox The task's mailbox.
     * @param name The message's file name, which the answer is named after.
     * @throws IOException Moving failed.
     */
    private void keepTheAnswer(final Mailbox mailbox, final String name) throws IOException {
        if (!Files.isDirectory(mailbox.checkFeedback())) {
            return;
        }
        final Path kept = MessageLookup.arrivalAnswers(mailbox);
        mailbox.ensure(kept);
        // An earlier message of the same name had its own answers.
        for (final Path earlier : MessageLookup.answersTo(mailbox, name)) {
            Files.delete(earlier);
        }
        try (Stream<Path> answers = Files.list(mailbox.checkFeedback())) {
            int number = 0;
            for (final Path answer : answers.filter(Files::isRegularFile).sorted().toList()) {
                number++;
                Files.move(
                        answer,
                        kept.resolve(name + ".refusal-" + number + ".json"),
                        StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }
}
