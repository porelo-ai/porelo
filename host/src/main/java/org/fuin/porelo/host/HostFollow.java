package org.fuin.porelo.host;

import static org.fuin.porelo.host.HostJson.*;

import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;

/** Root's timer and SSH window follow the signed organization through one exclusive lock. */
final class HostFollow {
    /** A whole follow, for every verb but renew-pin. */
    static final java.time.Duration FOLLOW = java.time.Duration.ofSeconds(300);

    /** What a follow refused while the host goes down says, in its receipt and to follow-now. */
    static final String DOWN = "the host is being taken down; the next up lets follows run again";

    /** The marker that central holds the host's organization key, without which none follows. */
    static final String ADDED = FollowContext.ORG + "read/organization.added";

    /** What the marker holds. */
    static final String ADDED_TEXT = "added\n";

    /** What {@code porelo org fetch} exits with when it could not reach the organization. */
    private static final int UNREACHED = 69;

    private final FollowContext context;
    private final ProjectMigration.Central central;

    HostFollow(HostFiles host, ProjectRuntime runtime, PrintWriter err) {
        this(
                host,
                new ProjectFiles(),
                runtime,
                Clock.systemUTC(),
                err,
                new HostForgeAdapters(new ProjectFiles(), runtime.limits())::open);
    }

    HostFollow(
            HostFiles host,
            ProjectFiles files,
            ProjectRuntime runtime,
            Clock clock,
            PrintWriter err,
            ProjectMigration.Central central) {
        this(
                host,
                files,
                runtime,
                clock,
                err,
                central,
                new org.fuin.porelo.core.process.LinuxProcesses());
    }

    HostFollow(
            HostFiles host,
            ProjectFiles files,
            ProjectRuntime runtime,
            Clock clock,
            PrintWriter err,
            ProjectMigration.Central central,
            org.fuin.porelo.core.process.LinuxProcesses processes) {
        context = new FollowContext(host, files, runtime, clock, err, processes);
        this.central = central;
    }

    Map<String, @Nullable Object> run(
            String verb, Map<String, String> environment, InputStream input) throws IOException {
        root(verb, environment);
        final byte[] supplied = verb.equals("follow") ? new byte[0] : input.readNBytes(4097);
        byte[] token = new byte[0];
        try {
            final Path conf = context.path("/etc/porelo-host/forge.conf");
            context.host.check(conf, 69, true, false, -1);
            try (var lock = HostConfigurationLock.acquire(conf, false)) {
                if (verb.equals("renew-pin")) {
                    return renew(supplied);
                }
                // Looked at first so that a down refused here writes nothing, and again under the
                // flock, which the down's hold writes its record under.
                refuseWhileDown();
                // Made without replacing the inode, since the down's hold takes it without the
                // configuration lock.
                final Path followLock = HostFollowLock.prepare(context.host);
                // A dead run's taking becomes what its repositories show, so the check below reads
                // it.
                clearProgress();
                try (var following = HostFollowLock.acquire(followLock)) {
                    refuseWhileDown();
                    clearLeft();
                    // Before anything asks central, which may not answer: members' pushes into
                    // what a killed run left closed are refused until then.
                    final List<String> closed = new ArrayList<>();
                    attempt(
                            closed,
                            () -> new ProjectClosing(context.files, context.runtime).openLeft());
                    closed.forEach(words -> context.err.println("porelo-host: " + words));
                    final FollowContext bounded =
                            context.until(
                                    context.clock
                                            .instant()
                                            .plus(context.runtime.limits().machines(FOLLOW)));
                    if (verb.equals("refresh")) {
                        FollowContext.ascii(supplied, "token");
                        final String value =
                                new String(supplied, StandardCharsets.US_ASCII).strip();
                        if (!value.isEmpty() && !value.matches("[!-~]+")) {
                            throw new HostRefusal(65, "the token is not one printable line");
                        }
                        token = value.getBytes(StandardCharsets.US_ASCII);
                        if (token.length > 0) {
                            // The marker an import leaves may stand for a key central lacks.
                            if (!added() || !fetches(bounded)) {
                                addReadKey(bounded, token);
                            } else {
                                // Before a first pass has recorded anything, the host cannot say.
                                final var recorded = progress();
                                if (!recorded.isEmpty()
                                        && recorded.values().stream()
                                                .noneMatch(v -> waitsForAToken(object(v)))) {
                                    throw new HostRefusal(
                                            65,
                                            "nothing on this host waits for a token; org refresh requires empty standard input");
                                }
                            }
                        }
                    } else {
                        token = new byte[0];
                    }
                    try {
                        return follow(bounded, token, closed);
                    } finally {
                        clearProgress();
                    }
                }
            }
        } finally {
            Arrays.fill(token, (byte) 0);
            Arrays.fill(supplied, (byte) 0);
        }
    }

