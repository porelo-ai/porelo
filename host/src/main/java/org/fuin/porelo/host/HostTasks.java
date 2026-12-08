package org.fuin.porelo.host;

import static org.fuin.porelo.host.HostJson.*;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** Finds a task certificate record for root or the authenticated sudo person. */
final class HostTasks {
    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss")
                    .withResolverStyle(ResolverStyle.STRICT);

    private final HostFiles files;
    private final ProjectRuntime runtime;
    private final Clock clock;

    HostTasks(HostFiles files) {
        this(files, new ProjectRuntime(files, HostLimits.DEFAULT), Clock.systemUTC());
    }

    HostTasks(HostFiles files, ProjectRuntime runtime, Clock clock) {
        this.files = files;
        this.runtime = runtime;
        this.clock = clock;
    }

    static void checkName(String name) {
        if (!name.matches("[a-z0-9][a-z0-9._-]{0,63}")) {
            throw new HostRefusal(
                    64,
                    "a task must match [a-z0-9][a-z0-9._-]{0,63}, a task key's fingerprint SHA256:<43 base64>");
        }
    }

    String start(HostPerson person, String task, InputStream input) throws IOException {
        final byte[] supplied = input.readNBytes(HostCertificate.MAXIMUM + 1);
        if (supplied.length == 0) {
            return startUncertified(person, task);
        }
        final HostRecords records = new HostRecords(files);
        final HostRecords.Person admitted = records.admitted(person.login());
        final String line;
        try {
            line = HostCertificate.line(supplied);
        } finally {
            java.util.Arrays.fill(supplied, (byte) 0);
        }
        final String key = records.currentKey(person.login());
        final HostTaskCheck checker = new HostTaskCheck(files, runtime);
        final HostCertificate certificate = checker.inspect(line);
        final String project =
                certificate.project(person.login(), task, key, admitted, clock.instant());
        final var judged = checker.judge(person.login(), task, line, key);
        if (!certificate.fingerprint().equals(judged.get("fingerprint"))
                || !certificate.signedBy().equals(judged.get("signed_by"))
                || !project.equals(judged.get("project"))) {
            throw new HostRefusal(
                    69,
                    "porelo task check-certificate answered for another certificate than the one given");
        }
        final var entry = certificate.entry(person.login(), task, line);
        for (Task recorded : readAll()) {
            if (certificate.fingerprint().equals(recorded.entry().get("fingerprint"))
                    && !(recorded.login().equals(person.login())
                            && recorded.name().equals(task)
                            && recorded.startedFor(project))) {
                throw new HostRefusal(
                        65,
                        "the task key "
                                + certificate.fingerprint()
                                + " is recorded for another task");
            }
        }
        return recordAndToken(person.login(), project, task, entry);
    }

    /**
     * Starts a task without a certificate, asked for by an empty input: only while root's role
     * holds the switch {@code start-uncertified}, for a person in {@code porelo-people}, in the
     * project {@code default} whatever the organization says. No flag of the caller's reaches this.
     */
    private String startUncertified(HostPerson person, String task) throws IOException {
        if (!HostTestMode.holds(files, HostTestMode.START_UNCERTIFIED)) {
            throw new HostRefusal(
                    65,
                    "a task starts without a certificate only on a host in test mode, and this"
                            + " host is not");
        }
        if (runtime.gateLogin(person.login()) == null) {
            throw new HostRefusal(
                    65, person.login() + " is no person of porelo-people on this host");
        }
        final Instant now = clock.instant();
        // Bounded as long as this host lets a certificate hold, so the sweep ends its token as it
        // ends a certified task's.
        return recordAndToken(
                person.login(),
                "default",
                task,
                fields(
                        "task",
                        task,
                        "login",
                        person.login(),
                        "uncertified",
                        true,
                        "project",
                        "default",
                        "valid_after",
                        now.toString(),
                        "valid_before",
                        now.plus(java.time.Duration.ofDays(runtime.host().certificateDays()))
                                .toString()));
    }

    /**
     * The forge token's name of a task: {@code porelo-task-<project>_<task>}, or {@code
     * porelo-task-<task>} for a record of the old layout, which names no project. A project never
     * holds {@code _}, so the first one parts the two.
     */
    static String token(@Nullable String project, String task) {
        return project == null ? TOKEN + task : TOKEN + project + "_" + task;
    }

    static final String TOKEN = "porelo-task-";

