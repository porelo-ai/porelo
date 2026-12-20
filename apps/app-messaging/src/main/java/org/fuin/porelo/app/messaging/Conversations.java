package org.fuin.porelo.app.messaging;

import java.util.LinkedHashMap;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.mailbox.TransportDirectory;
import org.fuin.porelo.app.model.ProjectMembers;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.SecurityClass;
import org.jspecify.annotations.Nullable;

/**
 * What an interface may ask about a project's conversation - its room on a transport that keeps one
 * - and how it lets a person in or removes them.
 */
public final class Conversations {

    /** Why membership could not be changed. */
    public static final class Refused extends Exception {

        private static final long serialVersionUID = 1L;

        private final int code;

        private final @Nullable String exists;

        private final @Nullable String missing;

        Refused(String message, int code, @Nullable String exists) {
            this(message, code, exists, null);
        }

        Refused(String message, int code, @Nullable String exists, @Nullable String missing) {
            super(message);
            this.code = code;
            this.exists = exists;
            this.missing = missing;
        }

        /**
         * Returns the transport's exit code, or 0 when it never ran.
         *
         * @return The code.
         */
        public int code() {
            return code;
        }

        /**
         * Returns the account the person already has, when that is why.
         *
         * @return The account, or {@code null} for any other reason.
         */
        public @Nullable String exists() {
            return exists;
        }

        /**
         * Returns the person who has not joined, when that is why.
         *
         * @return The person, or {@code null} for another refusal.
         */
        public @Nullable String missing() {
            return missing;
        }
    }

    /**
     * A successful removal from a project's conversation.
     *
     * @param user The removed or retained account, or empty when nothing was left.
     * @param kept Whether the transport kept the account.
     * @param why Why the account stays, or empty.
     */
    public record Removal(String user, boolean kept, String why) {}

    private Conversations() {}

    /**
     * Returns the conversation of a project a caller names, refusing one that names none: a project
     * has no room of its own, only the conversations its tasks' starts named.
     *
     * @param project The project.
     * @param name The conversation's name, or {@code null} when the caller names none.
     * @return The conversation.
     * @throws Refused When none is named, or the name is none a conversation can have.
     */
    public static Chat named(final Project project, final @Nullable String name) throws Refused {
        if (name == null) {
            throw new Refused(
                    project.name()
                            + " has no conversation of its own: each one is named by the starts of"
                            + " its tasks",
                    64,
                    null);
        }
        try {
            return new Chat(project.name(), name);
        } catch (final IllegalArgumentException ex) {
            throw new Refused(String.valueOf(ex.getMessage()), 64, null);
        }
    }

    /**
     * Lets a person into a project's conversation, and returns what they are shown - once.
     *
     * @param context Where the vault and the state are.
     * @param project The project.
     * @param chat The conversation.
     * @param person Whom the account is for.
     * @param reset Whether to give an existing one a new password.
     * @return What the transport printed: {@code login} and {@code shown}.
     * @throws Refused If the person has joined already and {@code reset} was not asked, or the
     *     transport refused.
     */
    public static Map<?, ?> join(
            PoreloContext context, Project project, Chat chat, String person, boolean reset)
            throws Refused {
        final TaskConversations conversations = new TaskConversations(context);
        try {
            ProjectMembers.requireAdmitted(context, project.name(), person);
        } catch (final ProjectMembers.Withheld ex) {
            throw new Refused(String.valueOf(ex.getMessage()), 69, null);
        }
        final String existing = conversations.members(context, project, chat).get(person);
        if (existing != null && !reset) {
            throw new Refused(
                    "'" + person + "' has joined " + chat + " already, as " + existing,
                    0,
                    existing);
        }
        try {
            return conversations.join(context, project, chat, person, reset);
        } catch (TransportLifecycle.Refused ex) {
            throw new Refused(String.valueOf(ex.getMessage()), ex.code(), null);
        }
    }

