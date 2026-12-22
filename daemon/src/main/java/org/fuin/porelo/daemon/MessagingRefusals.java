package org.fuin.porelo.daemon;

import org.fuin.porelo.app.messaging.Conversations;
import org.fuin.porelo.app.messaging.RoomMembers;
import org.fuin.porelo.contracts.daemon.messaging.ConversationRefused;
import org.fuin.porelo.contracts.daemon.messaging.HomeserverUnreachable;
import org.fuin.porelo.contracts.daemon.messaging.NoRoom;
import org.fuin.porelo.contracts.daemon.messaging.NoTransport;
import org.fuin.porelo.contracts.http.ContractException;

/** The Messaging contract's errors for what a transport or a conversation refused. */
final class MessagingRefusals {

    private MessagingRefusals() {}

    /**
     * The answer to a refusal of the conversation's lifecycle.
     *
     * @param ex The refusal.
     * @return {@code ConversationRefused} carrying its words and code.
     */
    static ConversationRefused refused(final Conversations.Refused ex) {
        return new ConversationRefused(String.valueOf(ex.getMessage()), ex.code());
    }

    /**
     * The answer to a room that cannot be read.
     *
     * @param project The project, as the call named it.
     * @param ex Why it cannot.
     * @return {@code NoTransport}, {@code NoRoom}, {@code HomeserverUnreachable} or {@code
     *     ConversationRefused}, as the failure is.
     */
    static ContractException room(final String project, final RoomMembers.Refused ex) {
        return switch (ex.failure()) {
            case NO_TRANSPORT -> new NoTransport(project, ex.transport());
            case NO_ROOM -> new NoRoom(project);
            case UNREACHABLE ->
                    new HomeserverUnreachable(
                            project, ex.transport(), String.valueOf(ex.getMessage()), ex.code());
            case REFUSED -> new ConversationRefused(String.valueOf(ex.getMessage()), ex.code());
        };
    }
}
