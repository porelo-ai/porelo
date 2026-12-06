package org.fuin.porelo.app.task;

import java.io.IOException;
import java.io.Serial;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Map;
import java.util.Optional;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.TaskGiven;
import org.fuin.porelo.app.messaging.InboundFilter;
import org.fuin.porelo.app.model.NeedCredentials;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.ForgeIssuesRefused;
import org.fuin.porelo.build.api.InstalledBuildReader;
import org.fuin.porelo.build.api.InstalledIssuesReader;
import org.fuin.porelo.build.api.IssuesProtocol;
import org.fuin.porelo.build.api.TrackerIssue;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialNeed;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.core.project.IssuesInstance;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ServiceInstance;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.jspecify.annotations.Nullable;

/**
 * Reads the issue a start names with {@code --issue} on this machine, through the project's issue
 * tracker, and makes it the text the task is given as {@value #FILE}.
 *
 * <p>The credential is found by the need (the tracker's instance, the service {@value #SERVICE},
 * the function {@value #FUNCTION}, held by the person) as a review's is; its token is lent to the
 * adapter for the one call and never reaches the task, a line or a refusal. The text passes the
 * screening a review comment passes, by the project's {@code reviews.comments}: under {@code
 * trusted} the format and size checks alone, otherwise the message filter, given it as the filter's
 * contract takes a review comment in prose: an inbound {@code comment} message from the tracker's
 * host with one text part, failing closed. Every refusal comes before anything is made.
 */
final class IssueOrder {

    /** The name the issue is given under, in {@code /run/porelo/given/}. */
    static final String FILE = "issue.md";

    /** The service the tracker's adapter serves. */
    static final String SERVICE = "issues";

    /** The function that reads one issue. */
    static final String FUNCTION = "read";

    /** The one credential kind the issues contract lends: {@code ForgeAccess} carries a token. */
    static final String TOKEN_KIND = "token";

    private static final java.util.Set<String> TOKENS = java.util.Set.of(TOKEN_KIND);

    /** Opens the tracker's adapter. */
    @FunctionalInterface
    interface Opening {

        /**
         * Starts the adapter and completes its handshake.
         *
         * @param context The machine.
         * @param adapter The adapter's name.
         * @param socket Where it creates its socket.
         * @return The started adapter.
         * @throws BuildReaderException When it is not installed, does not start, or serves no
         *     issues.
         */
        Tracker open(PoreloContext context, String adapter, Path socket);
    }

    /** The message filter's check of outside prose, as a review comment in prose is checked. */
    @FunctionalInterface
    interface Screen {

        /**
         * Checks the text as an inbound comment of one text part from the peer.
         *
         * @param peer The tracker's host.
         * @param text The text the task would be given.
         * @return The rule that refused it, or empty when it may be given.
         * @throws IOException When the filter cannot run; the issue is then withheld.
         */
        Optional<String> refuse(String peer, String text) throws IOException;
    }

    /** One started tracker adapter. */
    interface Tracker extends AutoCloseable {

        /**
         * Tells whether it reads one issue.
         *
         * @return Whether its describe names the function {@value IssueOrder#FUNCTION}.
         */
        boolean reads();

        /**
         * Reads one issue.
         *
         * @param access The tracker's address and the token, lent for this call.
         * @param reference The tracker's own text for the issue.
         * @return The issue.
         */
        TrackerIssue issue(ForgeAccess access, String reference);

        @Override
        void close();
    }

    /** Why the issue is not given, with the start's reason. */
    static final class Refused extends Exception {
        @Serial private static final long serialVersionUID = 1L;

        private final StartRefusal reason;

        Refused(final StartRefusal reason, final String message) {
            super(message);
            this.reason = reason;
        }

        StartRefusal reason() {
            return reason;
        }
    }

    private final PoreloContext context;
    private final Opening opening;
    private final Screen filter;
    private final java.util.function.Supplier<NeedCredentials> needs;

    IssueOrder(
            final PoreloContext context,
            final Opening opening,
            final Screen filter,
            final java.util.function.Supplier<NeedCredentials> needs) {
        this.context = context;
        this.opening = opening;
        this.filter = filter;
        this.needs = needs;
    }

