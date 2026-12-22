package org.fuin.porelo.app.project;

import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import org.fuin.porelo.app.agents.AgentStaging;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.MachineName;
import org.fuin.porelo.app.mailbox.TransportDirectory;
import org.fuin.porelo.app.messaging.TaskChats;
import org.fuin.porelo.app.messaging.TaskConversations;
import org.fuin.porelo.app.messaging.TransportLifecycle;
import org.fuin.porelo.app.model.DefaultProject;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.LeftDeployKeys;
import org.fuin.porelo.app.model.ProjectInventory;
import org.fuin.porelo.app.model.ProjectMembers;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.signing.HostKey;
import org.fuin.porelo.app.task.TaskControl;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.core.project.Project;
import org.jspecify.annotations.Nullable;

/**
 * Clears a project from this machine, or the whole account, in one step, and answers what it did.
 *
 * <p>Every piece existed on its own - removing a task, removing a project, forgetting a deploy key,
 * clearing a transport - and a person had to know each and its order; clearing a test machine by
 * hand still left deploy keys at a forge (2026-10-02: "When I am done, I must be able to clear
 * everything on the server very simply").
 *
 * <p><strong>What only a person's credentials can remove is answered, never attempted:</strong> a
 * deploy key at a forge and this machine's line in a project's {@code machine-signers}. The machine
 * holds no forge token and not the person's signing key; whoever has them - the interface, or a
 * person at the forge - removes those.
 *
 * <p>The terminal and the daemon both call this, so the two cannot clear different things.
 */
public final class Clearing {

    /** What became of one thing. */
    public enum Status {

        /** It was removed. */
        REMOVED,

        /** A dry run: it would be removed. */
        WOULD_REMOVE,

        /** It could not be removed; {@link Item#why()} says why. */
        NOT_REMOVED,

        /** Only a person's credentials can remove it; it is named for them. */
        FOR_A_PERSON
    }

    /**
     * One thing cleared, or not.
     *
     * @param kind What sort of thing: {@code task}, {@code mirror}, {@code follow}, {@code
     *     conversation}, {@code deploy key}, {@code signer} and the like.
     * @param what Which one, for a person.
     * @param status What became of it.
     * @param why Why, where it was not removed; "" otherwise.
     * @param transport The transport whose account it is, for a reader that acts on it; "" for
     *     anything not a transport's.
     * @param project The project whose account it is; "" for anything not a project's account.
     */
    public record Item(
            String kind, String what, Status status, String why, String transport, String project) {

        /**
         * Constructor for anything that is not a transport's account of a project.
         *
         * @param kind What sort of thing.
         * @param what Which one, for a person.
         * @param status What became of it.
         * @param why Why, where it was not removed; "" otherwise.
         */
        public Item(String kind, String what, Status status, String why) {
            this(kind, what, status, why, "", "");
        }

        /**
         * Returns it as plain values, for a wire.
         *
         * @return The item.
         */
        public Map<String, Object> asMap() {
            return Map.of(
                    "kind",
                    kind,
                    "what",
                    what,
                    "status",
                    status.name(),
                    "why",
                    why,
                    "transport",
                    transport,
                    "project",
                    project);
        }
    }

    /** Why a clearing kept the vault, as a reader decides on it; {@link #NONE} when it did not. */
    public enum Kept {

        /** Nothing kept it. */
        NONE,

        /** A running task holds a token from it; stopping the task is the only way on. */
        TASKS,

        /** It is locked, so what it holds cannot be named; {@code --force} clears it unread. */
        LOCKED;

        /**
         * Returns the name a wire carries: "" for {@link #NONE}, else the lower-case name.
         *
         * @return The name.
         */
        public String wire() {
            return this == NONE ? "" : name().toLowerCase(java.util.Locale.ROOT);
        }
    }

