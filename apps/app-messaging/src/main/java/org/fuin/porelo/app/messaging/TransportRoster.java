package org.fuin.porelo.app.messaging;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.account.OrganizationProjects;
import org.fuin.porelo.app.mailbox.TransportDirectory;
import org.fuin.porelo.app.messaging.TransportLifecycle.Conversation;
import org.fuin.porelo.app.messaging.TransportLifecycle.Refused;
import org.fuin.porelo.app.model.ProjectMembers;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.project.ContainerName;
import org.fuin.porelo.vault.VaultFile;
import org.fuin.porelo.wire.Directories;
import org.jspecify.annotations.Nullable;

/** The transport records of each conversation and the people and tasks they name. */
final class TransportRoster {
    private final TransportLifecycle.Parts parts;
    private final TransportDirectory transports;
    private final TransportRun execution;

    TransportRoster(
            TransportLifecycle.Parts parts, TransportDirectory transports, TransportRun execution) {
        this.parts = parts;
        this.transports = transports;
        this.execution = execution;
    }

    /**
     * Returns the names held, with each task enrolled before names were recorded holding the one
     * its enroll was given then, "Agent" and its short name: the room still shows it so.
     */
    Map<String, String> heldWithEarlier(String project, Map<String, String> held, Path addresses) {
        final Map<String, String> all = new LinkedHashMap<>(held);
        for (final String enrolled : names(addresses).keySet()) {
            final String then = agentName(parts.recipients().task(enrolled, project));
            if (then != null) {
                all.putIfAbsent(enrolled, then);
            }
        }
        return all;
    }

    /** What a transport announces when its enroll takes the name the room shows for a task. */
    static final String DISPLAY = "display";

    /** The most characters a name the room shows may have. */
    private static final int DISPLAY_LENGTH = 64;

    /** An agent's name as a room may show it: lowercase words joined by hyphens. */
    private static final java.util.regex.Pattern AGENT =
            java.util.regex.Pattern.compile("[a-z0-9]+(-[a-z0-9]+)*");

    /**
     * Returns the name a task is to be shown by in its project's room: "Agent" and its own name
     * ("Agent Pi" for the task {@code pi}, whatever agent runs it), the name a line headed for it
     * reaches; the agent's name follows in brackets only where another task of the project holds
     * the first. A task that holds a name keeps it, unless it is the agent-name form it was given
     * before the room showed tasks by their own names.
     *
     * @param task The verified logical task.
     * @param container The actual container.
     * @param agent The task's agent, or {@code null} when it is not known.
     * @param held The names the project's enrolled tasks hold, by container.
     * @return It, or {@code null} when no name fits that no other task holds.
     */
    static @Nullable String display(
            final @Nullable String task,
            final String container,
            final @Nullable String agent,
            final Map<String, String> held) {
        final String agentForm =
                agent != null && AGENT.matcher(agent).matches() ? capitalized(agent) : null;
        final String named = agentName(task);
        final java.util.Set<String> others = new java.util.HashSet<>();
        held.forEach(
                (other, name) -> {
                    if (!other.equals(container)) {
                        others.add(name.toLowerCase(java.util.Locale.ROOT));
                    }
                });
        final String own = held.get(container);
        // A name the task holds stays, unless another task holds it too or it is the agent's form
        // the room gave before it showed tasks by their own names.
        if (own != null
                && !others.contains(own.toLowerCase(java.util.Locale.ROOT))
                && !earlierForm(task, agent, own)) {
            return own;
        }
        // A container of another form has no name of its own to show: then its agent's, as before.
        final String first = named != null ? named : agentForm;
        if (first == null || first.length() > DISPLAY_LENGTH) {
            return null;
        }
        if (!others.contains(first.toLowerCase(java.util.Locale.ROOT))) {
            return first;
        }
        final String within =
                named != null && agentForm != null
                        ? agentForm.substring("Agent ".length())
                        : task == null || task.isEmpty() ? container : task;
        // Numbered where two short names cut to one: a task shown by no name of its own is shown
        // by its account, which no head names.
        for (int number = 1; number <= held.size() + 1; number++) {
            final String suffix = number == 1 ? "" : "-" + number;
            final String before =
                    ContainerName.shortened(
                            first, DISPLAY_LENGTH - " ()".length() - suffix.length() - 1);
            final int room = DISPLAY_LENGTH - before.length() - " ()".length();
            final String cut = ContainerName.shortened(within, room - suffix.length());
            if (cut.isEmpty()) {
                return null;
            }
            final String second = before + " (" + cut + suffix + ")";
            if (!others.contains(second.toLowerCase(java.util.Locale.ROOT))) {
                return second;
            }
        }
        return null;
    }

