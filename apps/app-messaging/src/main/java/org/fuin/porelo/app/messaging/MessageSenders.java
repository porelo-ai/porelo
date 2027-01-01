package org.fuin.porelo.app.messaging;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.kernel.TaskIdentity;
import org.fuin.porelo.app.taskstate.TaskHistory;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.fuin.porelo.app.taskstate.TaskProtection;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.jspecify.annotations.Nullable;

/**
 * Says how the task that sends a message is held, from this machine's own record of that task and
 * never from the message, for the line {@link MessageRecord} writes of it.
 *
 * <p>One serves one pass over one mailbox, and remembers the senders it found.
 */
public final class MessageSenders {

    private static final String PRINCIPAL = "task:";

    private final PoreloPaths paths;

    private final String container;

    private final Map<String, Optional<String>> senders = new HashMap<>();

    /**
     * Constructor.
     *
     * @param paths Where the tasks' records are.
     * @param container The container name of the task whose mailbox it is.
     */
    public MessageSenders(final PoreloPaths paths, final String container) {
        this.paths = paths;
        this.container = container;
    }

    /**
     * Returns how the mailbox's own task is held now.
     *
     * @return It; unknown where its record does not say.
     */
    TaskProtection own() {
        return TaskProtection.recorded(paths, container);
    }

    /**
     * Returns how a peer is held now.
     *
     * @param peer The name its key speaks for: of a task of this project, or a whole principal.
     * @return It, unknown where the task's record does not say; {@code null} for a peer that is no
     *     task of this machine.
     */
    @Nullable TaskProtection of(final String peer) {
        return senders.computeIfAbsent(peer, this::local)
                .map(found -> TaskProtection.recorded(paths, found))
                .orElse(null);
    }

    /**
     * Returns how a recorded message's sender was held, as the line keeps it.
     *
     * @param line A line of a mailbox's record.
     * @return It; unknown for a message of the mailbox's own task whose line does not say, and
     *     {@code null} for any other line without it, whose sender is no task of this machine.
     */
    public static @Nullable TaskProtection said(final Map<String, Object> line) {
        return line.containsKey(TaskProtection.WEAKER)
                ? TaskProtection.in(line)
                : MessageRecord.OUT.equals(way(line)) ? TaskProtection.UNKNOWN : null;
    }

    /** Which way a line's message went, as the line or its event says; "" when neither does. */
    static String way(final Map<String, Object> line) {
        if (line.get("direction") instanceof String direction && !direction.isEmpty()) {
            return direction;
        }
        return switch (String.valueOf(line.get("event"))) {
            case MessageRecord.TAKEN,
                    MessageRecord.QUEUED,
                    MessageRecord.SENT,
                    MessageRecord.DEFERRED ->
                    MessageRecord.OUT;
            case MessageRecord.DELIVERED, MessageRecord.DUPLICATE -> MessageRecord.IN;
            default -> "";
        };
    }

    /** The container of the task a peer's name speaks for. */
    private Optional<String> local(final String peer) {
        if (peer.isEmpty()) {
            return Optional.empty();
        }
        try {
            final String project;
            final String task;
            if (peer.startsWith(PRINCIPAL)) {
                final String[] parts = peer.split(":", 3);
                if (parts.length < 3) {
                    return Optional.empty();
                }
                project = parts[1];
                task = parts[2];
            } else {
                final Optional<TaskIdentity> own =
                        TaskIdentities.retained(paths, container)
                                        instanceof TaskIdentities.Found recorded
                                ? Optional.of(recorded.identity())
                                : TaskReservations.historical(paths, container);
                if (own.isEmpty()) {
                    return Optional.empty();
                }
                project = own.get().project();
                task = peer;
            }
            final TaskIdentity found = TaskHistory.find(paths, project, task);
            return found == null ? Optional.empty() : Optional.of(found.container());
        } catch (final IOException | RuntimeException ex) {
            // Its records contradict themselves, so it is a task and nothing is known of it: under
            // a name no record has it reads as unknown, never as no task.
            return Optional.of(peer);
        }
    }
}