    private String recordAndToken(
            String login, String project, String task, Map<String, @Nullable Object> entry)
            throws IOException {
        final var config = runtime.configuration(login);
        if (config != null) {
            runtime.personEndpoint(config);
        }
        publish(login, project, task, entry);
        if (config == null) {
            return "";
        }
        try (var session = runtime.session(login)) {
            final String identity = "porelo-" + login;
            final String name = token(project, task);
            session.drop(identity, java.util.Set.of(name));
            return session.token(identity, "write:repository,read:package", name);
        }
    }

    /**
     * Ends a project's task: drops its token alone and keeps its record. A task recorded under the
     * old layout, without a project directory, is ended by its old token name, if its certificate
     * is of that project.
     */
    Map<String, @Nullable Object> end(HostPerson person, String project, String task) {
        try {
            new HostRecords(files).admitted(person.login());
        } catch (HostRefusal ex) {
            // A task started uncertified was started whatever the organization says: its person
            // ends it, and so its token, as anyone ends their own.
            if (!uncertified(person.login(), project, task)) throw ex;
        }
        final Task recorded = recorded(person.login(), project, task);
        if (recorded == null) {
            throw new HostRefusal(
                    65, "task " + project + "/" + task + " is not recorded for " + person.login());
        }
        if (runtime.configuration(person.login()) != null) {
            try (var session = runtime.session(person.login())) {
                session.drop("porelo-" + person.login(), java.util.Set.of(recorded.token()));
            }
        }
        retire(recorded, project);
        return fields("task", task, "ended", true);
    }

    /**
     * Moves a certified task's record to {@code <project>/ended/<fingerprint>.json}, marked ended,
     * so the task's name is free for a new certificate while the record stays readable by its
     * fingerprint. The record is linked to its new place before the old one is removed, so it is
     * never lost between the two. A task started uncertified holds no fingerprint and stays.
     */
    private void retire(Task recorded, String project) {
        final Object fingerprint = recorded.entry().get("fingerprint");
        if (!(fingerprint instanceof String print)) {
            return;
        }
        try {
            final String home = recorded.project() == null ? project : recorded.project();
            final Path directory =
                    files.path("/var/lib/porelo-host/tasks/" + recorded.login() + "/" + home);
            final Path ended = directory.resolve("ended");
            files.directories(ended);
            final Path target = ended.resolve(endedName(print));
            final Map<String, @Nullable Object> marked = new java.util.LinkedHashMap<>();
            marked.putAll(recorded.entry());
            marked.put("ended", true);
            final Path temporary =
                    ProjectFiles.stagePrivate(
                            target, ProjectFiles.STAGED_PREFIX, write(marked) + "\n", null);
            try {
                try {
                    Files.createLink(target, temporary);
                } catch (FileAlreadyExistsException ex) {
                    // The same certificate ended before: its record is there already.
                }
            } finally {
                Files.deleteIfExists(temporary);
            }
            Files.delete(
                    recorded.project() == null
                            ? files.path(
                                    "/var/lib/porelo-host/tasks/"
                                            + recorded.login()
                                            + "/"
                                            + recorded.name()
                                            + ".json")
                            : directory.resolve(recorded.name() + ".json"));
        } catch (IOException ex) {
            throw new HostRefusal(73, "cannot record the end of task " + recorded.name());
        }
    }

    /** A fingerprint as a file name: its base64 made URL-safe, as {@code /} cannot be in one. */
    static String endedName(String fingerprint) {
        checkFingerprint(fingerprint);
        return fingerprint.substring("SHA256:".length()).replace('/', '_').replace('+', '-')
                + ".json";
    }

    private boolean uncertified(String login, String project, String task) {
        try {
            final Task recorded = recorded(login, project, task);
            return recorded != null && Boolean.TRUE.equals(recorded.entry().get("uncertified"));
        } catch (HostRefusal ex) {
            return false;
        }
    }

    /** A person's record of a project's task, under the project or else in the old layout. */
    private @Nullable Task recorded(String login, String project, String task) {
        final Path root = files.path("/var/lib/porelo-host/tasks");
        files.check(root, 73, false, true, 0700);
        final Path person = root.resolve(login);
        files.check(person, 73, false, true, 0700);
        final Task own = recorded(person, login, project, task);
        if (own != null) {
            return own;
        }
        // A task started uncertified is recorded for default whatever its project is.
        final Task uncertified =
                project.equals("default") ? null : recorded(person, login, "default", task);
        if (uncertified != null && Boolean.TRUE.equals(uncertified.entry().get("uncertified"))) {
            return uncertified;
        }
        final Path old = person.resolve(task + ".json");
        if (files.check(old, 73, false, false, 0600)) {
            final Task found = new Task(login, null, task, taskRecord(old, login, null, task));
            if (found.startedFor(project)
                    || Boolean.TRUE.equals(found.entry().get("uncertified"))) {
                return found;
            }
        }
        return null;
    }