    /**
     * Says whether a name a task holds is the agent's form the room gave it before it showed tasks
     * by their own names: "Agent Scout" for a task not called scout, or "Agent Scout (fix)" with
     * its short name in lower case. A name the room gives now, or one a person chose, is not.
     *
     * @param task The verified logical task.
     * @param agent The task's agent, or {@code null} when it is not known.
     * @param own The name it holds.
     * @return {@code true} when the task is to be given its own name instead.
     */
    static boolean earlierForm(
            final @Nullable String task, final @Nullable String agent, final String own) {
        final String agentForm =
                agent != null && AGENT.matcher(agent).matches() ? capitalized(agent) : null;
        final String named = agentName(task);
        if (agentForm == null || named == null) {
            return false;
        }
        if (own.equals(agentForm)) {
            return !own.equals(named);
        }
        final String start = agentForm + " (";
        return own.startsWith(start)
                && own.length() > start.length()
                && !Character.isUpperCase(own.charAt(start.length()));
    }

    /** Returns the room name for a verified logical task, without decoding a container. */
    static @Nullable String agentName(final @Nullable String task) {
        if (task == null || !task.matches(org.fuin.porelo.core.project.Project.TASK_NAME_PATTERN)) {
            return null;
        }
        final String shown = capitalized(task);
        return shown.length() <= DISPLAY_LENGTH ? shown : null;
    }

    /** Returns "Agent" and a hyphenated name with each word capitalized, preserving empty words. */
    private static String capitalized(final String name) {
        final StringBuilder shown = new StringBuilder("Agent ");
        final String[] words = name.split("-", -1);
        for (int i = 0; i < words.length; i++) {
            if (i > 0) {
                shown.append('-');
            }
            if (!words[i].isEmpty()) {
                shown.append(Character.toUpperCase(words[i].charAt(0)))
                        .append(words[i], 1, words[i].length());
            }
        }
        return shown.toString();
    }

    /**
     * Returns the names the room shows for a project's enrolled tasks, as their enroll chose them.
     *
     * @param scheme The transport.
     * @param chat The conversation.
     * @return Task container to its name; empty when none was given one.
     */
    Map<String, String> displays(String scheme, Chat chat) {
        return names(displaysFile(scheme, chat));
    }

    /**
     * Returns the recorded room displays a wake can use without asking a transport or the vault.
     */
    List<String> displayNames(
            final String project, final @Nullable Chat chat, final String container)
            throws IOException {
        final Path directory = parts.paths().get().xdg().state().resolve("transport");
        if (chat == null || !Files.isDirectory(directory)) {
            return TaskRecipients.displays(
                    parts.recipients().task(container, project), container, Map.of());
        }
        try (var schemes = Files.list(directory)) {
            final List<Map<String, String>> rooms =
                    schemes.filter(Files::isDirectory)
                            .map(path -> path.getFileName().toString())
                            .filter(
                                    scheme ->
                                            Files.isRegularFile(state(scheme, chat))
                                                    || Files.isRegularFile(
                                                            displaysFile(scheme, chat))
                                                    || Files.isRegularFile(
                                                            addressesFile(scheme, chat)))
                            .map(scheme -> displays(scheme, chat))
                            .toList();
            return rooms.isEmpty()
                    ? TaskRecipients.displays(
                            parts.recipients().task(container, project), container, Map.of())
                    : rooms.stream()
                            .flatMap(
                                    room ->
                                            TaskRecipients.displays(
                                                    parts.recipients().task(container, project),
                                                    container,
                                                    room)
                                                    .stream())
                            .distinct()
                            .toList();
        }
    }

