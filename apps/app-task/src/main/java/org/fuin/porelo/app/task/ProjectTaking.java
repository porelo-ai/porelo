package org.fuin.porelo.app.task;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.account.OrganizationAccess;
import org.fuin.porelo.app.account.OrganizationProjects;
import org.fuin.porelo.app.account.ProjectSource;
import org.fuin.porelo.app.base.EventLog;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.identity.IdentityChange;
import org.fuin.porelo.app.identity.IdentityOrganization;
import org.fuin.porelo.app.model.ProjectMembers;
import org.fuin.porelo.app.model.StartStep;
import org.fuin.porelo.core.process.CalledOff;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.ToTheEnd;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.organization.OrganizationQuestions;
import org.fuin.porelo.organization.OrganizationUnreachable;
import org.fuin.porelo.organization.access.CommitSigning;
import org.fuin.porelo.organization.access.FetchAccess;
import org.fuin.porelo.organization.access.OrganizationKeeping;
import org.fuin.porelo.organization.access.ProjectFiles;
import org.jspecify.annotations.Nullable;

/**
 * A start of an organization's project: reads its repository, judges its file, and places both
 * where everything else reads them.
 *
 * <p><strong>Every start reads; a question before one reads when the last reading is older than a
 * moment.</strong> A forge out of reach, or an organization known only from its last state, starts
 * nothing: no security check rests on a stale state. What a running task, a gate or a listing reads
 * is what was placed last; a listing itself never reads.
 *
 * <p><strong>The clone stands at the revision judged, never at the tip.</strong> A push between the
 * judging and placing changes nothing here.
 */
public final class ProjectTaking {

    /** Why a start does not go on. */
    public static final class Refused extends Exception {

        private static final long serialVersionUID = 1L;

        private final int code;

        private final String reason;

        Refused(final int code, final String reason, final String words) {
            super(words);
            this.code = code;
            this.reason = reason;
        }

        /**
         * Returns the exit code.
         *
         * @return It.
         */
        public int code() {
            return code;
        }

        /**
         * Returns the contract's reason.
         *
         * @return It.
         */
        public String reason() {
            return reason;
        }
    }

    /** The reason of a project that is placed and whose conversation cannot be told. */
    private static final String NO_CONVERSATION = "no-conversation";

    /** How long what was placed, or why nothing was, answers a question without reading again. */
    private static final Duration ASKED_AGAIN = Duration.ofSeconds(30);

    /** The same on a host, where each reading takes this person's other forge tokens back. */
    private static final Duration ASKED_AGAIN_ON_A_HOST = Duration.ofMinutes(5);

    /** The questions of this process, by the project's record: one reads, the others wait. */
    private static final ConcurrentHashMap<Path, Asked> ASKED = new ConcurrentHashMap<>();

    /** What the last question about a project met, guarded by its lock. */
    private static final class Asked {

        private final ReentrantLock lock = new ReentrantLock();

        private @Nullable Refused refused;

        private Instant when = Instant.EPOCH;

        /** When the project was last placed as the refusal was met; another placing ends it. */
        private @Nullable Instant placed;

        /** When the organization last named no such project; one placed since ends it. */
        private Instant unknown = Instant.EPOCH;
    }

    private final PoreloContext context;

    private final IdentityOrganization.Opener opener;

    private final FetchAccess access;

    private final OrganizationProjects projects;

    /**
     * Whether root's {@code forge.conf} names a forge here, for a test that lays none out as
     * root's; {@code null} reads the machine's own.
     */
    java.util.function.@Nullable BooleanSupplier hostForge;

    /** Keeps what was placed; replaced by a test whose record cannot be written. */
    Recording recording;

    /** Keeps what was placed. */
    interface Recording {
        void keep(OrganizationProjects.Placed placed) throws IOException;
    }

    /** Public for the tests that use it, which live in another package. */
    public ProjectTaking(
            final PoreloContext context,
            final IdentityOrganization.Opener opener,
            final FetchAccess access,
            final OrganizationProjects projects) {
        this.context = context;
        this.opener = opener;
        this.access = access;
        this.projects = projects;
        this.recording = projects::write;
    }

    /**
     * Takes a project for a start on this machine.
     *
     * @param context The machine.
     * @param name The project's name.
     * @throws Refused By the contract's reasons.
     */
    public static void take(final PoreloContext context, final String name) throws Refused {
        new ProjectTaking(
                        context,
                        IdentityOrganization::real,
                        OrganizationAccess.lent(context),
                        OrganizationProjects.of(context))
                .taken(name);
    }