    /**
     * What a clearing did.
     *
     * @param items Each thing, in the order it was handled.
     * @param keys The deploy keys this machine had at forges, for a person to remove there.
     * @param signer This machine's {@code allowed_signers} line, for a person to remove from each
     *     project that lists it; "" when this machine has no message key.
     * @param refused Whether it stopped before removing anything, because work nobody reviewed or a
     *     running task would go; {@code --force} clears it all the same.
     * @param kept Why a vault clearing kept the vault; {@link Kept#NONE} otherwise.
     * @param rooms The rooms of the closed conversations the clear left on their transport.
     */
    public record Result(
            List<Item> items,
            List<LeftDeployKeys.Key> keys,
            String signer,
            boolean refused,
            Kept kept,
            List<ClosedRoom> rooms) {

        /**
         * Constructor for a clearing that leaves no closed room to name.
         *
         * @param items Each thing, in the order it was handled.
         * @param keys The deploy keys this machine had at forges.
         * @param signer This machine's {@code allowed_signers} line, or "".
         * @param refused Whether it stopped before removing anything.
         * @param kept Why a vault clearing kept the vault.
         */
        public Result(
                List<Item> items,
                List<LeftDeployKeys.Key> keys,
                String signer,
                boolean refused,
                Kept kept) {
            this(items, keys, signer, refused, kept, List.of());
        }

        /**
         * Constructor for a clearing that names no reason of its own beside {@code refused}.
         *
         * @param items Each thing, in the order it was handled.
         * @param keys The deploy keys this machine had at forges.
         * @param signer This machine's {@code allowed_signers} line, or "".
         * @param refused Whether it stopped before removing anything.
         */
        public Result(
                List<Item> items, List<LeftDeployKeys.Key> keys, String signer, boolean refused) {
            this(items, keys, signer, refused, Kept.NONE);
        }

        /**
         * Returns it as plain values, for a wire.
         *
         * @return The result.
         */
        public Map<String, Object> asMap() {
            return Map.of(
                    "items",
                    items.stream().map(Item::asMap).toList(),
                    "keys",
                    keys.stream().map(LeftDeployKeys.Key::asMap).toList(),
                    "signer",
                    signer,
                    "refused",
                    refused);
        }
    }

    /**
     * A closed conversation's room, which a clear of its project leaves on the transport: closed,
     * and readable there for whoever was in it.
     *
     * @param transport The transport it is on.
     * @param project The project whose conversation it was; "" where the closed conversations could
     *     not be read.
     * @param room Its address, as the conversation's setup named it; "" where no record names one.
     * @param conversation The conversation's name, which names it where no address is recorded; ""
     *     where its record could not be read at all.
     * @param why Why the closed conversations could not be read; "" when they were.
     */
    public record ClosedRoom(
            String transport, String project, String room, String conversation, String why) {

        /**
         * Returns it as plain values, for a program.
         *
         * @return The room.
         */
        public Map<String, Object> asMap() {
            return Map.of(
                    "transport",
                    transport,
                    "project",
                    project,
                    "room",
                    room,
                    "conversation",
                    conversation,
                    "why",
                    why);
        }
    }

    /** Ends the reason of each refusal that force clears past. */
    static final String FORCE_CLEARS =
            "; nothing was removed - clear it with --force to remove that too";

    private final PoreloContext context;

    private final BiConsumer<String, Exception> failures;

    /**
     * The transports of a whole account's clear, while it runs: its project clears run through it,
     * so its account clear afterwards knows they were handed the accounts.
     */
    private @Nullable TransportLifecycle accountTransports;

    /**
     * Constructor for a caller that shows the answer alone.
     *
     * @param context The machine.
     */
    public Clearing(final PoreloContext context) {
        this(context, (what, ex) -> {});
    }

    /**
     * Constructor.
     *
     * @param context The machine.
     * @param failures Takes what could not be removed and the exception behind it, for a log: the
     *     answer names only its reason.
     */
    public Clearing(final PoreloContext context, final BiConsumer<String, Exception> failures) {
        this.context = context;
        this.failures = failures;
    }

    /**
     * The reason an exception gives, with its kind where the message alone says none: it has no
     * message, or is a file's and names only the path.
     */
    static String reason(final Exception ex) {
        final String message = ex.getMessage();
        final String kind = ex.getClass().getSimpleName();
        if (message == null || message.isBlank()) {
            return kind;
        }
        return ex instanceof java.nio.file.FileSystemException file && file.getReason() == null
                ? kind + ": " + message
                : message;
    }