    /**
     * Returns how each enrolled task of a project is named in its conversation, as {@code enroll}
     * said.
     *
     * @param scheme The transport.
     * @param project The project.
     * @return Task container to its address; empty when the transport named none.
     */
    Map<String, String> addresses(String scheme, Chat chat) {
        return names(addressesFile(scheme, chat));
    }

    /**
     * Returns who has joined a project's conversation, as {@code join} named their account.
     *
     * @param scheme The transport.
     * @param project The project.
     * @return Person to their account.
     */
    Map<String, String> people(String scheme, Chat chat) {
        return names(peopleFile(scheme, chat));
    }

    /**
     * Returns the members of an organization's project, where the transport hands over persons'
     * words and they are kept in the room: by its members verb, or by the host on its own server.
     * Their words are then taken without a join.
     *
     * @param scheme The transport.
     * @param project The project.
     * @return Their host accounts; empty where the transport hands over no persons' words, or the
     *     project is no organization's placed here.
     */
    java.util.Set<String> persons(String scheme, String project) {
        final Path adapter = transports.find(scheme);
        if (adapter == null) {
            return java.util.Set.of();
        }
        final TransportDescription described = execution.description(adapter);
        if (!described.takes(TransportConversations.PERSONS)) {
            return java.util.Set.of();
        }
        try {
            if (described.offers("members")) {
                return parts.admitted().apply(project);
            }
            // A project a host places, on this machine's own server, where the transport offers no
            // members verb: asking for one there heard nobody.
            // Only the host's file says so, never this account's own record, which it may write
            // and which a lock-out leaves behind.
            return ProjectMembers.admittedOnTheHost(
                    new OrganizationProjects(
                            parts.paths().get().projects().organizationProjects(),
                            parts.hostFiles().get()),
                    parts.project().apply(project),
                    scheme);
        } catch (ProjectMembers.Withheld | RuntimeException ex) {
            // An unreadable admission decision grants nobody access by their host account.
            return java.util.Set.of();
        }
    }

    /**
     * Returns who is heard in a project's conversation now: who joined, and each person taken by
     * their host account while the project's members still names them. Who was taken is kept apart
     * from who joined, so a person the file drops is heard no more and answered no more at once,
     * and a later join is never undone by it.
     *
     * @param scheme The transport.
     * @param project The project.
     * @param persons The project's admitted members, as {@link #persons} read them.
     * @return Person to their account.
     */
    Map<String, String> heard(String scheme, Chat chat, java.util.Set<String> persons) {
        final Map<String, String> people = admittedJoins(scheme, chat);
        // Unreadable, it names nobody: only admitted joins are heard.
        names(takenFile(scheme, chat))
                .forEach(
                        (person, user) -> {
                            if (persons.contains(person)
                                    && !people.containsKey(person)
                                    && !people.containsValue(user)) {
                                people.put(person, user);
                            }
                        });
        return people;
    }

    /** A join counts only while admitted; its record stays for a later unlock. */
    private Map<String, String> admittedJoins(String scheme, Chat chat) {
        final Map<String, String> people = new LinkedHashMap<>(people(scheme, chat));
        if (people.isEmpty()) {
            return people;
        }
        try {
            if (parts.listed().test(chat.project())) {
                people.keySet().retainAll(parts.admitted().apply(chat.project()));
            }
            return people;
        } catch (ProjectMembers.Withheld | RuntimeException ex) {
            // An unreadable access decision cannot count as permission to hear a joined account.
            return new LinkedHashMap<>();
        }
    }

    /**
     * Returns who is heard in a project's conversation, reading the persons only when somebody was
     * taken by their host account: a listing of who joined never runs the transport.
     *
     * @param scheme The transport.
     * @param project The project.
     * @return Person to their account.
     */
    Map<String, String> heard(String scheme, Chat chat) {
        if (!Files.exists(takenFile(scheme, chat))) {
            return admittedJoins(scheme, chat);
        }
        return heard(scheme, chat, persons(scheme, chat.project()));
    }