    /**
     * Whether a project's progress, as the last pass recorded it, needs a central token: the
     * project waits for one, a repository waits for one or was not reached before the pass ended,
     * or a repository to be taken off is held on this host, which counts until its work is pushed.
     * A change of the organization since that pass is seen only by the next one.
     */
    static boolean waitsForAToken(Map<String, @Nullable Object> item) {
        if ("waiting-for-token".equals(item.get("state"))) return true;
        return optionalObject(item.get("repositories_why")).values().stream()
                .anyMatch(
                        why ->
                                "waits for a central token".equals(why)
                                        || "the follow ended before this repository was taken"
                                                .equals(why)
                                        || (why instanceof String text
                                                && text.startsWith("held on this host: ")));
    }

    /**
     * Refuses while {@code starts hold} has recorded the host down: a follow then would take a
     * newer signed state between the down's last check and its end. Exit 75: a skip, which the
     * pass's receipt carries with this reason.
     */
    private void refuseWhileDown() {
        if (new HostStarts(context.host, context.runtime, context.clock).down()) {
            throw new HostRefusal(75, DOWN);
        }
    }

    /** What a killed run left on disk stays no longer than until the next follow. */
    private void clearLeft() {
        ProjectScratch.clear(context.files, context.err);
        try {
            new ProjectCopies(context.files, context.runtime).clear();
        } catch (IOException | HostRefusal ex) {
            context.err.println(
                    "porelo-host: the copies earlier runs left stay: " + ex.getMessage());
            context.err.flush();
        }
    }

    private void clearProgress() throws IOException {
        final var entries = progress();
        boolean changed = false;
        for (var entry : entries.entrySet()) {
            final var item = object(entry.getValue());
            if ("taking".equals(item.get("state"))) {
                item.put("state", HostProjects.waiting(item) ? "waiting-for-token" : "carried");
                changed = true;
            }
            if (List.of("taking_since", "taking_done", "taking_total").stream()
                    .anyMatch(item::containsKey)) changed = true;
            HostProjects.clearTaking(item);
            entry.setValue(item);
        }
        if (changed)
            context.write(
                    FollowContext.ORG + "host-projects.json", pretty(entries, 0) + "\n", 0600);
    }

    static void root(String verb, Map<String, String> environment) {
        if (environment.containsKey("SUDO_USER")) {
            throw new HostRefusal(
                    65, "org " + verb + " is root's alone and never runs through sudo");
        }
    }

    boolean added() {
        return context.host.exists(ADDED);
    }