    /**
     * What a question before a start does: takes a project that is not here yet, and one that is
     * when it was last taken longer than a moment ago.
     *
     * <p>An interface asks at every change in its dialog, down to a key typed. Reading at each
     * would fetch every time, and on a host take this person's other forge tokens back. The start
     * reads anew and has the last word.
     *
     * @param context The machine.
     * @param name The project's name.
     * @throws Refused By the contract's reasons.
     */
    public static void takeToAsk(final PoreloContext context, final String name) throws Refused {
        new ProjectTaking(
                        context,
                        IdentityOrganization::real,
                        OrganizationAccess.lent(context),
                        OrganizationProjects.of(context))
                .takenToAsk(name);
    }

    /**
     * See {@link #takeToAsk}.
     *
     * @param name The project's name.
     * @throws Refused By the contract's reasons.
     */
    void takenToAsk(final String name) throws Refused {
        if (ProjectSource.resolve(context, name).file() == null) {
            toTheEnd(() -> takenAnew(name, true));
        } else if (isPlaced(name)) {
            toTheEnd(() -> takenAnew(name, true));
        }
    }

    /**
     * Takes a project again that an earlier start or question placed here, after its file has
     * changed; one that never was is left for its first start.
     *
     * @param context The machine.
     * @param name The project's name.
     * @throws Refused By the contract's reasons, naming the revision that goes on counting.
     */
    public static void takeAgain(final PoreloContext context, final String name) throws Refused {
        new ProjectTaking(
                        context,
                        IdentityOrganization::real,
                        OrganizationAccess.lent(context),
                        OrganizationProjects.of(context))
                .takenAgain(name);
    }

    /**
     * See {@link #takeAgain}.
     *
     * @param name The project's name.
     * @throws Refused By the contract's reasons.
     */
    void takenAgain(final String name) throws Refused {
        if (isPlaced(name)) {
            toTheEnd(() -> takenAnew(name, false));
        }
    }

    private boolean isPlaced(final String name) {
        return !DefaultProject.is(name)
                && name.matches(Project.NAME_PATTERN)
                && projects.placedAt(name) != null;
    }

    /** What takes a project. */
    @FunctionalInterface
    private interface Taking {
        void take() throws Refused;
    }

    /** It fills a clone and records it: whoever asked may go, what is begun is ended. */
    private static void toTheEnd(final Taking taking) throws Refused {
        CalledOff.check();
        ToTheEnd.of(
                Refused.class,
                () -> {
                    taking.take();
                    return Boolean.TRUE;
                });
        CalledOff.check();
    }

    /**
     * Takes a project once more, or for the first time.
     *
     * @param name The project's name.
     * @param unlessRecent Whether what was found a moment ago is answer enough.
     */
    private void takenAnew(final String name, final boolean unlessRecent) throws Refused {
        final Asked asked = ASKED.computeIfAbsent(projects.recordOf(name), at -> new Asked());
        asked.lock.lock();
        try {
            final Instant placed = projects.placedAt(name);
            if (unlessRecent) {
                final Refused refused = asked.refused;
                if (refused != null && java.util.Objects.equals(asked.placed, placed)) {
                    if (isRecent(asked.when, ASKED_AGAIN)) {
                        throw new Refused(
                                refused.code(),
                                refused.reason(),
                                String.valueOf(refused.getMessage()));
                    }
                } else if (placed != null
                        && isRecent(placed, isHosted(name) ? ASKED_AGAIN_ON_A_HOST : ASKED_AGAIN)) {
                    return;
                } else if (placed == null && isRecent(asked.unknown, ASKED_AGAIN)) {
                    return;
                }
            }
            try {
                taken(name);
                asked.refused = null;
                asked.unknown = projects.placedAt(name) == null ? Instant.now() : Instant.EPOCH;
            } catch (final Refused ex) {
                // Placed, and refused for its conversation alone; any other refusal placed nothing,
                // and what another process placed meanwhile ends it.
                final boolean taken = NO_CONVERSATION.equals(ex.reason());
                final Refused said = taken ? ex : stillJudged(name, ex);
                asked.refused = said;
                asked.when = Instant.now();
                asked.placed = taken ? projects.placedAt(name) : placed;
                throw said;
            }
        } finally {
            asked.lock.unlock();
        }
    }

    private static boolean isRecent(final Instant when, final Duration bound) {
        final Duration age = Duration.between(when, Instant.now());
        return !age.isNegative() && age.compareTo(bound) < 0;
    }