    /**
     * Keeps the account a person writes under, the first time they are taken by their host account,
     * so a task can answer them; apart from who joined, under a lock of its own.
     *
     * @param scheme The transport.
     * @param project The project.
     * @param person Their host account.
     * @param user The account the conversation knows them by.
     */
    void remember(String scheme, Chat chat, String person, String user) {
        final Path taken = takenFile(scheme, chat);
        try {
            Directories.create(taken.getParent());
            FileLocks.holding(
                    lockOf(taken),
                    () -> {
                        final Map<String, String> kept = new LinkedHashMap<>(names(taken));
                        if (!kept.containsKey(person) && !kept.containsValue(user)) {
                            kept.put(person, user);
                            whole(taken, Json.write(kept));
                        }
                        return Boolean.TRUE;
                    });
        } catch (IOException ex) {
            // Taken all the same; only answering them by name waits for the next time.
        }
    }

    static Path lockOf(Path file) {
        return file.resolveSibling("." + file.getFileName() + ".lock");
    }

    Path takenFile(String scheme, Chat chat) {
        return chat.file(directory(scheme).resolve("taken"));
    }

    Path peopleFile(String scheme, Chat chat) {
        return chat.file(directory(scheme).resolve("members"));
    }

    Path displaysFile(String scheme, Chat chat) {
        return chat.file(directory(scheme).resolve("displays"));
    }

    /** Each task whose enroll said it leaves its room when it stops. */
    Path leavesFile(String scheme, Chat chat) {
        return chat.file(directory(scheme).resolve("leaves"));
    }

    /** Each task's container and the name it was enrolled under, where the two differ. */
    Path enrolledFile(String scheme, Chat chat) {
        return chat.file(directory(scheme).resolve("enrolled"));
    }

    Path addressesFile(String scheme, Chat chat) {
        return chat.file(directory(scheme).resolve("addresses"));
    }

    static Map<String, String> names(Path file) {
        if (!Files.isRegularFile(file)) {
            return Map.of();
        }
        try {
            if (Json.parse(Files.readString(file, StandardCharsets.UTF_8))
                    instanceof Map<?, ?> read) {
                final Map<String, String> names = new LinkedHashMap<>();
                read.forEach((key, value) -> names.put(String.valueOf(key), String.valueOf(value)));
                return names;
            }
        } catch (IOException | RuntimeException ex) {
            // Unreadable: nobody is named.
        }
        return Map.of();
    }

    /**
     * Returns the tasks enrolled at a transport in a project: those this machine keeps a name, an
     * address or secrets for.
     *
     * @param scheme The transport.
     * @param project The project.
     * @return The tasks' containers, sorted.
     */
    java.util.Set<String> enrolled(
            String scheme, Chat chat, java.util.function.Predicate<String> owns) {
        final java.util.Set<String> tasks =
                new java.util.TreeSet<>(names(addressesFile(scheme, chat)).keySet());
        tasks.addAll(names(displaysFile(scheme, chat)).keySet());
        tasks.addAll(names(enrolledFile(scheme, chat)).keySet());
        final Optional<VaultFile.Opener> opener = parts.opener().get();
        if (opener.isPresent() && parts.vault().get().exists()) {
            final String prefix = entry(scheme, "task/");
            try {
                for (final String name :
                        parts.cache().read(parts.vault().get(), opener.get()).keySet()) {
                    if (name.startsWith(prefix) && owns.test(name.substring(prefix.length()))) {
                        tasks.add(name.substring(prefix.length()));
                    }
                }
            } catch (org.fuin.porelo.vault.VaultException ex) {
                // What the files name is still swept; the secrets' own are at the next sweep.
            }
        }
        return tasks;
    }

