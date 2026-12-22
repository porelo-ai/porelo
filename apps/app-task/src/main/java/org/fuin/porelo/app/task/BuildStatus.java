package org.fuin.porelo.app.task;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.cli.TerminalText;
import org.fuin.porelo.app.kernel.GitCredentialNames;
import org.fuin.porelo.app.messaging.HostPerson;
import org.fuin.porelo.app.model.BuildsNeed;
import org.fuin.porelo.app.model.CredentialDeclarations;
import org.fuin.porelo.app.model.DefaultProject;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.HostCentral;
import org.fuin.porelo.app.model.MissingCredential;
import org.fuin.porelo.app.model.NeedCredentials;
import org.fuin.porelo.app.model.OrganizationProjects;
import org.fuin.porelo.app.model.ProjectSource;
import org.fuin.porelo.app.model.RepositoryAddress;
import org.fuin.porelo.app.model.TaskBuilds;
import org.fuin.porelo.app.model.WorkOrigin;
import org.fuin.porelo.build.api.Build;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.build.api.BuildRefused;
import org.fuin.porelo.build.api.LendingRefused;
import org.fuin.porelo.build.api.Target;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.gate.LocalRepository;
import org.fuin.porelo.wire.Directories;
import org.jspecify.annotations.Nullable;

/**
 * The answer to one question about a project's build.
 *
 * @param project The project key.
 * @param repository The repository key.
 * @param branch The branch asked about, or null for a commit query.
 * @param commit The full object name.
 * @param verdict The forge's verdict.
 * @param detail More from the forge.
 * @param jobs The jobs and their requested log text.
 * @param runs The runs in the reader's order, with trigger and id when named.
 */