    Map<String, @Nullable Object> progress() {
        final Path path = context.path(FollowContext.ORG + "host-projects.json");
        if (!context.host.check(path, 69, false, false, 0600)) {
            return fields();
        }
        final Object parsed =
                ProjectRecords.json(
                        context.host.read(path), "the host project progress does not read", 65);
        if (!(parsed instanceof Map<?, ?> entries)
                || entries.entrySet().stream()
                        .anyMatch(
                                e ->
                                        !(e.getKey() instanceof String name)
                                                || !name.matches(HostRecords.PROJECT)
                                                || !(e.getValue() instanceof Map<?, ?> item)
                                                || !List.of(
                                                                "pending",
                                                                "carried",
                                                                "taking",
                                                                "waiting-for-token",
                                                                "held",
                                                                "refused")
                                                        .contains(item.get("state")))) {
            throw new HostRefusal(65, "the host project progress is malformed");
        }
        return object(parsed);
    }

    private Map<String, @Nullable Object> renew(byte[] supplied) throws IOException {
        FollowContext.ascii(supplied, "pin");
        final String text = new String(supplied, StandardCharsets.US_ASCII);
        final List<String> rows = text.lines().toList();
        final java.util.Set<String> keys = new java.util.HashSet<>();
        if (rows.isEmpty()
                || rows.stream()
                        .anyMatch(
                                row -> {
                                    final String[] parts = row.split(" ", 2);
                                    return parts.length != 2
                                            || !FollowState.login(parts[0])
                                            || !HostRecords.validKey(parts[1])
                                            || !keys.add(parts[1]);
                                })) {
            throw new HostRefusal(
                    65, "the pin takes one line of a login and a key for each host admin key");
        }
        if (!context.files.exists(context.path(FollowContext.ORG + "pin"))) {
            throw new HostRefusal(65, "this host follows no organization");
        }
        context.write(FollowContext.ORG + "pin", String.join("\n", rows) + "\n", 0600);
        context.host.remove(FollowContext.ORG + "refused.json");
        return new HostOrganization(context.host).status();
    }

    private void pin() {
        final Path path = context.path(FollowContext.ORG + "pin");
        context.host.check(path, 69, true, false, 0600);
        final List<String> rows = context.host.read(path).lines().toList();
        if (rows.isEmpty()
                || rows.stream()
                        .anyMatch(
                                row -> {
                                    final String[] parts = row.split(" ", 2);
                                    return parts.length != 2
                                            || !FollowState.login(parts[0])
                                            || !HostRecords.validKey(parts[1]);
                                })) {
            throw new HostRefusal(65, "the organization pin holds no valid host admin keys");
        }
    }

    private void addReadKey(FollowContext c, byte[] token) throws IOException {
        final String unit = "porelo-host-org-read-key",
                credentials = "/run/credentials/" + unit + ".service/";
        final Map<String, Path> staged = new LinkedHashMap<>();
        staged.put("organization.yml", c.path(FollowContext.ORG + "organization.yml"));
        staged.put("read.pub", c.path(FollowContext.ORG + "read/organization.pub"));
        for (Path path : staged.values()) {
            c.host.check(path, 69, true, false, -1);
        }
        final var result =
                c.isolated(
                        unit,
                        staged,
                        List.of(
                                "org",
                                "add-read-key",
                                "--settings",
                                credentials + "organization.yml",
                                "--key",
                                credentials + "read.pub",
                                "--json"),
                        "porelo org add-read-key",
                        "porelo org add-read-key refused",
                        token,
                        true,
                        false,
                        null);
        if (!(result.get("added") instanceof Boolean)) {
            throw new HostRefusal(65, "porelo org add-read-key answered malformed");
        }
        c.write(ADDED, ADDED_TEXT, 0600);
    }