    /** Frees the name a retired task held in the room, under the addresses file's lock. */
    void release(String scheme, Chat chat, String task) {
        final Path shown = displaysFile(scheme, chat);
        if (!Files.isRegularFile(shown)
                && !Files.isRegularFile(addressesFile(scheme, chat))
                && !Files.isRegularFile(enrolledFile(scheme, chat))) {
            return;
        }
        try {
            FileLocks.holding(
                    lockOf(addressesFile(scheme, chat)),
                    () -> {
                        final Map<String, String> held = new LinkedHashMap<>(names(shown));
                        if (held.remove(task) != null) {
                            whole(shown, Json.write(held));
                        }
                        // Its address too: a task enrolled before names were recorded holds by it.
                        final Path file = addressesFile(scheme, chat);
                        final Map<String, String> addresses = new LinkedHashMap<>(names(file));
                        if (addresses.remove(task) != null) {
                            whole(file, Json.write(addresses));
                        }
                        final Path enrolled = enrolledFile(scheme, chat);
                        final Map<String, String> named = new LinkedHashMap<>(names(enrolled));
                        if (named.remove(task) != null) {
                            whole(enrolled, Json.write(named));
                        }
                        final Path leaving = leavesFile(scheme, chat);
                        final Map<String, String> leavers = new LinkedHashMap<>(names(leaving));
                        if (leavers.remove(task) != null) {
                            whole(leaving, Json.write(leavers));
                        }
                        return Boolean.TRUE;
                    });
        } catch (IOException ex) {
            // Held a while longer: a name kept too long is shown with the short name, never twice.
        }
    }

    /** What the record of a conversation names the login whose setup made it under. */
    private static final String MADE_BY = "madeBy";

    /**
     * Keeps what a setup said of a conversation, and the login of the setup that made it: the first
     * that kept it, which every later setup leaves as it is.
     *
     * @param scheme The transport.
     * @param chat The conversation.
     * @param conversation What the setup said.
     * @param login This account's login, or "" when it is none a transport takes.
     * @throws Refused If it cannot be recorded.
     */
    void remember(String scheme, Chat chat, Conversation conversation, String login)
            throws Refused {
        final String made = madeBy(scheme, chat);
        final Map<String, Object> written = new LinkedHashMap<>();
        written.put("conversation", conversation.conversation());
        written.put("reaches", conversation.reaches());
        written.put("login", conversation.login());
        written.put("admitted", conversation.admitted());
        written.put("address", conversation.address());
        written.put("room", conversation.room());
        written.put(MADE_BY, made.isEmpty() ? login : made);
        try {
            final Path file = state(scheme, chat);
            Directories.create(file.getParent());
            whole(file, Json.write(written));
        } catch (IOException ex) {
            throw new Refused("the " + chat + " cannot be recorded: " + ex.getMessage(), 0);
        }
    }

    /**
     * Returns the login whose setup made a conversation, as its record keeps it.
     *
     * @param scheme The transport.
     * @param chat The conversation.
     * @return It, or "" when the record names none.
     */
    String madeBy(String scheme, Chat chat) {
        final Path file = state(scheme, chat);
        if (!Files.isRegularFile(file)) {
            return "";
        }
        try {
            if (Json.parse(Files.readString(file, StandardCharsets.UTF_8)) instanceof Map<?, ?> read
                    && read.get(MADE_BY) instanceof String login) {
                return login;
            }
        } catch (IOException | RuntimeException ex) {
            // Unreadable: the record names nobody.
        }
        return "";
    }