    /**
     * Removes a listed person after the transport has successfully parted them.
     *
     * @param context Where the vault and state are.
     * @param project The project.
     * @param chat The conversation.
     * @param person Whom to remove.
     * @return The transport's removal outcome.
     * @throws Refused If the person is not listed, part is unavailable, or removal fails.
     */
    public static Removal remove(PoreloContext context, Project project, Chat chat, String person)
            throws Refused {
        return new TaskConversations(context).part(context, project, chat, person);
    }

    /**
     * Returns who is heard in a project's conversation: admitted joins and each admitted person of
     * the project's members taken by their host account.
     *
     * @param context Where the state is.
     * @param project The project.
     * @param chat The conversation.
     * @return Person to their account.
     */
    public static Map<String, String> members(PoreloContext context, Project project, Chat chat) {
        // A person taken by their host account counts while the members admit them.
        return new TaskConversations(context).heard(context, project, chat);
    }

    /**
     * Returns each conversation of a project this machine keeps something of, as a row says it.
     *
     * @param context Where the state and the adapters are.
     * @param project The project.
     * @return The rows, empty when no task of it was started into one.
     */
    public static java.util.List<Map<String, Object>> rows(PoreloContext context, Project project) {
        final TaskConversations conversations = new TaskConversations(context);
        final java.util.List<Map<String, Object>> rows = new java.util.ArrayList<>();
        for (final Chat chat : conversations.chats(project)) {
            final TaskConversations.Described described = conversations.describe(project, chat);
            if (described != null) {
                rows.add(row(context, project, described));
            }
        }
        return rows;
    }

    private static void waiting(final PoreloContext context, final Map<String, Object> row) {
        final VaultWait waiting = vaultWaiting(context);
        row.put("waits", waiting.waits());
        row.put("waitsOn", waiting.waitsOn());
        row.put("vault", waiting.vault());
    }

    private static Map<String, Object> row(
            PoreloContext context, Project project, TaskConversations.Described described) {
        final boolean installed =
                TransportDirectory.of(context.paths().messaging()).find(described.transport())
                        != null;
        final TransportLifecycle.Conversation said = described.said();
        final boolean admitted = described.setUp() && said.admitted();
        final Map<String, Object> row = new LinkedHashMap<>();
        row.put("transport", described.transport());
        row.put("conversation", described.conversation());
        row.put("reaches", described.reaches());
        row.put("ready", installed && admitted);
        row.put(
                "detail",
                !installed
                        ? "no '"
                                + described.transport()
                                + "' transport is installed on this machine"
                        : !described.setUp()
                                ? "set up when its first task starts, or when somebody joins"
                                : !admitted
                                        ? TaskConversations.notAdmitted(described.transport(), said)
                                        : "");
        row.put("loopbackOnly", project.securityClass() == SecurityClass.OFFLINE);
        // Named for the machine it was before a person's login took its place.
        row.put("machine", said.login());
        row.put("admitted", admitted);
        row.put("address", said.address());
        row.put("room", said.room());
        waiting(context, row);
        return row;
    }

    /** What a conversation waits for while the vault is locked. */
    static final String VAULT_LOCKED =
            "the vault is locked, so no conversation can be read or written: 'porelo vault"
                    + " unlock' lets them go on";

    /**
     * Says why every conversation waits now: a locked vault holds every project's and task's
     * account.
     *
     * <p>A vault unlocked for a time locked itself, and every message stopped without a word - none
     * was fetched, an answer was deferred, nothing in the journal (2026-10-04).
     *
     * @param context The machine.
     * @return {@link #VAULT_LOCKED}, or "" when the vault is open or there is none.
     */
    public static String vaultWait(PoreloContext context) {
        return vaultWaiting(context).waits();
    }

    private record VaultWait(String waits, String waitsOn, String vault) {}

    private static VaultWait vaultWaiting(PoreloContext context) {
        try {
            return java.nio.file.Files.isRegularFile(context.paths().vault().vaultFile())
                            && context.opener().isEmpty()
                    ? new VaultWait(
                            VAULT_LOCKED, "vault", context.paths().vault().vaultFile().toString())
                    : new VaultWait("", "", "");
        } catch (RuntimeException ex) {
            return new VaultWait("", "", "");
        }
    }
}