    private Map<String, @Nullable Object> follow(FollowContext c, byte[] token, List<String> closed)
            throws IOException {
        c.runtime.require("systemd-run", "porelo", "setfacl");
        final String host = hostName(c);
        if (!added()) {
            return new HostOrganization(c.host).status();
        }
        final Map<String, Path> staged = fetchFiles(c);
        final var previous = new HostOrganization(c.host).applied();
        final var answer = fetchNamingRefresh(c, host, staged, previous, token);
        final FollowPeople people = new FollowPeople(c);
        final var records = people.records();
        final var applied =
                new FollowState(c)
                        .take(
                                answer,
                                host,
                                previous,
                                records,
                                people.accounts(),
                                people.minimumUid());
        final java.time.Instant end = c.deadline;
        final ProjectMeasurements measurements =
                new ProjectMeasurements(c.files, c.runtime, c.clock, c.processes, c.err);
        final FollowProjects projects =
                new FollowProjects(
                        c,
                        (origin, tokenValue) ->
                                central.open(origin, tokenValue).until(c.clock, end),
                        this::progress,
                        measurements);
        final var publications = publications(c, applied, projects);
        final var signers = signers(c, answer, applied);
        people.revokedBefore(applied, previous, records);
        writePin(c, applied);
        c.write(FollowContext.ORG + "applied.json", pretty(applied, 0) + "\n", 0600);
        final var arrivals = new ProjectArrivals(c.files, c.runtime, c.clock);
        measurements.revoke();
        arrivals.revoke();
        c.host.remove(FollowContext.ORG + "refused.json");
        publish(c, applied, publications, signers, people);
        final List<String> errors = new ArrayList<>(closed);
        // Locking a person asks the forge too, which may use up the time of everything after it.
        attempt(errors, () -> projects.takeLeftPushConfigs(applied, people));
        attempt(errors, () -> people.cards(applied, previous));
        attempt(errors, () -> people.memberships(applied));
        attempt(errors, () -> new FollowLoginLine(c).show(people.waiting()));
        measurements.prepare(
                array(applied.get("projects")).stream()
                        .map(value -> string(object(value).get("project")))
                        .toList(),
                new HostProjects(c.host).status(applied));
        attempt(errors, () -> projects.reconcile(applied, previous, token));
        // Rights are settled before anything is fetched: a slow fetch must not outlast them.
        attempt(errors, () -> projects.members(applied, people));
        attempt(errors, () -> projects.land(applied, token));
        attempt(errors, () -> projects.repositories(applied, token));
        if (token.length > 0 || projects.takenOff || projects.took) {
            attempt(errors, () -> projects.members(applied, people));
        }
        publish(c, applied, publications(c, applied, projects), signers, people);
        attempt(
                errors,
                () ->
                        arrivals.prepare(
                                array(applied.get("projects")).stream()
                                        .map(value -> string(object(value).get("project")))
                                        .toList()));
        clearProgress();
        attempt(errors, () -> projects.measure(applied));
        // Without the admins' group the view keeps its last follow, whose time it names.
        clearProgress();
        attempt(errors, () -> HostStatusView.write(c, people.hostAdmins()));
        if (!errors.isEmpty()) {
            throw new HostRefusal(
                    69,
                    "the organization is taken; the next follow retries: "
                            + String.join("; ", errors));
        }
        clearProgress();
        return new HostOrganization(c.host).status();
    }

    private static String hostName(FollowContext c) {
        final String host = c.setting("/etc/porelo-host/forge.conf", "host");
        if (!host.matches("[a-z0-9]([a-z0-9-]{0,30}[a-z0-9])?")) {
            throw new HostRefusal(69, "forge.conf names no valid host");
        }
        return host;
    }

    /**
     * Whether the organization's own fetch works with the host's key, so a working key is never
     * touched with a token. Only a fetch that could not reach the organization answers no; any
     * other failure is passed on, since it says nothing against the key.
     */
    private boolean fetches(FollowContext c) throws IOException {
        final String host = hostName(c);
        final Map<String, Path> staged = fetchFiles(c);
        final var previous = new HostOrganization(c.host).applied();
        try {
            fetch(c, host, staged, previous);
            return true;
        } catch (HostRefusal ex) {
            if (ex.programExitCode() != UNREACHED) throw ex;
            return false;
        }
    }