    /**
     * Starts the installed adapter of a tracker.
     *
     * @param context The machine.
     * @param adapter The adapter's name.
     * @param socket Where it creates its socket.
     * @return The started adapter.
     */
    static Tracker installed(final PoreloContext context, final String adapter, final Path socket) {
        final Path executable =
                InstalledBuildReader.find(adapter, context.paths().adapters().roots());
        final InstalledIssuesReader reader =
                new InstalledIssuesReader(executable, adapter, socket, context.limits());
        return new Tracker() {
            @Override
            public boolean reads() {
                return reader.serves(FUNCTION);
            }

            @Override
            public TrackerIssue issue(final ForgeAccess access, final String reference) {
                return reader.issue(access, reference);
            }

            @Override
            public void close() {
                reader.close();
            }
        };
    }

    /**
     * What a start with {@code --issue} reads: the issue, the instance and the credential found for
     * it, before any token is read or adapter started.
     *
     * @param reference The tracker's own text for the issue.
     * @param issues The project's issue tracker.
     * @param credential The credential that reads it; no secret has been read.
     */
    record Plan(String reference, IssuesInstance issues, Credential credential) {

        /**
         * Says what a dry run would read, naming no secret.
         *
         * @return One line.
         */
        String said() {
            return "issue "
                    + reference
                    + " from "
                    + issues.adapter()
                    + "@"
                    + issues.address()
                    + " with the credential '"
                    + credential.id()
                    + "', given as /run/porelo/given/"
                    + FILE;
        }
    }

    /**
     * Checks what {@code --issue} names and finds the credential that reads it, without reading a
     * secret or starting the adapter: what a dry run says, and the first step of a start.
     *
     * @param project The project the task is started in.
     * @param reference The tracker's own text for the issue, as {@code --issue} gave it.
     * @return The plan.
     * @throws Refused Naming why, before anything is made.
     */
    Plan plan(final Project project, final String reference) throws Refused {
        final IssuesInstance issues = checked(project, reference);
        return new Plan(reference, issues, credential(issues));
    }

    /**
     * Checks the reference by the issues contract's own rule, the tracker and its host, before
     * anything else is done.
     */
    private static IssuesInstance checked(final Project project, final String reference)
            throws Refused {
        try {
            IssuesProtocol.reference(reference);
        } catch (IllegalArgumentException ex) {
            throw new Refused(
                    StartRefusal.WRONG_USE,
                    "--issue takes the tracker's own reference for one issue: " + ex.getMessage());
        }
        final IssuesInstance issues = project.issues();
        if (issues == null) {
            throw new Refused(
                    StartRefusal.ISSUE_UNREADABLE,
                    "project "
                            + project.name()
                            + " names no issue tracker under 'issues', so --issue has nothing to"
                            + " read the issue from");
        }
        if (host(issues) == null) {
            throw new Refused(
                    StartRefusal.ISSUE_UNREADABLE,
                    "'issues.address' names no host: '"
                            + issues.address()
                            + "', so the issue's text has no peer to be screened as");
        }
        return issues;
    }

    /**
     * Reads the issue and makes the text the task is given.
     *
     * @param project The project the task is started in.
     * @param reference The tracker's own text for the issue, as {@code --issue} gave it.
     * @return The text of {@value #FILE}.
     * @throws Refused Naming why, before anything is made.
     */
    String text(final Project project, final String reference) throws Refused {
        final IssuesInstance issues = checked(project, reference);
        final String at = issues.adapter() + "@" + issues.address();
        final Path directory = directory();
        @Nullable String lent = null;
        try (Tracker tracker =
                opening.open(context, issues.adapter(), directory.resolve("issues.sock"))) {
            // The adapter first: one that is not there, serves no issues or does not read is
            // refused as such, before a credential is looked for.
            if (!tracker.reads()) {
                throw new Refused(
                        StartRefusal.ISSUE_UNREADABLE,
                        "the adapter "
                                + issues.adapter()
                                + " does not read an issue: its describe names no issues service"
                                + " with the function read");
            }
            final String token = token(credential(issues), at);
            lent = token;
            final TrackerIssue issue;
            try {
                issue = tracker.issue(new ForgeAccess(issues.address(), token), reference);
            } catch (ForgeIssuesRefused ex) {
                throw new Refused(
                        StartRefusal.ISSUE_UNREADABLE, scrubbed(refusal(at, reference, ex), token));
            } catch (FunctionNotSupported ex) {
                throw new Refused(
                        StartRefusal.ISSUE_UNREADABLE,
                        "the adapter "
                                + issues.adapter()
                                + " answered that it does not read an issue ("
                                + scrubbed(String.valueOf(ex.getMessage()), token)
                                + ")");
            }
            final String text = scrubbed(render(issue), token);
            // Before the filter, by the given files' own strict rule: a text too large or not
            // UTF-8 never reaches the filter's mailbox.
            final String bound = TaskGiven.refusal(Map.of(FILE, text));
            if (bound != null) {
                throw new Refused(
                        StartRefusal.ISSUE_UNREADABLE,
                        "issue " + reference + " cannot be given: " + bound);
            }
            screen(project, issues, reference, text, token);
            return text;
        } catch (BuildReaderException ex) {
            final String said = String.valueOf(ex.getMessage());
            throw new Refused(
                    StartRefusal.ISSUE_UNREADABLE,
                    "the issue tracker at "
                            + at
                            + " cannot be read: "
                            + (lent == null ? said : scrubbed(said, lent)));
        } finally {
            removed(directory);
        }
    }