    /**
     * Writes a file beside itself and renames it in: a pass reading it while a task's start writes
     * it would find it half written, and read it as no conversation and nobody's address.
     */
    static void whole(final Path file, final String text) throws IOException {
        final Path staged =
                Files.createTempFile(file.getParent(), "." + file.getFileName(), ".tmp");
        try {
            Files.writeString(staged, text, StandardCharsets.UTF_8);
            Files.move(
                    staged,
                    file,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    Path state(String scheme, Chat chat) {
        return chat.file(chats(directory(scheme)));
    }

    /** Where what each setup said is kept, by project and conversation. */
    static Path chats(Path directory) {
        return directory.resolve("chats");
    }

    /** Every kind of record kept in one file for each conversation. */
    private static final List<String> KINDS =
            List.of("chats", "addresses", "displays", "enrolled", "leaves", "members", "taken");

    /** Returns every project this machine keeps something of a conversation of, by name. */
    List<String> projects(String scheme) {
        final java.util.Set<String> names = new java.util.TreeSet<>();
        for (final String kind : KINDS) {
            final Path kept = directory(scheme).resolve(kind);
            if (!Files.isDirectory(kept)) {
                continue;
            }
            try (var files = Files.list(kept)) {
                files.filter(Files::isDirectory)
                        .map(path -> path.getFileName().toString())
                        // A directory Porelo did not make names no project.
                        .filter(
                                name ->
                                        name.matches(
                                                org.fuin.porelo.core.project.Project.NAME_PATTERN))
                        .forEach(names::add);
            } catch (IOException ex) {
                throw new java.io.UncheckedIOException(
                        "Cannot read the projects of the " + scheme + " transport", ex);
            }
        }
        return List.copyOf(names);
    }

    /** Returns the conversations of a project this machine keeps something of, by name. */
    List<Chat> chats(String scheme, String project) {
        final java.util.Set<String> names = new java.util.TreeSet<>();
        for (final String kind : KINDS) {
            final Path kept = directory(scheme).resolve(kind).resolve(project);
            if (!Files.isDirectory(kept)) {
                continue;
            }
            try (var files = Files.list(kept)) {
                files.map(path -> path.getFileName().toString())
                        .filter(name -> !name.startsWith(".") && name.endsWith(".json"))
                        .map(name -> name.substring(0, name.length() - 5))
                        // A file Porelo did not write names no conversation.
                        .filter(
                                name ->
                                        org.fuin.porelo.app.kernel.ConversationName.PATTERN
                                                .matcher(name)
                                                .matches())
                        .forEach(names::add);
            } catch (IOException ex) {
                throw new java.io.UncheckedIOException(
                        "Cannot read the conversations of " + project, ex);
            }
        }
        return names.stream().map(name -> new Chat(project, name)).toList();
    }

    /**
     * Where the names of a project's closed conversations are kept: one file for the project, never
     * a kind {@link #chats} lists, and left in place by {@link #forget}, since a closed name is
     * never free again.
     */
    Path retiredFile(String scheme, String project) {
        return directory(scheme).resolve("retired").resolve(project + ".json");
    }

    /** Where the conversations of a project whose close is to be tried again are kept. */
    Path closingFile(String scheme, String project) {
        return directory(scheme).resolve("closing").resolve(project + ".json");
    }

    /**
     * Where the conversations of a project are kept that the transport closed while what Porelo
     * keeps of them is not all taken down yet: refused as a closed name is, and finished at the
     * next removal of a task of the project without asking the transport again.
     */
    Path closedFile(String scheme, String project) {
        return directory(scheme).resolve("closed").resolve(project + ".json");
    }

    /**
     * Returns the names of a project's closed conversations, those whose record is still to be
     * finished included.
     *
     * @param scheme The transport.
     * @param project The project.
     * @return Them, empty when none was closed.
     * @throws IOException If a record cannot be read: a name it may hold is then refused too.
     */
    java.util.Set<String> retired(String scheme, String project) throws IOException {
        final java.util.Set<String> names =
                new java.util.TreeSet<>(listed(retiredFile(scheme, project)));
        names.addAll(listed(closedFile(scheme, project)));
        return names;
    }

    /**
     * Returns the room of each of a project's closed conversations, as the last setup of it named
     * the room: read before {@link #forget} takes the record that names it.
     *
     * @param scheme The transport.
     * @param project The project.
     * @return Each closed conversation, with its room or "" where no record names one; and one that
     *     says why for the names that are no conversation's, which name no file to read.
     * @throws IOException If the record of closed names cannot be read.
     */
    List<TransportLifecycle.Closed> closedRooms(String scheme, String project) throws IOException {
        final List<TransportLifecycle.Closed> rooms = new ArrayList<>();
        int unnamed = 0;
        for (final String name : retired(scheme, project)) {
            if (!org.fuin.porelo.app.kernel.ConversationName.PATTERN.matcher(name).matches()) {
                unnamed++;
                continue;
            }
            rooms.add(
                    new TransportLifecycle.Closed(
                            project, name, room(state(scheme, new Chat(project, name))), ""));
        }
        if (unnamed > 0) {
            // Said, never shown: the name is no conversation's, and whoever wrote it chose it.
            rooms.add(
                    new TransportLifecycle.Closed(
                            project,
                            "",
                            "",
                            "its record of closed conversations holds "
                                    + unnamed
                                    + (unnamed == 1 ? " name that is" : " names that are")
                                    + " no conversation's name"));
        }
        return rooms;
    }

    /**
     * Returns the projects that have a closed conversation on a transport, those whose record is
     * still to be finished included.
     *
     * @param scheme The transport.
     * @return Them, by name; empty when none has.
     * @throws IOException If the folder of either record cannot be listed.
     */
    List<String> closedProjects(String scheme) throws IOException {
        final java.util.Set<String> projects = new java.util.TreeSet<>();
        for (final String kind : CLOSED) {
            final Path kept = directory(scheme).resolve(kind);
            if (!Files.isDirectory(kept, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                continue;
            }
            try (var files = Files.list(kept)) {
                files.map(path -> path.getFileName().toString())
                        .filter(name -> name.endsWith(".json"))
                        .map(name -> name.substring(0, name.length() - 5))
                        // A file Porelo did not write names no project.
                        .filter(
                                name ->
                                        name.matches(
                                                org.fuin.porelo.core.project.Project.NAME_PATTERN))
                        .forEach(projects::add);
            }
        }
        return List.copyOf(projects);
    }

    /**
     * The folders under a transport's records that keep the names of closed conversations, which no
     * clear takes: a closed name is never free again.
     */
    static final List<String> CLOSED = List.of("retired", "closed");

    /** The room a conversation's record names, or "" when it names none or cannot be read. */
    private static String room(final Path file) {
        if (!Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            return "";
        }
        try {
            if (Json.parse(Files.readString(file, StandardCharsets.UTF_8)) instanceof Map<?, ?> read
                    && read.get("room") instanceof String room) {
                return room;
            }
        } catch (IOException | RuntimeException ex) {
            // Unreadable: the conversation is named by its name instead.
        }
        return "";
    }

    /**
     * Returns the names of a project's conversations the transport closed whose record is still to
     * be finished.
     *
     * @param scheme The transport.
     * @param project The project.
     * @return Them.
     * @throws IOException If the record cannot be read.
     */
    java.util.Set<String> closed(String scheme, String project) throws IOException {
        return listed(closedFile(scheme, project));
    }

    /**
     * Returns the conversations of a project whose close is to be tried again, or whose record is
     * to be finished.
     *
     * @param scheme The transport.
     * @param project The project.
     * @return Them; empty when none is.
     * @throws IOException If a record cannot be read, naming its file: a pending close is never
     *     dropped unsaid.
     */
    List<Chat> closing(String scheme, String project) throws IOException {
        final java.util.Set<String> names =
                new java.util.TreeSet<>(listed(closingFile(scheme, project)));
        names.addAll(listed(closedFile(scheme, project)));
        return names.stream()
                .filter(
                        name ->
                                org.fuin.porelo.app.kernel.ConversationName.PATTERN
                                        .matcher(name)
                                        .matches())
                .map(name -> new Chat(project, name))
                .toList();
    }

    /**
     * Records a conversation as closed, so its name is refused from then on.
     *
     * @param scheme The transport.
     * @param chat The conversation.
     * @throws IOException If it cannot be recorded.
     */
    void retire(String scheme, Chat chat) throws IOException {
        change(retiredFile(scheme, chat.project()), chat.name(), true);
    }

    /**
     * Records whether a conversation's close is to be tried again.
     *
     * @param scheme The transport.
     * @param chat The conversation.
     * @param pending Whether it is.
     * @throws IOException If it cannot be recorded.
     */
    void closing(String scheme, Chat chat, boolean pending) throws IOException {
        pending(closingFile(scheme, chat.project()), chat, pending);
    }

    /**
     * Records whether the transport closed a conversation whose record is still to be finished.
     *
     * @param scheme The transport.
     * @param chat The conversation.
     * @param pending Whether it is.
     * @throws IOException If it cannot be recorded.
     */
    void closed(String scheme, Chat chat, boolean pending) throws IOException {
        pending(closedFile(scheme, chat.project()), chat, pending);
    }

    private static void pending(Path file, Chat chat, boolean pending) throws IOException {
        if (!pending && !Files.exists(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        change(file, chat.name(), pending);
    }

    /** Adds a name to a list kept in a file, or takes it out, under the file's own lock. */
    private static void change(Path file, String name, boolean add) throws IOException {
        Directories.create(file.getParent());
        FileLocks.holding(
                lockOf(file),
                () -> {
                    final java.util.Set<String> names = new java.util.TreeSet<>(listed(file));
                    if (add ? names.add(name) : names.remove(name)) {
                        whole(file, Json.write(new ArrayList<>(names)));
                    }
                    return Boolean.TRUE;
                });
    }

    /** Reads a list of names kept in a file; none when there is no file. */
    private static java.util.Set<String> listed(Path file) throws IOException {
        if (!Files.exists(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            return java.util.Set.of();
        }
        // A link is not followed: what it leads to is no record Porelo wrote.
        if (!Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException(file + " is not a list of names");
        }
        final Object read;
        try {
            read = Json.parse(Files.readString(file, StandardCharsets.UTF_8));
        } catch (IOException ex) {
            throw new IOException(file + " cannot be read: " + ex.getMessage(), ex);
        } catch (RuntimeException ex) {
            // Its parser's words are not passed on: they quote what the file holds.
            throw new IOException(file + " is not a list of names", ex);
        }
        if (!(read instanceof List<?> names)) {
            throw new IOException(file + " is not a list of names");
        }
        final java.util.Set<String> listed = new java.util.TreeSet<>();
        names.forEach(name -> listed.add(String.valueOf(name)));
        return listed;
    }

    /** Says whether a task of a conversation still holds a name in it, as its enroll recorded. */
    boolean held(String scheme, Chat chat) {
        return !names(addressesFile(scheme, chat)).isEmpty()
                || !names(displaysFile(scheme, chat)).isEmpty()
                || !names(enrolledFile(scheme, chat)).isEmpty();
    }

    /** Returns the conversation a task is enrolled in, as its enroll recorded it. */
    @Nullable Chat enrolledIn(String scheme, String project, String task) {
        for (final Chat chat : chats(scheme, project)) {
            if (names(enrolledFile(scheme, chat)).containsKey(task)) {
                return chat;
            }
        }
        return null;
    }

    /**
     * Removes every record of a project's conversations, the closes still to be tried among them;
     * the names of its closed conversations stay, since a closed name is never free again.
     */
    void forget(String scheme, String project) throws IOException {
        final Path closing = closingFile(scheme, project);
        Files.deleteIfExists(closing);
        Files.deleteIfExists(lockOf(closing));
        final List<String> kinds = new ArrayList<>(KINDS);
        kinds.add("inbound");
        for (final String kind : kinds) {
            final Path kept = directory(scheme).resolve(kind).resolve(project);
            if (!Files.exists(kept, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                continue;
            }
            // Not following links: a link in it is removed, never what it points to.
            try (var walk = Files.walk(kept)) {
                for (final Path path : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(path);
                }
            }
        }
    }

    private Path directory(String scheme) {
        return parts.paths().get().xdg().state().resolve("transport").resolve(scheme);
    }

    /** The same, for an account scope that was already worked out. */
    Map<String, String> given(
            String scheme,
            Chat chat,
            String accountScope,
            java.util.function.BiFunction<String, String, Map<String, String>> secrets) {
        final Map<String, String> given = new LinkedHashMap<>(secrets.apply(scheme, accountScope));
        given.putAll(secrets.apply(scheme, chat.scope()));
        return given;
    }

    static String entry(String scheme, String scope) {
        return TaskSecrets.TRANSPORT_PREFIX + scheme + "/" + scope;
    }
}
