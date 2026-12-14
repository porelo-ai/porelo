package org.fuin.porelo.app.messaging;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import org.fuin.porelo.app.base.FileLocks;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.TransportDirectory;
import org.fuin.porelo.app.messaging.TransportLifecycle.Conversation;
import org.fuin.porelo.app.messaging.TransportLifecycle.Refused;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.OrganizationProjects;
import org.fuin.porelo.app.model.ProjectMembers;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.runtime.ContainerName;
import org.fuin.porelo.vault.VaultFile;
import org.fuin.porelo.wire.Directories;
import org.fuin.porelo.wire.Json;
import org.jspecify.annotations.Nullable;

/** The per-project transport records and the people and tasks they name. */
final class TransportRoster {
    private final PoreloContext context;
    private final Supplier<VaultFile> vault;
    private final TransportDirectory transports;
    private final Path hostFiles;
    private final TransportRun execution;

    TransportRoster(
            PoreloContext context,
            Supplier<VaultFile> vault,
            TransportDirectory transports,
            Path hostFiles,
            TransportRun execution) {
        this.context = context;
        this.vault = vault;
        this.transports = transports;
        this.hostFiles = hostFiles;
        this.execution = execution;
    }

    /**
     * Returns the names held, with each task enrolled before names were recorded holding the one
     * its enroll was given then, "Agent" and its short name: the room still shows it so.
     */
    Map<String, String> heldWithEarlier(String project, Map<String, String> held, Path addresses) {
        final Map<String, String> all = new LinkedHashMap<>(held);
        for (final String enrolled : names(addresses).keySet()) {
            final String then = agentName(TaskRecipients.task(context, enrolled, project));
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
     * @param project The project.
     * @return Task container to its name; empty when none was given one.
     */
    Map<String, String> displays(String scheme, String project) {
        return names(displaysFile(scheme, project));
    }

    /**
     * Returns the recorded room displays a wake can use without asking a transport or the vault.
     */
    List<String> displayNames(final String project, final String container) throws IOException {
        final Path directory = context.paths().xdg().state().resolve("transport");
        if (!Files.isDirectory(directory)) {
            return TaskRecipients.displays(
                    TaskRecipients.task(context, container, project), container, Map.of());
        }
        try (var schemes = Files.list(directory)) {
            final List<Map<String, String>> rooms =
                    schemes.filter(Files::isDirectory)
                            .map(path -> path.getFileName().toString())
                            .filter(
                                    scheme ->
                                            Files.isRegularFile(state(scheme, project))
                                                    || Files.isRegularFile(
                                                            displaysFile(scheme, project))
                                                    || Files.isRegularFile(
                                                            addressesFile(scheme, project)))
                            .map(scheme -> displays(scheme, project))
                            .toList();
            return rooms.isEmpty()
                    ? TaskRecipients.displays(
                            TaskRecipients.task(context, container, project), container, Map.of())
                    : rooms.stream()
                            .flatMap(
                                    room ->
                                            TaskRecipients.displays(
                                                    TaskRecipients.task(
                                                            context, container, project),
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
    Map<String, String> addresses(String scheme, String project) {
        return names(addressesFile(scheme, project));
    }

    /**
     * Returns who has joined a project's conversation, as {@code join} named their account.
     *
     * @param scheme The transport.
     * @param project The project.
     * @return Person to their account.
     */
    Map<String, String> people(String scheme, String project) {
        return names(peopleFile(scheme, project));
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
                return ProjectMembers.admitted(context, project);
            }
            // Kept in the room by the host on its own server, where the transport offers no
            // members verb: asking for one there heard nobody.
            // Only the host's file says so, never this account's own record, which it may write
            // and which a lock-out leaves behind.
            return ProjectMembers.admittedOnTheHost(
                    new OrganizationProjects(
                            context.paths().projects().organizationProjects(), hostFiles),
                    GateSupport.byName(context, project),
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
    Map<String, String> heard(String scheme, String project, java.util.Set<String> persons) {
        final Map<String, String> people = admittedJoins(scheme, project);
        // Unreadable, it names nobody: only admitted joins are heard.
        names(takenFile(scheme, project))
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
    private Map<String, String> admittedJoins(String scheme, String project) {
        final Map<String, String> people = new LinkedHashMap<>(people(scheme, project));
        if (people.isEmpty()) {
            return people;
        }
        try {
            if (ProjectMembers.listed(context, project)) {
                people.keySet().retainAll(ProjectMembers.admitted(context, project));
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
    Map<String, String> heard(String scheme, String project) {
        if (!Files.exists(takenFile(scheme, project))) {
            return admittedJoins(scheme, project);
        }
        return heard(scheme, project, persons(scheme, project));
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
    void remember(String scheme, String project, String person, String user) {
        final Path taken = takenFile(scheme, project);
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

    Path takenFile(String scheme, String project) {
        return context.paths()
                .xdg()
                .state()
                .resolve("transport")
                .resolve(scheme)
                .resolve("taken")
                .resolve(project + ".json");
    }

    Path peopleFile(String scheme, String project) {
        return context.paths()
                .xdg()
                .state()
                .resolve("transport")
                .resolve(scheme)
                .resolve("members")
                .resolve(project + ".json");
    }

    Path displaysFile(String scheme, String project) {
        return context.paths()
                .xdg()
                .state()
                .resolve("transport")
                .resolve(scheme)
                .resolve("displays")
                .resolve(project + ".json");
    }

    /** Each task whose enroll said it leaves its room when it stops. */
    Path leavesFile(String scheme, String project) {
        return context.paths()
                .xdg()
                .state()
                .resolve("transport")
                .resolve(scheme)
                .resolve("leaves")
                .resolve(project + ".json");
    }

    /** Each task's container and the name it was enrolled under, where the two differ. */
    Path enrolledFile(String scheme, String project) {
        return context.paths()
                .xdg()
                .state()
                .resolve("transport")
                .resolve(scheme)
                .resolve("enrolled")
                .resolve(project + ".json");
    }

    Path addressesFile(String scheme, String project) {
        return context.paths()
                .xdg()
                .state()
                .resolve("transport")
                .resolve(scheme)
                .resolve("addresses")
                .resolve(project + ".json");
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
            String scheme, String project, java.util.function.Predicate<String> owns) {
        final java.util.Set<String> tasks =
                new java.util.TreeSet<>(names(addressesFile(scheme, project)).keySet());
        tasks.addAll(names(displaysFile(scheme, project)).keySet());
        tasks.addAll(names(enrolledFile(scheme, project)).keySet());
        final Optional<VaultFile.Opener> opener = context.opener();
        if (opener.isPresent() && vault.get().exists()) {
            final String prefix = entry(scheme, "task/");
            try {
                for (final String name : VaultCache.read(vault.get(), opener.get()).keySet()) {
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
    void release(String scheme, String project, String task) {
        final Path shown = displaysFile(scheme, project);
        if (!Files.isRegularFile(shown)
                && !Files.isRegularFile(addressesFile(scheme, project))
                && !Files.isRegularFile(enrolledFile(scheme, project))) {
            return;
        }
        try {
            FileLocks.holding(
                    lockOf(addressesFile(scheme, project)),
                    () -> {
                        final Map<String, String> held = new LinkedHashMap<>(names(shown));
                        if (held.remove(task) != null) {
                            whole(shown, Json.write(held));
                        }
                        // Its address too: a task enrolled before names were recorded holds by it.
                        final Path file = addressesFile(scheme, project);
                        final Map<String, String> addresses = new LinkedHashMap<>(names(file));
                        if (addresses.remove(task) != null) {
                            whole(file, Json.write(addresses));
                        }
                        final Path enrolled = enrolledFile(scheme, project);
                        final Map<String, String> named = new LinkedHashMap<>(names(enrolled));
                        if (named.remove(task) != null) {
                            whole(enrolled, Json.write(named));
                        }
                        final Path leaving = leavesFile(scheme, project);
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

    void remember(String scheme, String project, Conversation conversation) throws Refused {
        final Map<String, Object> written = new LinkedHashMap<>();
        written.put("conversation", conversation.conversation());
        written.put("reaches", conversation.reaches());
        written.put("login", conversation.login());
        written.put("admitted", conversation.admitted());
        written.put("address", conversation.address());
        written.put("room", conversation.room());
        try {
            final Path file = state(scheme, project);
            Directories.create(file.getParent());
            whole(file, Json.write(written));
        } catch (IOException ex) {
            throw new Refused(
                    "the conversation of " + project + " cannot be recorded: " + ex.getMessage(),
                    0);
        }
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

    Path state(String scheme, String project) {
        return context.paths()
                .xdg()
                .state()
                .resolve("transport")
                .resolve(scheme)
                .resolve(project + ".json");
    }

    /** The same, for an account scope that was already worked out. */
    Map<String, String> given(
            String scheme,
            String project,
            String accountScope,
            java.util.function.BiFunction<String, String, Map<String, String>> secrets) {
        final Map<String, String> given = new LinkedHashMap<>(secrets.apply(scheme, accountScope));
        given.putAll(secrets.apply(scheme, "project/" + project));
        return given;
    }

    static String entry(String scheme, String scope) {
        return TaskSecrets.TRANSPORT_PREFIX + scheme + "/" + scope;
    }
}