    /** Says why the tracker gave no issue, by its reason. */
    private static String refusal(
            final String at, final String reference, final ForgeIssuesRefused ex) {
        final String why =
                switch (ex.reason()) {
                    case NO_SUCH_ISSUE -> "does not know issue " + reference;
                    case UNREACHABLE -> "cannot be reached to read issue " + reference;
                    case RATE_LIMITED ->
                            "limits how often it is asked; try issue "
                                    + reference
                                    + " again in "
                                    + Math.max(0, ex.retryAfterSeconds())
                                    + " seconds";
                    case CREDENTIAL_REFUSED ->
                            "refused the credential's token (expired, revoked, wrong, or without"
                                    + " the scope it needs) for issue "
                                    + reference;
                    case NO_ACCOUNT -> "shows no account for the token, reading issue " + reference;
                    default -> "refused to read issue " + reference;
                };
        final StringBuilder said =
                new StringBuilder("the tracker at ")
                        .append(at)
                        .append(' ')
                        .append(why)
                        .append(" (")
                        .append(ex.reason().wire());
        if (ex.field() != null) {
            said.append(", field ").append(ex.field());
        }
        if (ex.reference() != null) {
            said.append(", reference ").append(ex.reference());
        }
        return said.append(')').toString();
    }

    /**
     * Finds the credential by the need, without reading its secret. Only a token can be lent, so
     * only a credential of kind token is a candidate; one of another kind is named when it is the
     * only one there.
     */
    private Credential credential(final IssuesInstance issues) throws Refused {
        final String at = issues.adapter() + "@" + issues.address();
        final NeedCredentials needs = this.needs.get();
        final CredentialNeed need = need(issues, TOKEN_KIND);
        try {
            return issues.credential() == null
                    ? needs.answerKinds(need, TOKENS)
                    : needs.named(issues.credential(), need, TOKENS);
        } catch (CredentialRefusal ex) {
            final String other = otherKind(needs, issues);
            if (other != null) {
                throw new Refused(
                        StartRefusal.CREDENTIAL_REFUSED,
                        other
                                + " that reads the issues at "
                                + at
                                + ", and the issues contract lends a token alone; store the"
                                + " tracker's API token as a credential of kind token");
            }
            throw new Refused(
                    StartRefusal.CREDENTIAL_REFUSED,
                    "no credential reads the issues at "
                            + at
                            + ": "
                            + ex.getMessage()
                            + "; one is stored with 'porelo credentials add' for the service "
                            + SERVICE);
        }
    }

    private static CredentialNeed need(final IssuesInstance issues, final @Nullable String kind) {
        return new CredentialNeed(
                new Credential.Instance(issues.adapter(), issues.address(), null),
                SERVICE,
                FUNCTION,
                NeedCredentials.PERSON,
                null,
                kind);
    }

    /** Names a credential of another kind that would answer, or {@code null}. */
    private static @Nullable String otherKind(
            final NeedCredentials needs, final IssuesInstance issues) {
        for (final String kind : java.util.List.of("basic", "bearer", "header")) {
            try {
                final CredentialNeed need = need(issues, kind);
                final Credential found =
                        issues.credential() == null
                                ? needs.answerKinds(need, java.util.Set.of(kind))
                                : needs.named(issues.credential(), need, java.util.Set.of(kind));
                return "the credential '" + found.id() + "' is of kind " + found.kind();
            } catch (CredentialRefusal | IllegalArgumentException ex) {
                // Not of this kind either.
            }
        }
        return null;
    }