    /** The follow's fetch; one without a token that reaches nothing also names the refresh. */
    private static Map<String, @Nullable Object> fetchNamingRefresh(
            FollowContext c,
            String host,
            Map<String, Path> staged,
            @Nullable Map<String, @Nullable Object> previous,
            byte[] token)
            throws IOException {
        try {
            return fetch(c, host, staged, previous);
        } catch (HostRefusal ex) {
            if (token.length > 0 || ex.programExitCode() != UNREACHED) throw ex;
            final HostRefusal named =
                    new HostRefusal(
                            ex.exitCode(),
                            ex.programExitCode(),
                            ex.getMessage()
                                    + "; porelo-host org refresh with a token adds the host's key"
                                    + " again where central does not hold it");
            named.initCause(ex);
            throw named;
        }
    }

    /** The pin and the files a fetch of the organization is handed, each checked. */
    private Map<String, Path> fetchFiles(FollowContext c) {
        pin();
        final Map<String, Path> staged = new LinkedHashMap<>();
        for (String name : List.of("organization.yml", "organization", "known_hosts", "pin")) {
            final Path path =
                    c.path(FollowContext.ORG + (name.equals("organization") ? "read/" : "") + name);
            c.host.check(path, 69, true, false, 0600);
            staged.put(name, path);
        }
        return staged;
    }

    private static Map<String, @Nullable Object> fetch(
            FollowContext c,
            String host,
            Map<String, Path> staged,
            @Nullable Map<String, @Nullable Object> previous)
            throws IOException {
        final String unit = "porelo-host-org-fetch",
                credential = "/run/credentials/" + unit + ".service/";
        final List<String> arguments =
                new ArrayList<>(
                        List.of(
                                "org",
                                "fetch",
                                "--host",
                                host,
                                "--settings",
                                credential + "organization.yml",
                                "--ssh-key",
                                credential + "organization",
                                "--known-hosts",
                                credential + "known_hosts",
                                "--pin",
                                credential + "pin"));
        if (previous != null) {
            arguments.addAll(List.of("--since", string(previous.get("commit"))));
        }
        arguments.add("--json");
        return c.isolated(
                unit,
                staged,
                arguments,
                "porelo org fetch",
                "porelo org fetch refused the state",
                new byte[0],
                true,
                true,
                null);
    }

    @FunctionalInterface
    interface Action {
        void run() throws IOException;
    }

    static void attempt(List<String> errors, Action action) throws IOException {
        try {
            action.run();
        } catch (HostRefusal error) {
            errors.add(String.valueOf(error.getMessage()));
        } catch (IOException error) {
            errors.add("the host step failed to complete (OSError)");
        }
    }

    private Map<String, Map<String, @Nullable Object>> signers(
            FollowContext c,
            Map<String, @Nullable Object> answer,
            Map<String, @Nullable Object> applied)
            throws IOException {
        final Map<String, Map<String, @Nullable Object>> result = new LinkedHashMap<>();
        final Path directory = c.scratch("porelo-org-signers");
        try {
            final var state = new LinkedHashMap<>(answer);
            final var accepted = new ArrayList<Object>();
            for (Object value : array(applied.get("projects"))) {
                final String name = string(object(value).get("project"));
                for (Object original : array(answer.get("projects"))) {
                    if (original instanceof Map<?, ?> row && name.equals(row.get("project"))) {
                        accepted.add(original);
                    }
                }
            }
            state.put("projects", accepted);
            final Path path = directory.resolve("state");
            c.write(path, ProjectRecords.pythonJson(state, false), 0600);
            for (Object value : array(applied.get("projects"))) {
                final var project = object(value);
                final String name = string(project.get("project"));
                try {
                    final var keys =
                            c.isolated(
                                    "porelo-host-org-signers",
                                    Map.of("state", path),
                                    List.of(
                                            "org",
                                            "signers",
                                            "--state",
                                            "/run/credentials/porelo-host-org-signers.service/state",
                                            "--project",
                                            name,
                                            "--json"),
                                    "porelo org signers",
                                    "porelo org signers refused the project",
                                    new byte[0],
                                    false,
                                    false,
                                    null);
                    if (!name.equals(keys.get("project"))
                            || !string(answer.get("revision")).equals(keys.get("revision"))
                            || !(keys.get("signers") instanceof String)
                            || !(keys.get("certifiers") instanceof String)) {
                        throw new HostRefusal(
                                65,
                                "porelo org signers answered another project, revision or malformed keys");
                    }
                    result.put(name, keys);
                } catch (HostRefusal ex) {
                    project.put("why", ex.getMessage());
                    object(applied.get("project_refusals")).put(name, ex.getMessage());
                    // Replace the source entry, since checked JSON views are defensive maps.
                    replaceProject(applied, name, project);
                    final var refused = object(applied.get("project_refusals"));
                    refused.put(name, ex.getMessage());
                    applied.put("project_refusals", refused);
                    result.put(name, fields("signers", "", "certifiers", ""));
                }
            }
        } finally {
            c.files.removeTree(directory);
        }
        return result;
    }