    private boolean isHosted(final String name) {
        try {
            return projects.host(name) != null;
        } catch (final IOException ex) {
            // The taking reads the same file and says that it does not read.
            return false;
        }
    }

    /** Nothing was placed: says by which revision this machine goes on judging. */
    private Refused stillJudged(final String name, final Refused refused) {
        final String revision;
        try {
            final OrganizationProjects.Placed placed = projects.find(name);
            if (placed == null) {
                return refused;
            }
            revision = placed.revision();
        } catch (final IOException ex) {
            return refused;
        }
        return new Refused(
                refused.code(),
                refused.reason(),
                refused.getMessage()
                        + "; Porelo still judges "
                        + name
                        + " by revision "
                        + revision);
    }

    /**
     * Takes a project, or leaves one that is not the organization's alone.
     *
     * @param name The project's name.
     * @throws Refused By the contract's reasons.
     */
    public void taken(final String name) throws Refused {
        if (DefaultProject.is(name) || !name.matches(Project.NAME_PATTERN)) {
            return;
        }
        try {
            final OrganizationProjects.Placed host = projects.host(name);
            if (host != null) {
                final String from = host.fetchFrom() == null ? host.address() : host.fetchFrom();
                final java.util.function.@Nullable BooleanSupplier named = hostForge;
                final HostForgeAccess forge =
                        named == null
                                ? new HostForgeAccess(context, host.fetchFrom(), access)
                                : new HostForgeAccess(
                                        context,
                                        host.fetchFrom(),
                                        access,
                                        () ->
                                                java.nio.file.Files.isRegularFile(
                                                        context.paths().hostProgram()),
                                        named);
                place(
                        name,
                        host.address(),
                        from,
                        forge,
                        // A push at this moment can take the token back: one more with a new one.
                        forge.asksFor(from) ? 2 : 1,
                        host.keys());
                return;
            }
            fromTheOrganization(name);
        } catch (final HostForgeAccess.Denied ex) {
            throw new Refused(ex.code(), ex.reason(), name + " is not started: " + ex.getMessage());
        } catch (final IOException | CommandException ex) {
            throw cannotSay(name);
        }
    }

    private void fromTheOrganization(final String name) throws Refused, IOException {
        final IdentityOrganization.Reading reading;
        try {
            reading = IdentityOrganization.read(context, opener);
        } catch (final IdentityChange.Refused ex) {
            if (projects.find(name) == null && isLocal(name)) {
                return;
            }
            final String reason = ex.reason();
            throw new Refused(
                    ex.code(),
                    reason == null ? OrganizationQuestions.Refused.CANNOT_SAY : reason,
                    String.valueOf(ex.getMessage()));
        }
        if (reading == null) {
            return;
        }
        final OrganizationQuestions answers = reading.answers();
        final boolean named =
                answers.getProjects().stream().anyMatch(each -> each.project().equals(name));
        if ((reading.stale() || !answers.whole()) && (named || projects.find(name) != null)) {
            // Even with the project's own repository in reach: its keys are what is stale.
            throw cannotSay(name);
        }
        if (!named) {
            // A project the organization no longer names is this machine's no more.
            projects.forget(name);
            return;
        }
        final String address =
                answers.getProjectRepository(name)
                        .orElseThrow(
                                () ->
                                        new Refused(
                                                66,
                                                "not-opened",
                                                "the organization files no repository for "
                                                        + name));
        final List<OrganizationProjects.Key> keys = new ArrayList<>();
        for (final OrganizationQuestions.SigningKey each : answers.signingKeys(name)) {
            keys.add(
                    new OrganizationProjects.Key(
                            each.login(),
                            each.role(),
                            each.key(),
                            each.validFrom(),
                            each.validUntil(),
                            each.revokedSince()));
        }
        // Reached as this person reaches the organization: over ssh when it is named over ssh.
        String reached = address;
        try {
            reached =
                    IdentityOrganization.repository(context)
                            .map(organization -> OrganizationAccess.reached(organization, address))
                            .orElse(address);
        } catch (final IdentityChange.Refused ex) {
            // Settings that do not read say nothing of the form: the address as filed.
        }
        place(name, address, reached, access, 1, keys);
    }

    private boolean isLocal(final String name) {
        return ProjectSource.resolve(context, name).outcome() == ProjectSource.Outcome.RECORDED;
    }