    /** Reads the credential's token, refusing by name when it cannot be read. */
    private String token(final Credential found, final String at) throws Refused {
        final @Nullable String token;
        try {
            token = needs.get().value(found, null);
        } catch (CredentialRefusal ex) {
            throw new Refused(
                    StartRefusal.CREDENTIAL_REFUSED,
                    "the credential '"
                            + found.id()
                            + "' reads the issues at "
                            + at
                            + ", but its token cannot be read: "
                            + ex.getMessage());
        }
        if (token == null || token.isBlank()) {
            throw new Refused(
                    StartRefusal.CREDENTIAL_REFUSED,
                    "the credential '"
                            + found.id()
                            + "' reads the issues at "
                            + at
                            + ", but its token cannot be read here (is the vault open?)");
        }
        return token;
    }

    private static @Nullable String host(final IssuesInstance issues) {
        try {
            final String host = URI.create(issues.address()).getHost();
            return host == null || host.isBlank() ? null : host;
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    /**
     * Passes the text through the screening a review comment passes, failing closed. Every word
     * said comes from the caller's reference or is scrubbed of the token, never the adapter's own.
     */
    private void screen(
            final Project project,
            final IssuesInstance issues,
            final String reference,
            final String text,
            final String token)
            throws Refused {
        final ServiceInstance reviews = project.reviews();
        if (reviews != null && reviews.comments() == ServiceInstance.Comments.TRUSTED) {
            return;
        }
        final Optional<String> rule;
        try {
            rule = filter.refuse(java.util.Objects.requireNonNull(host(issues)), text);
        } catch (IOException | RuntimeException ex) {
            throw new Refused(
                    StartRefusal.ISSUE_WITHHELD,
                    scrubbed(
                            "issue "
                                    + reference
                                    + " could not be checked by the message filter, so it is not"
                                    + " given: "
                                    + ex.getMessage(),
                            token));
        }
        if (rule.isPresent()) {
            throw new Refused(
                    StartRefusal.ISSUE_WITHHELD,
                    scrubbed(
                            "the message filter withheld issue "
                                    + reference
                                    + " by its rule "
                                    + (rule.get().isBlank()
                                            ? InboundFilter.UNNAMED_RULE
                                            : rule.get()),
                            token));
        }
    }

    /** Writes the issue as the task reads it. */
    static String render(final TrackerIssue issue) {
        final StringBuilder text = new StringBuilder();
        text.append("# ").append(issue.title()).append("\n\n");
        text.append("- Reference: ").append(issue.reference()).append('\n');
        text.append("- Address: ").append(issue.url()).append('\n');
        text.append("- State: ").append(issue.state()).append('\n');
        if (issue.type() != null) {
            text.append("- Type: ").append(issue.type()).append('\n');
        }
        if (!issue.labels().isEmpty()) {
            text.append("- Labels: ").append(String.join(", ", issue.labels())).append('\n');
        }
        text.append('\n').append(issue.body());
        if (!issue.body().endsWith("\n")) {
            text.append('\n');
        }
        return text.toString();
    }

    /** The token never reaches the task or a line, even where the tracker echoed it. */
    private static String scrubbed(final String text, final String token) {
        return text.replace(token, "[token]");
    }

    private Path directory() throws Refused {
        try {
            final Path root = context.paths().tasks().buildQueries();
            org.fuin.porelo.wire.Directories.create(
                    root,
                    PosixFilePermissions.asFileAttribute(
                            PosixFilePermissions.fromString("rwx------")));
            return Files.createTempDirectory(
                    root,
                    "issue-",
                    PosixFilePermissions.asFileAttribute(
                            PosixFilePermissions.fromString("rwx------")));
        } catch (IOException ex) {
            throw new Refused(
                    StartRefusal.ISSUE_UNREADABLE,
                    "no place for the issue tracker's socket: " + ex.getMessage());
        }
    }

    /** Removes the adapter's run directory whole, whatever the adapter left in it. */
    private static void removed(final Path directory) {
        try (java.util.stream.Stream<Path> all = Files.walk(directory)) {
            for (final Path each : all.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(each);
            }
        } catch (IOException | java.io.UncheckedIOException ex) {
            // A leftover run directory is owner-only and holds nothing secret.
        }
    }
}