    private @Nullable Task recorded(Path person, String login, String project, String task) {
        final Path directory = person.resolve(project);
        if (files.check(directory, 73, false, true, 0700)) {
            final Path path = directory.resolve(task + ".json");
            if (files.check(path, 73, false, false, 0600)) {
                return new Task(login, project, task, taskRecord(path, login, project, task));
            }
        }
        return null;
    }

    private void publish(
            String login, String project, String task, Map<String, @Nullable Object> entry)
            throws IOException {
        try {
            final Path directory =
                    files.path("/var/lib/porelo-host/tasks/" + login + "/" + project);
            files.directories(directory);
            final Path person =
                    java.util.Objects.requireNonNull(
                            directory.getParent(), "A project's tasks have a person directory");
            files.check(person, 73, true, true, 0700);
            files.check(
                    java.util.Objects.requireNonNull(
                            person.getParent(), "The person's tasks have a root directory"),
                    73,
                    true,
                    true,
                    0700);
            final Path target = directory.resolve(task + ".json");
            final Path temporary =
                    ProjectFiles.stagePrivate(
                            target, ProjectFiles.STAGED_PREFIX, write(entry) + "\n", null);
            try {
                try {
                    Files.createLink(target, temporary);
                    return;
                } catch (FileAlreadyExistsException ex) {
                    if (!java.util.Objects.equals(
                            entry.get("certificate"),
                            taskRecord(target, login, project, task).get("certificate"))) {
                        throw new HostRefusal(
                                65,
                                "task " + task + " is recorded already, with another certificate");
                    }
                }
            } finally {
                Files.deleteIfExists(temporary);
            }
        } catch (HostRefusal ex) {
            if (ex.exitCode() != 73) throw ex;
            throw new HostRefusal(73, "cannot record task " + task);
        } catch (IOException ex) {
            throw new HostRefusal(73, "cannot record task " + task);
        }
    }

    static void checkFingerprint(String fingerprint) {
        if (!fingerprint.matches("SHA256:[A-Za-z0-9+/]{43}")) {
            throw new HostRefusal(
                    64,
                    "a task must match [a-z0-9][a-z0-9._-]{0,63}, a task key's fingerprint SHA256:<43 base64>");
        }
    }

    Map<String, @Nullable Object> show(@Nullable HostPerson person, String fingerprint) {
        final Map<String, HostRecords.Person> records = new HostRecords(files).read();
        final HostRecords.Person caller = person == null ? null : records.get(person.login());
        if (person != null) {
            if (caller == null || !caller.admitted()) {
                throw new HostRefusal(65, person.login() + " is no unlocked person of this host");
            }
            if (new HostOrganization(files).revoked(person.login())) {
                throw new HostRefusal(
                        65, "the host's organization names " + person.login() + " revoked");
            }
        }
        Map<String, @Nullable Object> found = null;
        for (Task task : readAll()) {
            if (fingerprint.equals(task.entry().get("fingerprint"))
                    && (caller == null || task.visibleTo(caller))
                    && (found == null || Boolean.TRUE.equals(found.get("ended")))) {
                // A live record wins over an ended one of the same certificate.
                found = task.entry();
            }
        }
        if (found != null) {
            return found;
        }
        throw new HostRefusal(65, "no task certificate is recorded for " + fingerprint);
    }

    /**
     * A task's record; its project is the directory it is recorded in, {@code null} for a record of
     * the old layout, {@code tasks/<login>/<task>.json}.
     */
    record Task(
            String login,
            @Nullable String project,
            String name,
            Map<String, @Nullable Object> entry) {
        /** The name of the task's forge token. */
        String token() {
            return HostTasks.token(project, name);
        }

        boolean visibleTo(HostRecords.Person person) {
            for (String member : person.members()) {
                final String[] membership = member.split(" ", -1);
                if (membership.length == 2 && of(membership[0])) {
                    return true;
                }
            }
            return false;
        }

        /**
         * Whether the task belongs to a project: its certificate's one principal says so, as the
         * record holds no project of its own.
         */
        boolean of(String project) {
            return List.of("task:" + project + ":" + name).equals(entry.get("principals"));
        }

        /** Whether the task was started for a project, certified or, in test mode, not. */
        boolean startedFor(String project) {
            return of(project)
                    || Boolean.TRUE.equals(entry.get("uncertified"))
                            && project.equals(entry.get("project"));
        }

        Instant end() {
            final String time = string(entry.get("valid_before"));
            return LocalDateTime.parse(
                            time.endsWith("Z") ? time.substring(0, time.length() - 1) : time, TIME)
                    .toInstant(ZoneOffset.UTC);
        }
    }