    private void place(
            final String name,
            final String address,
            final String from,
            final FetchAccess fetching,
            final int tries,
            final List<OrganizationProjects.Key> keys)
            throws Refused, IOException {
        final ProjectFiles file =
                OrganizationKeeping.found()
                        .projectFiles(
                                context.runner(),
                                fetching,
                                CommitSigning.agent(""),
                                context.paths().projects().projectFileMemory());
        final Path clone = context.paths().projects().organizationClone(name);
        final java.util.concurrent.atomic.AtomicReference<@Nullable String> was =
                new java.util.concurrent.atomic.AtomicReference<>();
        // Judged under the lock as well: a start judged older must not place over a newer one.
        final ProjectFiles.Read read =
                FileLocks.holding(
                        context.paths().projects().organizationCloneLock(name),
                        () -> {
                            // Before the checkout is filled: a record nobody can read stops here.
                            final OrganizationProjects.Placed before = projects.find(name);
                            was.set(before == null ? null : before.revision());
                            try {
                                final ProjectFiles.Placement placement =
                                        (judged, copy) -> {
                                            final String revision = judged.revision();
                                            if (revision != null && namesItself(judged, name)) {
                                                fill(clone, revision, copy);
                                            }
                                        };
                                ProjectFiles.Read judged =
                                        file.read(from, questionKeys(keys), placement);
                                for (int left = tries - 1;
                                        left > 0
                                                && ProjectFiles.CANNOT_SAY.equals(judged.state())
                                                // A silent host is not waited for again.
                                                && judged.cause()
                                                        != OrganizationUnreachable.Cause.TIMEOUT;
                                        left--) {
                                    judged = file.read(from, questionKeys(keys), placement);
                                }
                                final String revision = judged.revision();
                                if (ProjectFiles.READ.equals(judged.state())
                                        && revision != null
                                        && namesItself(judged, name)) {
                                    // Under the lock, in the order they were placed; before the
                                    // record, so a crash between them repeats a line and loses
                                    // none.
                                    applied(name, address, judged, was.get());
                                    recording.keep(
                                            new OrganizationProjects.Placed(
                                                    name,
                                                    revision,
                                                    address,
                                                    null,
                                                    List.copyOf(keys),
                                                    null));
                                }
                                return judged;
                            } catch (final IOException | RuntimeException ex) {
                                putBack(clone, before, ex);
                                throw ex;
                            }
                        });
        if (ProjectFiles.REFUSED.equals(read.state())) {
            throw new Refused(
                    65,
                    OrganizationQuestions.Refused.REFUSED_STATE,
                    name + " is not started: " + read.why());
        }
        if (!ProjectFiles.READ.equals(read.state()) || read.revision() == null) {
            throw cannotSay(name);
        }
        if (!namesItself(read, name)) {
            // Tasks are found by the name in the file: it would reach another project's.
            throw new Refused(
                    65,
                    OrganizationQuestions.Refused.REFUSED_STATE,
                    name + " is not started: its project.yml names another project");
        }
        final Project project = context.projectReader().read(clone.resolve("project.yml"));
        for (final String scheme : project.mail().conversations()) {
            try {
                ProjectMembers.settings(context, project, scheme);
            } catch (final ProjectMembers.NoConversation ex) {
                // Never a refusal: a conversation the start names is kept on this machine's own
                // homeserver then.
                continue;
            } catch (final ProjectMembers.Withheld ex) {
                throw new Refused(78, NO_CONVERSATION, String.valueOf(ex.getMessage()));
            }
        }
    }

    /**
     * An address as the log may keep it: a query or a person's part can carry a token, and a host's
     * file is read unjudged, so what it steers a terminal with goes too.
     *
     * @param address The address.
     * @return Where it leads, and nothing else.
     */
    static String logged(final String address) {
        return StartStep.cleanLines(address)
                .replace("\n", "")
                .replaceAll("[?#].*$", "")
                .replaceAll("^([a-zA-Z][a-zA-Z0-9+.-]*://)[^/@]*@", "$1")
                .strip();
    }

    /**
     * A project's file is its permissions: one that changed shows afterwards, the same does not.
     */
    private void applied(
            final String name,
            final String address,
            final ProjectFiles.Read read,
            final @Nullable String was) {
        final String revision = String.valueOf(read.revision());
        if (revision.equals(was)) {
            return;
        }
        final String signer = read.signer();
        EventLog.record(
                context,
                EventLog.PROJECT_APPLIED,
                name,
                "",
                "revision "
                        + revision
                        + " from "
                        + logged(address)
                        + (was == null ? "" : ", was " + was)
                        + (signer == null ? "" : ", signed by " + signer));
    }