    /**
     * Clears one project from this machine.
     *
     * @param name The project.
     * @param dryRun Whether to only say what would go.
     * @param force Whether to clear work nobody reviewed and running tasks too.
     * @return What it did; no items for a project this machine has nothing of.
     */
    public Result project(final String name, final boolean dryRun, final boolean force) {
        try {
            return new TaskReservations(context).locked(() -> projectHeld(name, dryRun, force));
        } catch (IOException ex) {
            throw new java.io.UncheckedIOException("Cannot check task reservations", ex);
        }
    }

    private Result projectHeld(final String name, final boolean dryRun, final boolean force) {
        final List<Item> items = new ArrayList<>();
        @Nullable Project known = null;
        try {
            known = GateSupport.byName(context, name);
        } catch (final RuntimeException ex) {
            // A project whose file cannot be read has no conversation or keys this machine can
            // name.
        }
        final List<ConversationSettings> settings =
                known == null ? List.of() : conversationSettings(known, dryRun);
        final ProjectDeletion.Result deleted =
                new ProjectDeletion(context, failures).delete(name, dryRun, force);
        boolean refusedListing = false;
        switch (deleted.outcome()) {
            case BUILT_IN -> {
                items.add(
                        new Item(
                                "project",
                                name,
                                Status.NOT_REMOVED,
                                "it is built in; its tasks go with 'porelo clear', the project stays"));
                return new Result(items, List.of(), "", true);
            }
            case NO_SUCH_PROJECT -> {
                return new Result(List.of(), List.of(), "", false);
            }
            case HOLDS_WORK, TASKS_RUNNING -> {
                items.add(
                        new Item(
                                "project",
                                name,
                                Status.NOT_REMOVED,
                                String.valueOf(deleted.detail()) + FORCE_CLEARS));
                if (!dryRun) {
                    return new Result(items, List.of(), "", true);
                }
                // Listed all the same: what --force would remove is what a person decides on.
                refusedListing = true;
            }
            case FAILED -> {
                // A failed removal must keep the conversation and keys.
                items.add(
                        new Item(
                                "project",
                                name,
                                Status.NOT_REMOVED,
                                String.valueOf(deleted.detail())));
                return new Result(List.copyOf(items), List.of(), "", false);
            }
            default -> {
                // DELETED or PREVIEWED: what it removed, or would.
            }
        }
        for (final ProjectDeletion.Removal removal : deleted.removes()) {
            items.add(
                    new Item(
                            removal.kind(),
                            removal.what(),
                            dryRun ? Status.WOULD_REMOVE : Status.REMOVED,
                            ""));
        }
        if (known == null) {
            return new Result(List.copyOf(items), List.of(), "", refusedListing);
        }
        final List<ClosedRoom> rooms = new ArrayList<>();
        conversations(known, settings, dryRun, items, rooms);
        final List<LeftDeployKeys.Key> keys = keys(known, dryRun, items);
        final String signer = signer(name, items);
        return new Result(
                List.copyOf(items), keys, signer, refusedListing, Kept.NONE, List.copyOf(rooms));
    }

    /**
     * Clears the whole account: every project on it, the built-in project's tasks, then what each
     * transport keeps for the account - a server it runs, say. The vault, the person's keys and the
     * installed packages stay: clearing is not uninstalling.
     *
     * @param dryRun Whether to only say what would go.
     * @param force Whether to clear work nobody reviewed and running tasks too.
     * @return What it did; no items for an account with nothing to clear.
     */
    public Result account(final boolean dryRun, final boolean force) {
        try {
            return new TaskReservations(context)
                    .locked(
                            () -> {
                                final java.util.Set<String> pending =
                                        new TaskReservations(context).unfinishedNames();
                                if (!pending.isEmpty()) {
                                    final List<Item> kept =
                                            pending.stream()
                                                    .map(
                                                            task ->
                                                                    new Item(
                                                                            "task",
                                                                            task,
                                                                            Status.NOT_REMOVED,
                                                                            "its start is unfinished; retry it or remove that task first"))
                                                    .toList();
                                    return new Result(kept, List.of(), "", true);
                                }
                                return accountHeld(dryRun, force);
                            });
        } catch (IOException ex) {
            throw new java.io.UncheckedIOException("Cannot check task reservations", ex);
        }
    }

