package org.fuin.porelo.app.messaging;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.base.Reading;
import org.jspecify.annotations.Nullable;

/**
 * What a person wrote in a project's conversation, as a transport handed it over, made a message
 * for the agents.
 *
 * <p>The transport states what the conversation states and reads no meaning into the text: who
 * wrote it, the accounts it named with {@code @agentname} or answered, and the words. This turns
 * the accounts into the names agents address - a task's short name, a person's plain name - and the
 * words into the message an agent reads, {@code ROLE_USER} from that person.
 *
 * @param readers The tasks that read it: every task of the project.
 * @param person Who wrote it, by the plain name they joined with.
 * @param message The message, as the agents get it.
 * @param refused Why nobody gets it, or {@code null}.
 * @param answerTo The person's account to answer for a helper mention, or {@code null}.
 * @param learned The account a person let in by the room's maker writes under, the first time they
 *     are taken by their host account, so it is kept for answering them; {@code null} for anybody
 *     already known.
 */
record PersonsWords(
        List<TransportConversations.Member> readers,
        @Nullable String person,
        byte @Nullable [] message,
        @Nullable String refused,
        @Nullable String answerTo,
        @Nullable String learned) {

    PersonsWords(
            final List<TransportConversations.Member> readers,
            final @Nullable String person,
            final byte @Nullable [] message,
            final @Nullable String refused,
            final @Nullable String answerTo) {
        this(readers, person, message, refused, answerTo, null);
    }

    /**
     * Reads a person's words as a transport handed them over.
     *
     * @param file The transport's file.
     * @param members The project's tasks on this machine.
     * @param accounts Each task's account, by container.
     * @param people Each person who joined, to their account.
     * @return Whom it is for and what they read, or why nobody gets it.
     * @throws IOException Reading failed.
     */
    static PersonsWords read(
            final Path file,
            final List<TransportConversations.Member> members,
            final Map<String, String> accounts,
            final Map<String, String> people)
            throws IOException {
        return read(file, members, accounts, people, Set.of());
    }

    /**
     * Reads a person's words, taking a member of the project by the host account the transport
     * names them by.
     *
     * @param file The transport's file.
     * @param members The project's tasks on this machine.
     * @param accounts Each task's account, by container.
     * @param people Each person who joined, to their account.
     * @param persons The project's admitted members, where the room's maker keeps them in the room
     *     as persons; empty otherwise.
     * @return Whom it is for and what they read, or why nobody gets it.
     * @throws IOException Reading failed.
     */
    static PersonsWords read(
            final Path file,
            final List<TransportConversations.Member> members,
            final Map<String, String> accounts,
            final Map<String, String> people,
            final Set<String> persons)
            throws IOException {
        return read(file, members, accounts, people, persons, Set.of());
    }

    /**
     * Reads a person's words, taking a person by their host account only from an account that is no
     * task's and not this machine's.
     *
     * @param file The transport's file.
     * @param members The project's tasks on this machine.
     * @param accounts Each task's account, by container.
     * @param people Each person who joined, to their account.
     * @param persons The project's admitted members, where the room's maker keeps them in the room
     *     as persons; empty otherwise.
     * @param ours This machine's own accounts in the conversation.
     * @return Whom it is for and what they read, or why nobody gets it.
     * @throws IOException Reading failed.
     */
    static PersonsWords read(
            final Path file,
            final List<TransportConversations.Member> members,
            final Map<String, String> accounts,
            final Map<String, String> people,
            final Set<String> persons,
            final Set<String> ours)
            throws IOException {
        final Object parsed;
        try {
            parsed = Json.parse(Files.readString(file, StandardCharsets.UTF_8));
        } catch (final RuntimeException ex) {
            return refused("it is not a person's message that can be read");
        }
        if (!(parsed instanceof Map<?, ?>)) {
            return refused("it names no sender or no words");
        }
        final Reading<org.fuin.porelo.contracts.messaging.transport.PersonsWords> reading =
                org.fuin.porelo.contracts.messaging.transport.PersonsWords.read(parsed);
        final org.fuin.porelo.contracts.messaging.transport.PersonsWords said = reading.value();
        if (said == null) {
            return refused(
                    AnswerMembers.wrongType(reading).orElse("it names no sender or no words"));
        }
        final String sender = said.sender();
        final String account = said.account();
        String person =
                people.entrySet().stream()
                        .filter(entry -> entry.getValue().equals(sender))
                        .map(Map.Entry::getKey)
                        .findFirst()
                        .orElse(null);
        String learned = null;
        // Let in by the room's maker, never through join: the transport names their host
        // account, and only a member of the project is taken by it. One who
        // joined under another account of the room is not taken over.
        // A task's account or this machine's is never a person's, whatever the transport says.
        if (person == null
                && account != null
                && persons.contains(account)
                && !people.containsKey(account)
                && !sender.isBlank()
                && !accounts.containsValue(sender)
                && !ours.contains(sender)) {
            person = account;
            learned = sender;
        }
        if (Boolean.TRUE.equals(said.direct())) {
            // Porelo has no direct chat: what a transport says was said in one is never read as
            // the room's talk, which every task would get.
            return refused("it was said in a direct chat, which Porelo does not read");
        }
        if (said.via() != null && !VIA_ROOM.equals(said.via())) {
            // The room is the one route a transport names; the host's is Porelo's own, on its
            // notes alone, and one a transport hands in is never taken for it.
            return refused("it names an unknown via");
        }
        if (person == null) {
            // Only somebody let into the project's conversation: the room is how a person reaches
            // its agents, and an account the transport admitted is not yet somebody the project let
            // in.
            return refused("it is from " + sender + ", who is not in the project's conversation");
        }
        if (Boolean.TRUE.equals(said.helpers())) {
            return new PersonsWords(List.of(), person, null, null, sender, learned);
        }
        final List<String> to = new ArrayList<>();
        final List<String> accountsNamed = said.to();
        if (accountsNamed != null) {
            for (final String named : accountsNamed) {
                for (final TransportConversations.Member member : members) {
                    if (named.equals(accounts.get(member.container()))) {
                        final String task = member.task();
                        to.add(task != null ? task : member.container());
                    }
                }
                people.forEach(
                        (who, theirs) -> {
                            if (theirs.equals(named) && !to.contains(who)) {
                                to.add(who);
                            }
                        });
            }
        }
        final Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("from", person);
        metadata.put("to", to);
        // Where it was said, so it is answered there: in the room.
        metadata.put("via", VIA_ROOM);
        if (Boolean.TRUE.equals(said.all())
                && account != null
                && account.equals(person)
                && persons.contains(account)) {
            // A line headed "All agents:", as the transport marks it: every task is to answer
            // (the operator, 2026-11-08). Waking each costs a turn, so only a person the project
            // admitted, by the host account the transport names, asks it of all.
            metadata.put(ALL, true);
        }
        final String event = said.eventId();
        final Map<String, Object> message = new LinkedHashMap<>();
        message.put(
                "messageId",
                messageId(
                        event != null && !event.isEmpty() && !event.equals("$")
                                ? event
                                : file.getFileName().toString()));
        message.put("role", MessageSay.ROLE);
        message.put(
                "parts",
                List.of(
                        new LinkedHashMap<>(
                                Map.of("text", said.body(), "mediaType", "text/plain"))));
        message.put("metadata", metadata);
        return new PersonsWords(
                members,
                person,
                Json.write(message).getBytes(StandardCharsets.UTF_8),
                null,
                null,
                learned);
    }

    /** How a transport marks a person's line meant for every agent in the room. */
    static final String ALL = "all";

    /** Said in the project's conversation, where everybody reads it. */
    static final String VIA_ROOM = "room";

    /** A note Porelo wrote itself on this machine; never a route a transport or a task gives. */
    static final String VIA_HOST = "host";

    /** What every event is hashed after, so the id names a person's message and nothing else. */
    private static final String ID_NAMESPACE = "porelo-person-message:";

    /**
     * The id of a person's message: {@code person-} and a version-8 UUID from the SHA-256 of the
     * event, whole and as given, so a line read twice keeps its id and an agent may repeat it: the
     * outbound filter masks a lone UUID, where it refuses a long run of hex or base64.
     */
    private static String messageId(final String event) {
        final byte[] hash;
        try {
            hash =
                    java.security.MessageDigest.getInstance("SHA-256")
                            .digest((ID_NAMESPACE + event).getBytes(StandardCharsets.UTF_8));
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is required for person message IDs", ex);
        }
        hash[6] = (byte) ((hash[6] & 0x0f) | 0x80);
        hash[8] = (byte) ((hash[8] & 0x3f) | 0x80);
        final java.nio.ByteBuffer bits = java.nio.ByteBuffer.wrap(hash, 0, 16);
        return "person-" + new java.util.UUID(bits.getLong(), bits.getLong());
    }

    private static PersonsWords refused(final String why) {
        return new PersonsWords(List.of(), null, null, why, null);
    }
}