    /** The live records: an ended task's is not among them, so it grants nothing. */
    List<Task> read() {
        return read(null);
    }

    List<Task> read(@Nullable String login) {
        return read(login, false);
    }

    /** The live records and those of ended tasks, which are kept to be shown by fingerprint. */
    List<Task> readAll() {
        return read(null, true);
    }

    private List<Task> read(@Nullable String login, boolean withEnded) {
        final Path root = files.path("/var/lib/porelo-host/tasks");
        if (!files.check(root, 73, false, true, 0700)) {
            return List.of();
        }
        final List<Task> found = new ArrayList<>();
        for (Path directory :
                login == null ? files.list(root, 73, 0700) : List.of(root.resolve(login))) {
            final String user = directory.getFileName().toString();
            if (!user.matches(HostRecords.USER)) {
                throw new HostRefusal(65, root + " holds an unknown entry");
            }
            for (Path path : files.list(directory, 73, 0700)) {
                final String name = path.getFileName().toString();
                if (!name.endsWith(".json")
                        && (name.equals("default") || name.matches(HostRecords.PROJECT))
                        && !files.isPlainFile(path)) {
                    // Listing checks it is root's directory alone, and refuses a link.
                    for (Path recorded : files.list(path, 73, 0700)) {
                        if (recorded.getFileName().toString().equals("ended")
                                && !files.isPlainFile(recorded)) {
                            if (withEnded) {
                                for (Path old : files.list(recorded, 73, 0700)) {
                                    if (ProjectFiles.isStaged(old.getFileName().toString())) {
                                        // A leftover of an interrupted end: not a record yet.
                                        continue;
                                    }
                                    final Map<String, @Nullable Object> entry =
                                            taskRecord(old, user, name, null);
                                    found.add(
                                            new Task(user, name, string(entry.get("task")), entry));
                                }
                            }
                            continue;
                        }
                        final String task = taskName(path, recorded);
                        found.add(
                                new Task(user, name, task, taskRecord(recorded, user, name, task)));
                    }
                } else {
                    // The old layout, before a record was its project's.
                    final String task = taskName(directory, path);
                    found.add(new Task(user, null, task, taskRecord(path, user, null, task)));
                }
            }
        }
        return found;
    }

    private static String taskName(Path directory, Path path) {
        final String name = path.getFileName().toString();
        if (!name.endsWith(".json")
                || !name.substring(0, name.length() - 5).matches("[a-z0-9][a-z0-9._-]{0,63}")) {
            throw new HostRefusal(65, directory + " holds an unknown entry");
        }
        return name.substring(0, name.length() - 5);
    }

    private Map<String, @Nullable Object> taskRecord(
            Path path, String login, @Nullable String project, @Nullable String named) {
        files.check(path, 73, true, false, 0600);
        final String text = files.read(path);
        try {
            final Map<String, @Nullable Object> entry = object(parse(text));
            // An ended task's file is named by its fingerprint: the task is the record's own.
            final String task = named == null ? string(entry.get("task")) : named;
            if (named == null
                    && (!task.matches("[a-z0-9][a-z0-9._-]{0,63}")
                            || !(entry.get("fingerprint") instanceof String print)
                            || !path.getFileName().toString().equals(endedName(print)))) {
                throw new IllegalArgumentException("Invalid ended task name");
            }
            // An uncertified task's record holds no certificate, key or principal at all.
            final boolean wellFormed =
                    Boolean.TRUE.equals(entry.get("uncertified"))
                            ? "default".equals(entry.get("project"))
                                    && !entry.containsKey("certificate")
                                    && !entry.containsKey("fingerprint")
                                    && !entry.containsKey("principals")
                            : entry.get("certificate") instanceof String
                                    && entry.get("fingerprint") instanceof String;
            if (!task.equals(entry.get("task"))
                    || !login.equals(entry.get("login"))
                    || !wellFormed
                    || project != null
                            && !new Task(login, project, task, entry).startedFor(project)) {
                throw new IllegalArgumentException("Invalid task fields");
            }
            final String time = string(entry.get("valid_before"));
            LocalDateTime.parse(
                    time.endsWith("Z") ? time.substring(0, time.length() - 1) : time, TIME);
            return entry;
        } catch (IllegalArgumentException | DateTimeParseException ex) {
            throw new HostRefusal(65, path + " holds no valid task record");
        }
    }
}