    private Result accountHeld(final boolean dryRun, final boolean force) {
        // All or nothing: cleared project by project, it stopped at the first that held work, and
        // the ones before it were already gone. Without force, the listing goes first; a refusal in
        // it clears nothing.
        if (!dryRun && !force) {
            final Result listed = account(true, false);
            if (listed.refused()) {
                return listed;
            }
        }
        final List<Item> items = new ArrayList<>();
        final List<LeftDeployKeys.Key> keys = new ArrayList<>();
        final List<ClosedRoom> rooms = new ArrayList<>();
        String signer = "";
        boolean refused = false;
        final java.util.Set<String> names = new java.util.TreeSet<>();
        final TransportLifecycle transports =
                new TransportLifecycle(context, TransportDirectory.of(context.paths().messaging()));
        if (!dryRun) transports.retainAccountReaches();
        accountTransports = transports;
        new ProjectInventory(context).projects().forEach(summary -> names.add(summary.name()));
        names.remove(DefaultProject.NAME);
        for (final String name : names) {
            final Result one = project(name, dryRun, force);
            items.addAll(one.items());
            keys.addAll(one.keys());
            rooms.addAll(one.rooms());
            signer = one.signer().isEmpty() ? signer : one.signer();
            refused |= one.refused();
        }
        if (refused && !dryRun) {
            return new Result(
                    List.copyOf(items),
                    List.copyOf(keys),
                    signer,
                    true,
                    Kept.NONE,
                    List.copyOf(rooms));
        }
        final List<String> builtIn = new ArrayList<>();
        for (final TaskInventory.Task task : new TaskInventory(context).tasks()) {
            if (!DefaultProject.NAME.equals(task.project())) {
                continue;
            }
            if (dryRun) {
                items.add(new Item("task", task.name(), Status.WOULD_REMOVE, ""));
                builtIn.add(task.name());
                continue;
            }
            items.add(removed(task.name(), force));
        }
        if (dryRun && !force) {
            final List<Item> refusals = builtInRefusals(builtIn);
            refused |= !refusals.isEmpty();
            items.addAll(refusals);
        }
        if (!dryRun && items.stream().anyMatch(item -> item.status() == Status.NOT_REMOVED)) {
            items.add(
                    new Item(
                            "transport",
                            "account-wide transport cleanup",
                            Status.NOT_REMOVED,
                            "a project or task removal failed; kept so surviving tasks can be found and talk"));
        } else {
            transports(dryRun, items, transports, rooms);
        }
        return new Result(
                List.copyOf(items),
                List.copyOf(keys),
                signer,
                refused,
                Kept.NONE,
                List.copyOf(rooms));
    }

    /**
     * Why the built-in project's tasks are not cleared without force, in the shape of any other
     * project's refusal: the running ones in one item, as that reason stands in the list already,
     * and each other task in its own.
     */
    private List<Item> builtInRefusals(final List<String> tasks) {
        final List<String> running = new ArrayList<>();
        final List<String> reasons = new ArrayList<>();
        for (final String task : tasks) {
            final TaskControl.Stopped refusal = new TaskControl(context).needsForce(task);
            if (refusal == null) continue;
            if (refusal.outcome() == TaskControl.Outcome.STILL_RUNNING) {
                running.add(task);
            } else {
                reasons.add("task " + task + " was not removed: " + refusal.why());
            }
        }
        if (!running.isEmpty()) {
            reasons.addFirst(
                    running.size() + " task(s) are still up: " + String.join(", ", running));
        }
        return reasons.stream()
                .map(
                        why ->
                                new Item(
                                        "project",
                                        DefaultProject.NAME,
                                        Status.NOT_REMOVED,
                                        why + FORCE_CLEARS))
                .toList();
    }

    /** Removes a task of the built-in project; one that fails leaves the others to go on. */
    private Item removed(final String task, final boolean force) {
        try {
            final TaskControl.Stopped stopped = new TaskControl(context).remove(task, false, force);
            return stopped.removed()
                    ? new Item("task", task, Status.REMOVED, "")
                    : new Item("task", task, Status.NOT_REMOVED, stopped.why());
        } catch (final RuntimeException ex) {
            failures.accept("task " + task, ex);
            return new Item("task", task, Status.NOT_REMOVED, reason(ex));
        }
    }