    private static boolean namesItself(final ProjectFiles.Read read, final String name) {
        final Project project = read.project();
        return project != null && name.equals(project.name());
    }

    /** What was not recorded is not used: the record names the revision and the keys of before. */
    private void putBack(
            final Path clone,
            final OrganizationProjects.@Nullable Placed before,
            final Exception why) {
        if (before == null || !Files.isDirectory(clone.resolve(".git"))) {
            return;
        }
        try {
            git(clone, Map.of(), "checkout", "-q", "-f", "-B", "main", before.revision());
            git(clone, Map.of(), "clean", "-qfdx");
        } catch (final IOException | RuntimeException ex) {
            why.addSuppressed(ex);
            withdraw(clone, why);
        }
    }

    /** Takes the file away that no record is of: the project counts as not here until taken. */
    private static void withdraw(final Path clone, final Exception why) {
        try {
            Files.deleteIfExists(clone.resolve("project.yml"));
        } catch (final IOException ex) {
            why.addSuppressed(ex);
        }
    }

    private void fill(final Path clone, final String revision, final ProjectFiles.Copy copy)
            throws IOException {
        if (!Files.isDirectory(clone.resolve(".git"))) {
            final Path template = Files.createTempDirectory("porelo-empty-template-");
            try {
                org.fuin.porelo.wire.Directories.create(clone);
                git(clone, Map.of(), "init", "-q", "--template=" + template, ".");
            } finally {
                Files.deleteIfExists(template);
            }
        }
        // The file judged is the bytes placed: the repository's attributes turn nothing at
        // checkout.
        final Path attributes = clone.resolve(".git/info/attributes");
        org.fuin.porelo.wire.Directories.create(attributes.getParent());
        Files.writeString(attributes, "* -text -ident -working-tree-encoding -filter\n");
        copy.fill(clone);
        if (!run(clone, Map.of(), List.of("cat-file", "-e", revision + "^{commit}")).successful()) {
            throw new IOException("the revision judged cannot be copied into " + clone);
        }
        git(clone, Map.of(), "checkout", "-q", "-f", "-B", "main", revision);
        git(clone, Map.of(), "clean", "-qfdx");
    }

    private void git(
            final Path clone, final Map<String, String> variables, final String... arguments)
            throws IOException {
        if (!run(clone, variables, List.of(arguments)).successful()) {
            throw new IOException("git " + arguments[0] + " failed in " + clone);
        }
    }

    /** Git with nothing of this person's configuration or hooks, as the organization's is run. */
    private CommandResult run(
            final Path clone, final Map<String, String> variables, final List<String> arguments) {
        final List<String> all =
                new ArrayList<>(
                        List.of(
                                "git",
                                "--no-replace-objects",
                                "-c",
                                "core.hooksPath=/dev/null",
                                "-c",
                                "core.fsmonitor=false",
                                "-c",
                                "core.sshCommand=ssh",
                                "-c",
                                "credential.helper=",
                                "-c",
                                "http.followRedirects=false"));
        all.addAll(arguments);
        return context.runner()
                .run(
                        Command.of(all)
                                .in(clone)
                                .withEnvironment(variables)
                                .withChosenEnvironment(
                                        Map.of(
                                                "PATH",
                                                System.getenv()
                                                        .getOrDefault("PATH", "/usr/bin:/bin"),
                                                "LC_ALL",
                                                "C",
                                                "GIT_CONFIG_NOSYSTEM",
                                                "1",
                                                "GIT_CONFIG_GLOBAL",
                                                "/dev/null",
                                                "GIT_ATTR_NOSYSTEM",
                                                "1",
                                                "GIT_NO_REPLACE_OBJECTS",
                                                "1",
                                                "GIT_NO_LAZY_FETCH",
                                                "1",
                                                "GIT_ALLOW_PROTOCOL",
                                                "file:ssh:https",
                                                "GIT_TERMINAL_PROMPT",
                                                "0")));
    }

    private static List<OrganizationQuestions.SigningKey> questionKeys(
            final List<OrganizationProjects.Key> keys) {
        return keys.stream()
                .map(
                        each ->
                                new OrganizationQuestions.SigningKey(
                                        each.login(),
                                        each.role(),
                                        each.key(),
                                        each.validFrom(),
                                        each.validUntil(),
                                        each.revokedSince()))
                .toList();
    }

    private static Refused cannotSay(final String name) {
        return new Refused(
                69,
                OrganizationQuestions.Refused.CANNOT_SAY,
                "cannot say whether "
                        + name
                        + " may start: the organization or its repository is out of reach");
    }
}