    static void replaceProject(
            Map<String, @Nullable Object> applied,
            String name,
            Map<String, @Nullable Object> project) {
        final List<Object> projects = new ArrayList<>(array(applied.get("projects")));
        for (int i = 0; i < projects.size(); i++) {
            if (name.equals(object(projects.get(i)).get("project"))) {
                projects.set(i, project);
            }
        }
        applied.put("projects", projects);
    }

    private static Map<String, Map<String, @Nullable Object>> publications(
            FollowContext c, Map<String, @Nullable Object> applied, FollowProjects projects) {
        final Map<String, Map<String, @Nullable Object>> files = new LinkedHashMap<>();
        for (Object value : array(applied.get("projects"))) {
            final var p = object(value);
            files.put(string(p.get("project")), projects.publication(p, applied));
        }
        return files;
    }

    private static void writePin(FollowContext c, Map<String, @Nullable Object> applied)
            throws IOException {
        final StringBuilder pin = new StringBuilder(), root = new StringBuilder();
        final java.util.Set<String> held = new java.util.HashSet<>();
        for (Object value : array(applied.get("admins"))) {
            final var a = object(value);
            pin.append(a.get("login")).append(' ').append(a.get("key")).append('\n');
            held.add(string(a.get("key")));
            root.append(a.get("key")).append('\n');
        }
        for (Object value : array(applied.get("organization_admins"))) {
            final var a = object(value);
            if (!held.contains(a.get("key"))) {
                pin.append(a.get("login")).append(' ').append(a.get("key")).append('\n');
            }
        }
        if (!c.host.read(FollowContext.ORG + "pin").equals(pin.toString())) {
            c.write(FollowContext.ORG + "pin", pin.toString(), 0600);
        }
        final String path = "/etc/ssh/authorized_keys/root";
        if (!c.host.exists(path) || !c.host.read(path).equals(root.toString())) {
            c.write(path, root.toString(), 0644);
        }
    }