    /**
     * Clears what each transport keeps for the account, then what this machine kept of any
     * conversation: a project cleared before, or by hand, left its files behind, and the account
     * was said to have nothing to clear.
     */
    void transports(final boolean dryRun, final List<Item> items) {
        transports(
                dryRun,
                items,
                new TransportLifecycle(context, TransportDirectory.of(context.paths().messaging())),
                new ArrayList<>());
    }

    /** Uses endpoints captured before project cleanup removes their saved conversations. */
    void transports(
            final boolean dryRun,
            final List<Item> items,
            final TransportLifecycle lifecycle,
            final List<ClosedRoom> rooms) {
        final java.nio.file.Path kept = context.paths().xdg().state().resolve("transport");
        final java.util.Set<String> schemes =
                new java.util.TreeSet<>(
                        TransportDirectory.of(context.paths().messaging()).byName().keySet());
        if (Files.isDirectory(kept)) {
            try (java.util.stream.Stream<java.nio.file.Path> found = Files.list(kept)) {
                found.filter(Files::isDirectory)
                        .forEach(each -> schemes.add(each.getFileName().toString()));
            } catch (final IOException ex) {
                failures.accept(kept.toString(), ex);
                items.add(new Item("transport", kept.toString(), Status.NOT_REMOVED, reason(ex)));
            }
        }
        for (final String scheme : schemes) {
            final java.nio.file.Path files = kept.resolve(scheme);
            final boolean installed =
                    TransportDirectory.of(context.paths().messaging()).find(scheme) != null;
            final boolean other = holdsMore(files);
            final boolean names = holdsClosed(files);
            if (!installed && !other && !names) {
                continue;
            }
            if (dryRun) {
                if (!installed && !other) {
                    // Only the names of closed conversations are left, which no clear takes.
                    continue;
                }
                items.add(
                        new Item(
                                "transport",
                                "what the "
                                        + scheme
                                        + " transport and this machine keep for this"
                                        + " account",
                                Status.WOULD_REMOVE,
                                ""));
                continue;
            }
            // Read before the clear, which forgets the records that name each room's address.
            final List<ClosedRoom> closed = names ? closedRooms(lifecycle, scheme) : List.of();
            if (installed) {
                try {
                    lifecycle
                            .clear(scheme, null, Map.of())
                            .forEach(
                                    said ->
                                            items.add(
                                                    new Item(
                                                            "transport",
                                                            said,
                                                            Status.REMOVED,
                                                            "")));
                } catch (final TransportLifecycle.Refused ex) {
                    failures.accept("what the " + scheme + " transport keeps", ex);
                    items.add(
                            new Item(
                                    "transport",
                                    "what the " + scheme + " transport keeps for this account",
                                    Status.NOT_REMOVED,
                                    reason(ex)));
                }
            }
            if (other) {
                try {
                    forgetAllButClosed(files);
                    items.add(
                            new Item(
                                    "transport",
                                    "what this machine kept of its "
                                            + scheme
                                            + " conversations, "
                                            + files
                                            + ", but the names of the closed ones",
                                    Status.REMOVED,
                                    ""));
                } catch (final IOException ex) {
                    failures.accept(files.toString(), ex);
                    items.add(
                            new Item(
                                    "transport", files.toString(), Status.NOT_REMOVED, reason(ex)));
                }
            }
            // Named whether the removal went through or not, and when nothing else was left: the
            // rooms stay either way.
            for (final ClosedRoom room : closed) {
                // A project's clear of this run named it already.
                if (rooms.stream().noneMatch(named -> same(named, room))) {
                    rooms.add(room);
                }
            }
        }
    }

    /** Whether a transport's folder keeps the names of closed conversations. */
    private static boolean holdsClosed(final java.nio.file.Path files) {
        return TransportLifecycle.closedRecords().stream()
                .anyMatch(
                        kind ->
                                Files.exists(
                                        files.resolve(kind),
                                        java.nio.file.LinkOption.NOFOLLOW_LINKS));
    }

