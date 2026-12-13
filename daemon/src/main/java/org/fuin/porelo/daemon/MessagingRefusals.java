package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.PoreloDaemon.INTERFACE;

import java.util.Map;
import org.fuin.porelo.app.messaging.Conversations;
import org.fuin.porelo.app.messaging.RoomMembers;
import org.fuin.porelo.wire.varlink.VarlinkException;

/**
 * The contract part 45-messaging's errors, for the refusals its area answers, so the area's classes
 * name none.
 *
 * <p>Not every one: the project lookups in {@link PoreloDaemon}, {@code conversational} and {@code
 * projectFile}, build their own {@code NoSuchProject}, {@code NoConversation}, {@code
 * ProjectRequired} and {@code Failed}.
 */
final class MessagingRefusals {

    private MessagingRefusals() {}

    /**
     * The answer to a transport that refused.
     *
     * @param message The transport's own words.
     * @param code Its exit code.
     * @return {@code ConversationRefused} carrying both.
     */
    static VarlinkException conversationRefused(final String message, final int code) {
        return new VarlinkException(
                INTERFACE + ".ConversationRefused", Map.of("message", message, "code", code));
    }

    /**
     * The answer to a refusal of the conversation's lifecycle.
     *
     * @param ex The refusal.
     * @return {@code ConversationRefused} carrying its words and code.
     */
    static VarlinkException refused(final Conversations.Refused ex) {
        return conversationRefused(String.valueOf(ex.getMessage()), ex.code());
    }

    /**
     * The answer to a join of a person who has joined already.
     *
     * @param person The person, as the call named them.
     * @param user Their account.
     * @return {@code MemberExists} naming both.
     */
    static VarlinkException memberExists(final String person, final String user) {
        return new VarlinkException(
                INTERFACE + ".MemberExists", Map.of("person", person, "user", user));
    }

    /**
     * The answer to a removal of a person who has not joined.
     *
     * @param person The person.
     * @return {@code NoSuchMember} naming them.
     */
    static VarlinkException noSuchMember(final String person) {
        return new VarlinkException(INTERFACE + ".NoSuchMember", Map.of("person", person));
    }

    /**
     * The answer to a person's message nothing would carry.
     *
     * @param peer Whom it was for.
     * @param detail What to change.
     * @return {@code NoSuchPeer} carrying both.
     */
    static VarlinkException noSuchPeer(final String peer, final String detail) {
        return new VarlinkException(
                INTERFACE + ".NoSuchPeer", Map.of("peer", peer, "detail", detail));
    }

    /**
     * The answer to a room that cannot be read.
     *
     * @param project The project, as the call named it.
     * @param ex Why it cannot.
     * @return {@code NoTransport}, {@code NoRoom}, {@code HomeserverUnreachable} or {@code
     *     ConversationRefused}, as the failure is.
     */
    static VarlinkException room(final String project, final RoomMembers.Refused ex) {
        return switch (ex.failure()) {
            case NO_TRANSPORT ->
                    new VarlinkException(
                            INTERFACE + ".NoTransport",
                            Map.of("project", project, "transport", ex.transport()));
            case NO_ROOM -> new VarlinkException(INTERFACE + ".NoRoom", Map.of("project", project));
            case UNREACHABLE ->
                    new VarlinkException(
                            INTERFACE + ".HomeserverUnreachable",
                            Map.of(
                                    "project",
                                    project,
                                    "transport",
                                    ex.transport(),
                                    "message",
                                    String.valueOf(ex.getMessage()),
                                    "code",
                                    ex.code()));
            case REFUSED -> conversationRefused(String.valueOf(ex.getMessage()), ex.code());
        };
    }

    /**
     * The answer to a page of a room reading that is not kept.
     *
     * @param project The project, as the call named it.
     * @param reading The reading, as the call named it.
     * @return {@code RoomMembersReadingGone} naming both.
     */
    static VarlinkException readingGone(final String project, final String reading) {
        return new VarlinkException(
                INTERFACE + ".RoomMembersReadingGone",
                Map.of("project", project, "reading", reading));
    }

    /**
     * The answer to a project that is not there.
     *
     * @param project The project, as the call named it.
     * @return {@code NoSuchProject} naming it.
     */
    static VarlinkException noSuchProject(final String project) {
        return new VarlinkException(INTERFACE + ".NoSuchProject", Map.of("project", project));
    }

    /**
     * The answer to a task that is not there.
     *
     * @param task The task, as the call named it.
     * @return {@code NoSuchTask} naming it.
     */
    static VarlinkException noSuchTask(final String task) {
        return new VarlinkException(INTERFACE + ".NoSuchTask", Map.of("task", task));
    }

    /**
     * The answer to a streaming method called without {@code more}.
     *
     * @param method The method.
     * @return {@code StreamRequired} naming it.
     */
    static VarlinkException streamRequired(final String method) {
        return new VarlinkException(INTERFACE + ".StreamRequired", Map.of("method", method));
    }

    /**
     * The answer to a call the area refused in a sentence.
     *
     * @param message The sentence.
     * @return {@code Failed} carrying it.
     */
    static VarlinkException failed(final String message) {
        return new VarlinkException(INTERFACE + ".Failed", Map.of("message", message));
    }
}