    private static void publish(
            FollowContext c,
            Map<String, @Nullable Object> applied,
            Map<String, Map<String, @Nullable Object>> files,
            Map<String, Map<String, @Nullable Object>> signers,
            FollowPeople people)
            throws IOException {
        final Path directory = c.path(FollowContext.ORG + "projects");
        c.directories(directory, 0711);
        Files.setAttribute(ProjectFiles.parent(directory), "unix:mode", 0711);
        Files.setAttribute(directory, "unix:mode", 0711);
        prune(
                c,
                directory,
                files.keySet(),
                HostRecords.PROJECT,
                "the organization projects directory holds an unknown file",
                true);
        final boolean forge = c.runtime.configuration(admin(applied)) != null;
        final Map<String, List<String>> named = new TreeMap<>();
        for (Object value : array(applied.get("projects"))) {
            final var p = object(value);
            final String name = string(p.get("project"));
            final List<String> readers = people.readers(p);
            c.publish(
                    directory.resolve(name + ".json"),
                    ProjectRecords.pythonJson(files.get(name), false) + "\n",
                    readers);
            final Path signerDirectory = c.path("/etc/porelo-host/signers");
            c.directories(signerDirectory, 0755);
            Files.setAttribute(signerDirectory, "unix:mode", 0755);
            c.write(
                    signerDirectory.resolve(name + ".certifiers"),
                    string(
                            java.util.Objects.requireNonNull(
                                            signers.get(name),
                                            "Every accepted project has a signer answer")
                                    .get("certifiers")),
                    0644);
            if (forge) {
                c.write(
                        signerDirectory.resolve(name + ".allowed"),
                        string(
                                java.util.Objects.requireNonNull(
                                                signers.get(name),
                                                "Every accepted project has a signer answer")
                                        .get("signers")),
                        0644);
            }
            for (String login : people.readerLogins(p)) {
                named.computeIfAbsent(login, k -> new ArrayList<>()).add(name);
            }
        }
        final Path persons = c.path(FollowContext.ORG + "persons");
        c.directories(persons, 0711);
        Files.setAttribute(persons, "unix:mode", 0711);
        prune(
                c,
                persons,
                named.keySet(),
                HostRecords.USER,
                "the organization persons directory holds an unknown file",
                false);
        final Map<String, Long> accounts = people.accounts();
        for (var entry : named.entrySet()) {
            c.publish(
                    persons.resolve(entry.getKey() + ".json"),
                    ProjectRecords.pythonJson(
                                    fields("projects", entry.getValue().stream().sorted().toList()),
                                    false)
                            + "\n",
                    List.of("user:" + accounts.get(entry.getKey()) + ":r--"));
        }
    }

    static void prune(
            FollowContext c,
            Path directory,
            java.util.Set<String> kept,
            String pattern,
            String error,
            boolean signers)
            throws IOException {
        for (Path path : c.files.list(directory)) {
            c.files.trusted(path, false);
            final String name = path.getFileName().toString();
            if (ProjectFiles.isStaged(name) || name.endsWith(".json.new")) {
                c.files.delete(path);
                continue;
            }
            if (!name.endsWith(".json") || !name.substring(0, name.length() - 5).matches(pattern)) {
                throw new HostRefusal(65, error);
            }
            final String project = name.substring(0, name.length() - 5);
            if (!kept.contains(project)) {
                c.files.delete(path);
                if (signers) {
                    for (String suffix : List.of("allowed", "certifiers")) {
                        final Path signer =
                                c.path("/etc/porelo-host/signers/" + project + "." + suffix);
                        if (c.files.exists(signer)) {
                            c.files.trusted(signer, false);
                            c.files.delete(signer);
                        }
                    }
                }
            }
        }
    }

    static String admin(Map<String, @Nullable Object> applied) {
        return string(object(array(applied.get("admins")).getFirst()).get("login"));
    }

    static String pretty(@Nullable Object value, int depth) {
        final String indent = " ".repeat(depth + 1), close = " ".repeat(depth);
        if (value instanceof Map<?, ?> map && !map.isEmpty()) {
            final List<String> rows = new ArrayList<>();
            map.forEach(
                    (key, item) ->
                            rows.add(
                                    indent
                                            + ProjectRecords.pythonJson(key, false)
                                            + ": "
                                            + pretty(item, depth + 1)));
            return "{\n" + String.join(",\n", rows) + "\n" + close + "}";
        }
        if (value instanceof List<?> list && !list.isEmpty()) {
            return "[\n"
                    + list.stream()
                            .map(item -> indent + pretty(item, depth + 1))
                            .collect(java.util.stream.Collectors.joining(",\n"))
                    + "\n"
                    + close
                    + "]";
        }
        return ProjectRecords.pythonJson(value, false);
    }
}