    /** Whether a transport's folder holds more than the names of its closed conversations. */
    private static boolean holdsMore(final java.nio.file.Path files) {
        if (!Files.isDirectory(files)) {
            return false;
        }
        try (java.util.stream.Stream<java.nio.file.Path> found = Files.list(files)) {
            return found.anyMatch(
                    each ->
                            !TransportLifecycle.closedRecords()
                                    .contains(each.getFileName().toString()));
        } catch (final IOException ex) {
            // Unlisted: the removal says why.
            return true;
        }
    }

    /**
     * Removes what a transport's folder holds but the names of its closed conversations, which no
     * clear takes since a closed name is never free again; the folder goes once it is empty.
     */
    private static void forgetAllButClosed(final java.nio.file.Path files) throws IOException {
        final List<java.nio.file.Path> each;
        try (java.util.stream.Stream<java.nio.file.Path> found = Files.list(files)) {
            each = found.toList();
        }
        for (final java.nio.file.Path path : each) {
            if (!TransportLifecycle.closedRecords().contains(path.getFileName().toString())) {
                AgentStaging.deleteTree(path);
                Files.deleteIfExists(path);
            }
        }
        try (java.util.stream.Stream<java.nio.file.Path> left = Files.list(files)) {
            if (left.findAny().isEmpty()) {
                Files.delete(files);
            }
        }
    }

    /** Whether two closed rooms are the same conversation's. */
    private static boolean same(final ClosedRoom one, final ClosedRoom other) {
        return one.transport().equals(other.transport())
                && one.project().equals(other.project())
                && one.conversation().equals(other.conversation())
                && one.why().equals(other.why());
    }

    private record ConversationSettings(String scheme, Map<String, Object> settings, String why) {}

    private List<ConversationSettings> conversationSettings(
            final Project project, final boolean dryRun) {
        final List<ConversationSettings> settings = new ArrayList<>();
        for (final String scheme : TaskChats.schemes(context, project)) {
            try {
                if (neverMade(project, scheme)) {
                    continue;
                }
                settings.add(
                        new ConversationSettings(
                                scheme,
                                dryRun ? Map.of() : TaskChats.leaving(context, project, scheme),
                                ""));
            } catch (final ProjectMembers.Withheld ex) {
                settings.add(new ConversationSettings(scheme, Map.of(), reason(ex)));
            }
        }
        return settings;
    }

    /**
     * Whether a project has no conversation to clear: it says nothing to the transport, and this
     * machine keeps nothing of one its tasks' starts named.
     */
    private boolean neverMade(final Project project, final String scheme)
            throws ProjectMembers.Withheld {
        try {
            ProjectMembers.leaving(context, project, scheme);
            return false;
        } catch (final ProjectMembers.NoConversation ex) {
            return new TaskConversations(context).chats(project).isEmpty();
        }
    }

    private void conversations(
            final Project project,
            final List<ConversationSettings> settings,
            final boolean dryRun,
            final List<Item> items,
            final List<ClosedRoom> rooms) {
        final TransportLifecycle shared = accountTransports;
        final TransportLifecycle lifecycle =
                shared != null
                        ? shared
                        : new TransportLifecycle(
                                context, TransportDirectory.of(context.paths().messaging()));
        for (final ConversationSettings each : settings) {
            final String scheme = each.scheme();
            final String what =
                    "what the "
                            + scheme
                            + " transport keeps for this login in the project's conversation, whose"
                            + " room stays, and what this machine kept for it";
            if (dryRun) {
                items.add(
                        new Item(
                                "conversation",
                                what,
                                Status.WOULD_REMOVE,
                                "",
                                scheme,
                                project.name()));
                continue;
            }
            if (!each.why().isEmpty()) {
                items.add(
                        new Item(
                                "conversation",
                                what,
                                Status.NOT_REMOVED,
                                each.why(),
                                scheme,
                                project.name()));
                continue;
            }
            // Read before the clear, which forgets the records that name each room's address.
            final List<ClosedRoom> closed = closedRooms(lifecycle, scheme, project);
            try {
                lifecycle
                        .clear(scheme, project.name(), each.settings())
                        .forEach(
                                said ->
                                        items.add(
                                                new Item(
                                                        "conversation",
                                                        said,
                                                        Status.REMOVED,
                                                        "",
                                                        scheme,
                                                        project.name())));
                items.add(
                        new Item("conversation", what, Status.REMOVED, "", scheme, project.name()));
            } catch (final TransportLifecycle.Refused ex) {
                failures.accept(what, ex);
                items.add(
                        new Item(
                                "conversation",
                                what,
                                Status.NOT_REMOVED,
                                reason(ex),
                                scheme,
                                project.name()));
            }
            // Named whether the clear went through or not: the rooms stay either way.
            rooms.addAll(closed);
        }
    }