public record BuildStatus(
        String project,
        String repository,
        @Nullable String branch,
        String commit,
        String verdict,
        String detail,
        List<Build.Job> jobs,
        List<Build.Run> runs) {

    /**
     * Keeps the answer's job list immutable.
     *
     * @param project The project key.
     * @param repository The repository key.
     * @param branch The branch, or null.
     * @param commit The object name.
     * @param verdict The verdict.
     * @param detail More from the forge.
     * @param jobs The jobs.
     * @param runs The runs.
     */
    public BuildStatus {
        final Build bounded = new Build(verdict, jobs, detail, runs);
        jobs = bounded.jobs();
        runs = bounded.runs();
    }

    enum Reason {
        UNKNOWN_PROJECT(2),
        REPOSITORY_REQUIRED(64),
        INVALID_REVISION(64),
        NO_BUILDS(78),
        HOST_UNREAD(78),
        CREDENTIAL_UNAVAILABLE(77),
        READER_UNAVAILABLE(69),
        NO_BRANCH(69),
        UNREACHABLE(69),
        RATE_LIMITED(69),
        CREDENTIAL_REFUSED(69),
        NO_SUCH_REPOSITORY(69);

        final int code;

        Reason(int code) {
            this.code = code;
        }
    }

    /** Public for the tests that use it, which live in another package. */
    public static final class Refused extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final Reason reason;
        private final int code;

        Refused(final Reason reason, final String sentence) {
            this(reason, sentence, reason.code);
        }

        private Refused(final Reason reason, final String sentence, final int code) {
            super(sentence);
            this.reason = reason;
            this.code = code;
        }

        /** A token withheld from the forge's address, under the exit code its refusal names. */
        static Refused withheld(final String sentence, final int code) {
            return new Refused(Reason.CREDENTIAL_UNAVAILABLE, sentence, code);
        }

        /** Public for the tests that use it, which live in another package. */
        public int code() {
            return code;
        }
    }

    /** Public for the tests that use it, which live in another package. */
    public record Request(
            @Nullable String project,
            @Nullable String repository,
            @Nullable String branch,
            @Nullable String commit,
            String logs) {}

    static BuildStatus read(
            final PoreloContext context,
            final Request request,
            final BuildStatusCommand.Factory factory,
            final PrintWriter err)
            throws IOException {
        return read(
                context,
                request,
                factory,
                err,
                new HostPerson(context),
                OrganizationProjects.of(context));
    }

    /** Public for the tests that use it, which live in another package. */
    public static BuildStatus read(
            final PoreloContext context,
            final Request request,
            final BuildStatusCommand.Factory factory,
            final PrintWriter err,
            final HostPerson host,
            final OrganizationProjects hosted)
            throws IOException {
        // Only a host's file may add builds, as at a task's start.
        if (request.commit() != null
                && !request.commit().matches("(?i)([0-9a-f]{40}|[0-9a-f]{64})")) {
            throw new Refused(
                    Reason.INVALID_REVISION,
                    "--commit needs a full hexadecimal object name (40 or 64 characters); "
                            + "use git rev-parse HEAD, or ask with --branch=<name>.");
        }
        final WorkOrigin.Choice checkout = request.project() == null ? checkout(context) : null;
        final String name =
                request.project() == null
                        ? Objects.requireNonNull(
                                        checkout, "an inferred project has a checkout match")
                                .project()
                        : request.project();
        if (DefaultProject.is(name)) {
            throw noBuilds(name);
        }
        final Project project;
        try {
            project = context.projectReader().read(ProjectSource.require(context, name));
        } catch (ProjectException ex) {
            throw new Refused(
                    Reason.UNKNOWN_PROJECT,
                    String.valueOf(ex.getMessage())
                            + ". Use -p <project> from 'porelo project list'.");
        }
        final var builds =
                project.builds() == null
                        ? BuildsWiring.hostBuilds(project, onHost(host), hosted)
                        : project.builds();
        if (builds == null) {
            throw noBuilds(project.name());
        }
        final Repository repository = repository(project, request.repository(), checkout);
        // As a task's start does: a repository without its own address is the project's.
        final String upstream =
                repository.upstream() != null ? repository.upstream() : project.upstream();
        if (upstream == null) {
            throw noBuilds(project.name());
        }
        final Build.Logs logs = Build.Logs.of(request.logs());
        // Asked first so that host forge settings that do not read refuse the query by name, before
        // the vault is opened or a reader started.
        try {
            BuildsNeed.onHostForge(context, builds, HostCentral.ATTRIBUTES);
        } catch (ProjectException ex) {
            throw new Refused(Reason.CREDENTIAL_UNAVAILABLE, String.valueOf(ex.getMessage()));
        }
        context.openIfShut(true, true, err);
        final MissingCredential missing;
        try {
            missing =
                    project.builds() == null
                            ? BuildsWiring.missing(context, builds, upstream, "restart")
                            : null;
        } catch (ProjectException ex) {
            throw new Refused(Reason.CREDENTIAL_UNAVAILABLE, String.valueOf(ex.getMessage()));
        }
        if (missing != null) {
            return new BuildStatus(
                    project.name(),
                    repository.name(),
                    request.branch(),
                    request.commit() == null ? "" : request.commit(),
                    Build.UNKNOWN,
                    BuildsWiring.problem(project, missing),
                    List.of(),
                    List.of());
        }
        final Target target;
        try {
            target = BuildTarget.of(context, upstream, builds.api(), builds);
        } catch (ProjectException ex) {
            throw new Refused(Reason.CREDENTIAL_UNAVAILABLE, String.valueOf(ex.getMessage()));
        } catch (BuildWatch.NotNow ex) {
            throw new Refused(
                    Reason.CREDENTIAL_UNAVAILABLE,
                    ex.reason() == BuildWatch.NotNow.Reason.VAULT_SHUT
                            ? "the vault is shut; run 'porelo vault unlock --passphrase-command', then retry this build query."
                            : context.vault().exists()
                                            || ex.reason() == BuildWatch.NotNow.Reason.API_REFUSED
                                    ? String.valueOf(ex.getMessage())
                                    : "there is no vault; run 'porelo vault init', then declare the credential these builds need with 'porelo credentials declare'.");
        }
        // Found once the question is known to be askable, so the refusal below cannot fail to name
        // it.
        final org.fuin.porelo.core.credential.Credential refusedCredential =
                BuildsNeed.credential(new NeedCredentials(context), builds, upstream);
        final boolean hostPerson = hostPerson(context, builds, refusedCredential);
        final Path root = context.paths().tasks().buildQueries();
        Directories.create(
                root,
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        final Path directory =
                Files.createTempDirectory(
                        root,
                        "query-",
                        PosixFilePermissions.asFileAttribute(
                                PosixFilePermissions.fromString("rwx------")));
        final Path socket = directory.resolve("reader.sock");
        try (var reader = factory.open(context, builds.adapter(), socket)) {
            final String commit =
                    request.branch() == null
                            ? Objects.requireNonNull(request.commit(), "one revision is required")
                            : reader.head(target, request.branch());
            if (commit.isEmpty()) {
                throw new Refused(
                        Reason.NO_BRANCH,
                        "no branch "
                                + request.branch()
                                + " in "
                                + target.upstream()
                                + "; choose an existing --branch=<name> or a full --commit=<sha>.");
            }
            final Build build = reader.build(target, commit, logs);
            final Build safe = redacted(build, target);
            return new BuildStatus(
                    project.name(),
                    repository.name(),
                    request.branch(),
                    redacted(commit, target),
                    safe.verdict(),
                    safe.detail(),
                    safe.jobs(),
                    safe.runs());
        } catch (BuildRefused ex) {
            throw forgeRefusal(ex, refusedCredential, hostPerson, target);
        } catch (Refused ex) {
            throw new Refused(ex.reason, redacted(String.valueOf(ex.getMessage()), target));
        } catch (LendingRefused ex) {
            throw Refused.withheld(
                    redacted(String.valueOf(ex.getMessage()), target), ex.exitCode());
        } catch (RuntimeException ex) {
            // An adapter can echo its token in any exception or cause; none may reach CliErrors.
            throw new BuildReaderException(
                    "the build reader gave no answer; retry the query, then check the reader installation");
        } finally {
            Files.deleteIfExists(socket);
            Files.delete(directory);
        }
    }

    private static Build redacted(final Build build, final Target target) {
        return new Build(
                build.verdict(),
                build.jobs().stream()
                        .map(
                                job ->
                                        new Build.Job(
                                                redactedField(job.name(), Build.MOST_TEXT, target),
                                                redactedField(
                                                        job.result(), Build.MOST_TEXT, target),
                                                job.log() == null
                                                        ? null
                                                        : redacted(job.logText(), target)
                                                                .getBytes(
                                                                        java.nio.charset
                                                                                .StandardCharsets
                                                                                .UTF_8),
                                                redactedOptional(job.run(), target),
                                                job.failedTests() == null
                                                        ? null
                                                        : job.failedTests().stream()
                                                                .map(
                                                                        test ->
                                                                                redactedField(
                                                                                        test,
                                                                                        Build
                                                                                                .MOST_TEXT,
                                                                                        target))
                                                                .toList(),
                                                forgePage(job.url(), target)))
                        .toList(),
                redacted(build.detail(), target),
                build.runs().stream()
                        .map(
                                run ->
                                        new Build.Run(
                                                redactedField(run.name(), Build.MOST_TEXT, target),
                                                        redactedField(
                                                                run.result(),
                                                                Build.MOST_TEXT,
                                                                target),
                                                redactedOptional(run.event(), target),
                                                        redactedOptional(run.id(), target)))
                        .toList());
    }

    private static @Nullable String redactedOptional(
            final @Nullable String text, final Target target) {
        return text == null ? null : redactedField(text, Build.MOST_ID, target);
    }

    private static String redactedField(final String text, final int most, final Target target) {
        final String normalized = org.fuin.porelo.wire.BuildFields.flat(target.token());
        final List<String> tokens =
                java.util.stream.Stream.of(
                                target.token(),
                                normalized,
                                normalized.toLowerCase(java.util.Locale.ROOT))
                        .filter(token -> !token.isEmpty())
                        .distinct()
                        .sorted(java.util.Comparator.comparingInt(String::length).reversed())
                        .toList();
        String safe = text;
        // A bound may leave only the beginning of a credential after a repository-controlled label.
        if (text.codePointCount(0, text.length()) >= most) {
            safe = withoutTokenPrefix(text, tokens);
        }
        for (final String token : tokens) {
            safe = safe.replace(token, "[redacted]");
        }
        return safe;
    }

    private static String withoutTokenPrefix(final String text, final List<String> tokens) {
        final int points = text.codePointCount(0, text.length());
        for (int count = points; count > 0; count--) {
            final int start = text.offsetByCodePoints(text.length(), -count);
            final String suffix = text.substring(start);
            if (tokens.stream().anyMatch(token -> token.startsWith(suffix))) {
                return text.substring(0, start) + "[redacted]";
            }
        }
        return text;
    }

    private static @Nullable String forgePage(final @Nullable String page, final Target target) {
        final String host = GitCredentialNames.hostOf(target.upstream());
        if (page == null
                || host == null
                || !host.equalsIgnoreCase(java.net.URI.create(page).getHost())) {
            return null;
        }
        return redacted(page, target);
    }

    private static String redacted(final String text, final Target target) {
        return text.replace(target.token(), "[redacted]");
    }

    /** Whether this is a host, whose file may add builds; refused when that cannot be read. */
    private static boolean onHost(final HostPerson host) {
        try {
            return host.present();
        } catch (HostPerson.Refused ex) {
            throw new Refused(Reason.HOST_UNREAD, String.valueOf(ex.getMessage()));
        }
    }

    private static Refused noBuilds(final String project) {
        return new Refused(
                Reason.NO_BUILDS,
                "project '"
                        + project
                        + "' has no builds: configuration; builds: needs security_class: online. "
                        + (DefaultProject.is(project)
                                ? "Follow a project with builds:; default's settings are fixed. "
                                : "Configure builds: in its project file. ")
                        + "See the builds: example in doc/project-file.md ('The project file').");
    }

    private static WorkOrigin.Choice checkout(final PoreloContext context) {
        final Path top = LocalRepository.topLevel(context.runner(), Path.of("."));
        if (top != null) {
            final var origin =
                    context.runner()
                            .run(
                                    Command.of(
                                            "git",
                                            "-C",
                                            top.toString(),
                                            "remote",
                                            "get-url",
                                            "origin"));
            if (origin.successful()) {
                final WorkOrigin.Choice found =
                        WorkOrigin.placedNaming(
                                context,
                                RepositoryAddress.withoutCredential(
                                        origin.standardOutput().strip()));
                if (found != null) {
                    return found;
                }
            }
        }
        throw new Refused(
                Reason.UNKNOWN_PROJECT,
                "this checkout's origin matches no project of this machine; name one with -p <project>");
    }

    private static Repository repository(
            final Project project,
            final @Nullable String named,
            final WorkOrigin.@Nullable Choice checkout) {
        final String key = named != null ? named : checkout == null ? null : checkout.repository();
        if (key == null && project.allRepositories().size() != 1) {
            throw new Refused(
                    Reason.REPOSITORY_REQUIRED,
                    "choose a repository with -r <name>; project '"
                            + project.name()
                            + "' has: "
                            + String.join(", ", project.repositoryNames()));
        }
        try {
            return GateSupport.repository(project, key);
        } catch (ProjectException ex) {
            throw new Refused(
                    Reason.REPOSITORY_REQUIRED,
                    String.valueOf(ex.getMessage())
                            + ". Choose -r <name> from: "
                            + String.join(", ", project.repositoryNames()));
        }
    }

    /** Whether the credential is the person's token at the host's own forge. */
    private static boolean hostPerson(
            final PoreloContext context,
            final org.fuin.porelo.core.project.Builds builds,
            final org.fuin.porelo.core.credential.Credential credential) {
        try {
            return NeedCredentials.PERSON.equals(credential.holder())
                    && BuildsNeed.onHostForge(context, builds, HostCentral.ATTRIBUTES);
        } catch (ProjectException ex) {
            return false;
        }
    }

    private static Refused forgeRefusal(
            final BuildRefused ex,
            final org.fuin.porelo.core.credential.Credential credential,
            final boolean hostPerson,
            final Target target) {
        final Reason reason;
        final String next;
        switch (ex.reason()) {
            case UNREACHABLE -> {
                reason = Reason.UNREACHABLE;
                next = "check the forge API address and connection, then retry";
            }
            case RATE_LIMITED -> {
                reason = Reason.RATE_LIMITED;
                next =
                        ex.retryAfterSeconds() == 0
                                ? "retry after the forge's rate limit resets"
                                : "retry after " + ex.retryAfterSeconds() + " seconds";
            }
            case CREDENTIAL_REFUSED -> {
                reason = Reason.CREDENTIAL_REFUSED;
                next =
                        hostPerson
                                ? "the host's forge no longer takes the person's token; run 'porelo"
                                        + " host forge-token' for a new one, then retry"
                                : "replace the value of '"
                                        + credential.id()
                                        + "' with '"
                                        + CredentialDeclarations.storeCommandFor(credential)
                                        + "', then retry";
            }
            case NO_SUCH_REPOSITORY -> {
                reason = Reason.NO_SUCH_REPOSITORY;
                next =
                        "check the repository upstream in the project file and the credential's access, then retry";
            }
            default -> throw new IllegalStateException("every forge refusal has a next action");
        }
        return new Refused(
                reason,
                redacted(ex.reason().wire() + ": " + ex.detail() + "; " + next + ".", target));
    }

    /**
     * Returns the result a script branches on.
     *
     * @return One for a failed or cancelled build, zero for every other answer.
     */
    public int exitCode() {
        return Build.FAILURE.equals(verdict) || Build.CANCELLED.equals(verdict) ? 1 : 0;
    }

    /**
     * Returns the answer's fields as JSON values.
     *
     * @return One object's fields, including each job's log as text.
     */
    public Map<String, Object> json() {
        final Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("project", project);
        answer.put("repository", repository);
        answer.put("branch", branch);
        answer.put("commit", commit);
        answer.put("verdict", verdict);
        answer.put("detail", detail);
        answer.put(
                "jobs",
                jobs.stream()
                        .map(
                                job -> {
                                    final Map<String, Object> each =
                                            new LinkedHashMap<>(
                                                    new TaskBuilds.Job(
                                                                    job.name(),
                                                                    job.result(),
                                                                    null,
                                                                    job.run(),
                                                                    job.failedTests(),
                                                                    job.url())
                                                            .asMap());
                                    each.put("log", shownLog(job));
                                    return each;
                                })
                        .toList());
        if (!runs.isEmpty()) {
            answer.put(
                    "runs",
                    runs.stream()
                            .map(
                                    run ->
                                            new TaskBuilds.Run(
                                                            run.name(),
                                                            run.result(),
                                                            run.event(),
                                                            run.id())
                                                    .asMap())
                            .toList());
        }
        return answer;
    }

    /**
     * Returns the build for a terminal.
     *
     * @return Its commit, verdict, jobs and requested logs.
     */
    public String human() {
        final StringBuilder text =
                new StringBuilder("commit: ").append(commit).append("\nverdict: ").append(verdict);
        if (!detail.isEmpty()) {
            text.append("\ndetail: ").append(detail);
        }
        final java.util.Set<String> unique = new java.util.HashSet<>();
        for (final Build.Run run : runs) {
            final String id = run.id();
            if (id != null && runs.stream().filter(each -> id.equals(each.id())).count() == 1) {
                unique.add(id);
            }
            text.append("\nrun: ").append(run.name()).append(" - ").append(run.result());
            if (run.event() != null || run.id() != null) {
                text.append(" (");
                if (run.event() != null) {
                    text.append(run.event());
                }
                if (run.id() != null) {
                    text.append(run.event() == null ? "id: " : ", id: ").append(run.id());
                }
                text.append(')');
            }
            if (id != null && unique.contains(id)) {
                for (final Build.Job job : jobs) {
                    if (id.equals(job.run())) {
                        appendJob(text, job, "  ");
                    }
                }
            }
        }
        for (final Build.Job job : jobs) {
            if (!unique.contains(job.run())) {
                appendJob(text, job, "");
            }
        }
        return terminalText(text.toString());
    }

    private static String shownLog(final Build.Job job) {
        return Build.FAILURE.equals(job.result()) && job.failedTests() != null ? "" : job.logText();
    }

    private static void appendJob(
            final StringBuilder text, final Build.Job job, final String indent) {
        text.append('\n')
                .append(indent)
                .append("job: ")
                .append(job.name())
                .append(" - ")
                .append(job.result());
        if (Build.FAILURE.equals(job.result()) && job.failedTests() != null) {
            for (final String test : job.failedTests()) {
                text.append('\n').append(indent).append("  test: ").append(test);
            }
        } else if (!shownLog(job).isEmpty()) {
            text.append('\n')
                    .append(indent)
                    .append("log: ")
                    .append(job.name())
                    .append('\n')
                    .append(shownLog(job));
        }
        if (job.url() != null) {
            text.append('\n').append(indent).append("  page: ").append(job.url());
        }
    }

    /**
     * Returns forge text safe for a terminal, each line escaped as {@link TerminalText#line}.
     *
     * <p>A Windows line end is shown as a line end; a carriage return anywhere else is escaped, so
     * it cannot move the cursor back over what was printed.
     *
     * @param text What the forge or its reader said.
     * @return The same, safe to print.
     */
    static String terminalText(final String text) {
        return java.util.Arrays.stream(text.replace("\r\n", "\n").split("\n", -1))
                .map(TerminalText::line)
                .collect(java.util.stream.Collectors.joining("\n"));
    }
}