    /**
     * The rooms of a project's closed conversations on a transport, each by its address where its
     * record holds one, else by its conversation's name; one that says why where they cannot be
     * read, since the rooms stay all the same.
     */
    private List<ClosedRoom> closedRooms(
            final TransportLifecycle lifecycle, final String scheme, final Project project) {
        try {
            return rooms(scheme, lifecycle.closedRooms(scheme, project.name()));
        } catch (final TransportLifecycle.Refused ex) {
            failures.accept("the closed conversations of " + project.name(), ex);
            return List.of(new ClosedRoom(scheme, "", "", "", reason(ex)));
        }
    }

    /** One room for each closed conversation on a transport, as its records name it. */
    private static List<ClosedRoom> rooms(
            final String scheme, final List<TransportLifecycle.Closed> closed) {
        return closed.stream()
                .map(
                        room ->
                                new ClosedRoom(
                                        scheme,
                                        room.project(),
                                        room.room(),
                                        room.conversation(),
                                        room.why()))
                .toList();
    }

    /**
     * The rooms of every closed conversation on a transport, as {@link #closedRooms(
     * TransportLifecycle, String, Project)} reads a project's.
     */
    private List<ClosedRoom> closedRooms(final TransportLifecycle lifecycle, final String scheme) {
        try {
            return rooms(scheme, lifecycle.closedRooms(scheme));
        } catch (final TransportLifecycle.Refused ex) {
            failures.accept("the closed conversations of the " + scheme + " transport", ex);
            return List.of(new ClosedRoom(scheme, "", "", "", reason(ex)));
        }
    }

    private List<LeftDeployKeys.Key> keys(
            final Project project, final boolean dryRun, final List<Item> items) {
        if (context.vault().exists() && context.opener().isEmpty()) {
            // Said as such: a locked vault answered no keys at all, silently, and a person took
            // that for none. Left for the person, not a failure: the rest of the clear goes on.
            // Once the project is cleared no later clear knows it, so "clear again" is said only
            // where the project is still there to clear.
            items.add(
                    new Item(
                            "deploy key",
                            "this machine's deploy keys for " + project.name(),
                            Status.FOR_A_PERSON,
                            dryRun
                                    ? "the vault is locked, so they were not read; unlock it and"
                                            + " clear again to forget them"
                                    : "the vault is locked, so they were not read or forgotten;"
                                            + " with the project cleared, no later clear finds"
                                            + " them unless it is added here again, and they stay"
                                            + " in the vault until 'porelo vault clear' removes"
                                            + " it with all it holds"));
            return List.of();
        }
        final List<LeftDeployKeys.Key> keys =
                dryRun
                        ? LeftDeployKeys.held(context, project)
                        : LeftDeployKeys.forget(context, project);
        for (final LeftDeployKeys.Key key : keys) {
            items.add(
                    new Item(
                            "deploy key",
                            "'" + key.title() + "' " + key.fingerprint() + " on " + key.upstream(),
                            Status.FOR_A_PERSON,
                            "the forge still grants access by it; remove it there"));
        }
        return keys;
    }

    private String signer(final String project, final List<Item> items) {
        if (!Files.isRegularFile(context.paths().messaging().messageKey())) {
            return "";
        }
        final String machine = "porelo@" + MachineName.hostName();
        final String line;
        try {
            line =
                    HostKey.allowedSignersLine(
                            HostKey.loadOrCreate(context.paths().messaging().messageKey(), machine),
                            machine);
        } catch (final IOException ex) {
            items.add(
                    new Item(
                            "signer",
                            machine,
                            Status.NOT_REMOVED,
                            "this machine's message key cannot be read: " + reason(ex)));
            return "";
        }
        items.add(
                new Item(
                        "signer",
                        machine + " in " + project + "'s machine-signers",
                        Status.FOR_A_PERSON,
                        "where it is listed, a signed commit in the project's repository removes it"));
        return line;
    }
}
