package org.fuin.porelo.app.gate;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.function.Function;
import java.util.function.Supplier;
import org.fuin.porelo.app.account.AgentPublicKeys;
import org.fuin.porelo.app.account.OwnGit;
import org.fuin.porelo.app.account.RepositoryAddress;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.AnswerSize;
import org.fuin.porelo.app.model.CredentialCheck;
import org.fuin.porelo.app.model.CredentialDeclarations;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.UpstreamProbe;
import org.fuin.porelo.core.credential.CredentialException;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.gate.GateException;
import org.fuin.porelo.gate.GitCredentials;
import org.fuin.porelo.gate.IncomingMerge;
import org.fuin.porelo.gate.MergeRefused;
import org.fuin.porelo.gate.RemoteBranches;
import org.fuin.porelo.gate.SourceInputs;
import org.jspecify.annotations.Nullable;

/**
 * Merges, on the person's own computer, a change that waits on another machine: shown first, then
 * signed with their key through their agent and pushed with the credential held here.
 *
 * <p>A merge shown is kept in this process with a folder of its own, for one use and for {@link
 * #KEPT}. Its folder goes with it, and those of an earlier process go at {@link #clear}.
 */
public final class SignedMerging {

    /** How long a merge that was shown can be made. */
    static final Duration KEPT = Duration.ofMinutes(30);

    private static final String SOCKET = "SSH_AUTH_SOCK";

    /**
     * A change to be merged.
     *
     * @param project The project's name.
     * @param name The change's name.
     * @param commit The full commit the person reviewed.
     * @param bundle The bundle that holds it.
     * @param address The repository's https address.
     * @param branch The branch, or {@code null} for the repository's default.
     */
    public record Asked(
            String project,
            String name,
            String commit,
            byte[] bundle,
            String address,
            @Nullable String branch) {

        /** Never the bundle. */
        @Override
        public String toString() {
            return "Asked[" + project + ": " + name + " at " + commit + "]";
        }
    }

    /**
     * A key the person's agent serves.
     *
     * @param line The public key, type and base64.
     * @param fingerprint Its fingerprint.
     * @param comment What the agent calls it.
     * @param configured Whether the person's git signs with it.
     */
    public record Key(String line, String fingerprint, String comment, boolean configured) {

        /**
         * @return Its type.
         */
        public String type() {
            return line.substring(0, line.indexOf(' '));
        }
    }

    /**
     * A merge to be shown.
     *
     * @param id Names it in {@link #make}.
     * @param address The repository's address.
     * @param shown What the person signs.
     * @param keys The keys it can be signed with, at least one.
     */
    public record Prepared(String id, String address, IncomingMerge.Shown shown, List<Key> keys) {

        /** Kept a copy. */
        public Prepared {
            keys = List.copyOf(keys);
        }
    }

    /**
     * A merge on its branch.
     *
     * @param commit The merge's full commit.
     * @param branch The branch.
     */
    public record Made(String commit, String branch) {}

    /**
     * Who a commit names.
     *
     * @param name The name.
     * @param email The address.
     */
    public record Person(String name, String email) {}

    /**
     * What this rests on.
     *
     * @param lending Lends the person's credential for an address.
     * @param credential Says whether there is one, without a network call.
     * @param organizations The address the organization names for a project, or {@code null}.
     * @param card The person of this account's card, or {@code null} without one.
     * @param judge Judges the signature before the push.
     * @param clock Tells the time.
     */
    record Parts(
            GitCredentials lending,
            Function<String, CredentialDeclarations.Check> credential,
            Function<String, @Nullable String> organizations,
            Supplier<@Nullable Person> card,
            IncomingMerge.Judge judge,
            Clock clock) {}

    private record Preparation(
            Prepared prepared, IncomingMerge merge, Person author, Path folder, Instant ends) {}

    private final PoreloContext context;

    private final Parts parts;

    private final Map<String, Preparation> preparations = new ConcurrentHashMap<>();

    /** So many preparations and merges may ask a repository for its branches at once. */
    private final Semaphore places = new Semaphore(4);

    SignedMerging(final PoreloContext context, final Parts parts) {
        this.context = context;
        this.parts = parts;
    }

    /**
     * Returns what merges on a machine.
     *
     * @param context The machine.
     * @param organizations The address the organization names for a project, or {@code null} when
     *     it names none; it refuses when the organization cannot be read.
     * @param card The person of this account's card, or {@code null} without one.
     * @param judge Judges a merge's signature against one key.
     * @return It.
     */
    public static SignedMerging of(
            final PoreloContext context,
            final Function<String, @Nullable String> organizations,
            final Supplier<@Nullable Person> card,
            final IncomingMerge.Judge judge) {
        return new SignedMerging(
                context,
                new Parts(
                        GateSupport.lending(context, "signed-merge"),
                        address -> CredentialCheck.git(context, address),
                        organizations,
                        card,
                        judge,
                        Clock.systemUTC()));
    }

    /**
     * Prepares a merge: nothing is signed or pushed.
     *
     * @param asked The change.
     * @return The merge, to be shown.
     * @throws MergeRefused Why it is not prepared.
     */
    public Prepared prepare(final Asked asked) {
        expire();
        judged(asked);
        final String expected = parts.organizations().apply(asked.project());
        if (expected != null && !RepositoryAddress.sameUpstream(asked.address(), expected)) {
            throw new MergeRefused.NotTheProjects(asked.address(), expected);
        }
        final OwnGit git = GateSupport.ownGit(context);
        final Person author = author(git);
        final List<Key> keys = keys(git.signingKey());
        final CredentialDeclarations.Check credential = parts.credential().apply(asked.address());
        if (credential.outcome() != CredentialDeclarations.Outcome.READY
                && credential.outcome() != CredentialDeclarations.Outcome.NOT_NEEDED) {
            throw new MergeRefused.NoCredential(credential.outcome().name(), credential.detail());
        }
        final Path folder = folder();
        boolean kept = false;
        try {
            final IncomingMerge merge =
                    IncomingMerge.prepare(
                            context.runner(),
                            context.limits(),
                            folder,
                            new Upstream(asked.address()),
                            new IncomingMerge.Asked(
                                    asked.name(), asked.commit(), asked.bundle(), asked.branch()),
                            AnswerSize.MOST);
            final Prepared prepared =
                    new Prepared(
                            UUID.randomUUID().toString(), asked.address(), merge.shown(), keys);
            preparations.put(
                    prepared.id(),
                    new Preparation(
                            prepared, merge, author, folder, parts.clock().instant().plus(KEPT)));
            kept = true;
            return prepared;
        } finally {
            if (!kept) {
                delete(folder);
            }
        }
    }

    /**
     * Makes a merge that was shown, signs it and pushes it. A call that names what was shown uses
     * the preparation up, whatever becomes of it.
     *
     * @param id The preparation.
     * @param commit The change's commit shown.
     * @param branchCommit The branch's commit shown.
     * @param fingerprint The key to sign with, one of those shown.
     * @return The merge and its branch.
     * @throws MergeRefused Why it is not on the branch, or why that cannot be told.
     */
    public Made make(
            final String id,
            final String commit,
            final String branchCommit,
            final String fingerprint) {
        expire();
        final Preparation preparation = preparations.get(id);
        if (preparation == null) {
            throw new MergeRefused.Gone();
        }
        final IncomingMerge.Shown shown = preparation.prepared().shown();
        if (!shown.commit().equals(commit)) {
            throw new MergeRefused.NotTaken("commit", "it is not the commit that was shown");
        }
        if (!shown.branchCommit().equals(branchCommit)) {
            throw new MergeRefused.NotTaken(
                    "branchCommit", "it is not the branch's commit that was shown");
        }
        final Key key =
                preparation.prepared().keys().stream()
                        .filter(each -> each.fingerprint().equals(fingerprint))
                        .findFirst()
                        .orElseThrow(
                                () ->
                                        new MergeRefused.NotTaken(
                                                "fingerprint", "no key of it was offered"));
        if (!preparations.remove(id, preparation)) {
            throw new MergeRefused.Gone();
        }
        try {
            final String socket = context.environment().apply(SOCKET);
            if (socket == null || socket.isBlank()) {
                throw noAgent();
            }
            final String merge =
                    preparation
                            .merge()
                            .make(
                                    new IncomingMerge.Signer(
                                            preparation.author().name(),
                                            preparation.author().email(),
                                            key.line(),
                                            socket),
                                    parts.judge());
            return new Made(merge, shown.branch());
        } finally {
            delete(preparation.folder());
        }
    }

    /**
     * Lets go of a preparation that is not shown.
     *
     * @param id The preparation.
     */
    public void discard(final String id) {
        final Preparation preparation = preparations.remove(id);
        if (preparation != null) {
            delete(preparation.folder());
        }
    }

    /** Lets go of every preparation whose time is over, with its folder. */
    public void expire() {
        final Instant now = parts.clock().instant();
        preparations.forEach(
                (id, each) -> {
                    if (!now.isBefore(each.ends()) && preparations.remove(id, each)) {
                        delete(each.folder());
                    }
                });
    }

    /**
     * Removes what an earlier process left: called once, before anything is prepared.
     *
     * @param context The machine.
     */
    public static void clear(final PoreloContext context) {
        delete(context.paths().gate().signedMerges());
    }

    private static void judged(final Asked asked) {
        if (!asked.project().matches(Project.NAME_PATTERN)) {
            throw new MergeRefused.NotTaken("project", "it is no project's name");
        }
        // It goes into the merge's message, and with it into the project's history.
        if (asked.name().isBlank()
                || asked.name().length() > 255
                || asked.name()
                        .codePoints()
                        .anyMatch(
                                each ->
                                        Character.isISOControl(each)
                                                || Character.getType(each) == Character.FORMAT
                                                || Character.getType(each)
                                                        == Character.LINE_SEPARATOR
                                                || Character.getType(each)
                                                        == Character.PARAGRAPH_SEPARATOR)) {
            throw new MergeRefused.NotTaken("name", "it is no name of waiting work");
        }
        taken("commit", () -> SourceInputs.commit(asked.commit()));
        final String branch = asked.branch();
        if (branch != null) {
            taken("branch", () -> SourceInputs.branch(branch));
        }
        final URI address;
        try {
            address = new URI(asked.address());
        } catch (final URISyntaxException ex) {
            // Never with its cause: that names the address, which may hold a credential.
            throw notAnAddress();
        }
        if (!asked.address().startsWith("https://")
                || address.getHost() == null
                || address.getRawUserInfo() != null
                || address.getRawQuery() != null
                || address.getRawFragment() != null) {
            throw notAnAddress();
        }
        taken("address", () -> SourceInputs.address(asked.address(), false));
    }

    private static MergeRefused.NotTaken notAnAddress() {
        return new MergeRefused.NotTaken(
                "address", "it is no https address without a user, a query and a fragment");
    }

    private static void taken(final String parameter, final Supplier<String> value) {
        try {
            value.get();
        } catch (final SourceInputs.NotAllowed ex) {
            throw new MergeRefused.NotTaken(parameter, String.valueOf(ex.getMessage()));
        }
    }

    private Person author(final OwnGit git) {
        if (!git.name().isBlank() && !git.email().isBlank()) {
            return new Person(git.name(), git.email());
        }
        final Person card = parts.card().get();
        if (card == null || card.name().isBlank() || card.email().isBlank()) {
            throw new MergeRefused.NoAuthor();
        }
        return card;
    }

    private List<Key> keys(final @Nullable String signingKey) {
        final String socket = context.environment().apply(SOCKET);
        if (socket == null || socket.isBlank()) {
            throw noAgent();
        }
        final List<String> served;
        try {
            served = AgentPublicKeys.all(context.runner(), context.environment());
        } catch (final CredentialException | CommandException ex) {
            throw noAgent();
        }
        final String configured = signingKey == null ? "" : AgentPublicKeys.fingerprint(signingKey);
        final List<Key> keys = new ArrayList<>();
        for (final String each : served) {
            final String[] fields = each.split("\\s+", 3);
            // A certificate stands beside its key, which signs without it.
            if (fields[0].contains("-cert-")) {
                continue;
            }
            final String fingerprint = AgentPublicKeys.fingerprint(each);
            keys.add(
                    new Key(
                            fields[0] + " " + fields[1],
                            fingerprint,
                            fields.length > 2 ? fields[2] : "",
                            fingerprint.equals(configured)));
        }
        if (keys.isEmpty()) {
            throw new MergeRefused.NoKey(
                    "the SSH agent serves no key: load the one you sign with, ssh-add <key>, and"
                            + " type its passphrase there");
        }
        return keys;
    }

    private static MergeRefused.NoKey noAgent() {
        return new MergeRefused.NoKey(
                "no SSH agent of yours answers where SSH_AUTH_SOCK names one, for your systemd"
                        + " user services or for Porelo's daemon. An agent started in a shell is"
                        + " made known in that shell with: systemctl --user import-environment"
                        + " SSH_AUTH_SOCK");
    }

    private Path folder() {
        final var owner =
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"));
        try {
            return Files.createTempDirectory(
                    Files.createDirectories(context.paths().gate().signedMerges(), owner),
                    "merge-",
                    owner);
        } catch (final IOException ex) {
            throw new GateException("a folder to merge in cannot be made", ex);
        }
    }

    private static void delete(final Path folder) {
        if (!Files.exists(folder)) {
            return;
        }
        try {
            Files.walkFileTree(
                    folder,
                    new SimpleFileVisitor<>() {
                        @Override
                        public FileVisitResult visitFile(
                                final Path file, final BasicFileAttributes attributes)
                                throws IOException {
                            Files.delete(file);
                            return FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult postVisitDirectory(
                                final Path directory, final @Nullable IOException failed)
                                throws IOException {
                            if (failed != null) {
                                throw failed;
                            }
                            Files.delete(directory);
                            return FileVisitResult.CONTINUE;
                        }
                    });
        } catch (final IOException ex) {
            // It lies in a folder only this account enters, and goes at the next start.
            System.getLogger(SignedMerging.class.getName())
                    .log(System.Logger.Level.WARNING, "a merge's folder could not be removed", ex);
        }
    }

    /** The repository, reached with the person's credential. */
    private final class Upstream implements IncomingMerge.Target {

        private final String address;

        private Upstream(final String address) {
            this.address = address;
        }

        @Override
        public String address() {
            return address;
        }

        @Override
        public GitCredentials lending() {
            return new GitCredentials() {
                @Override
                public Lease forUrl(final String url) {
                    return lent(() -> parts.lending().forUrl(url));
                }

                @Override
                public Lease forPush(final String url) {
                    return lent(() -> parts.lending().forPush(url));
                }
            };
        }

        private GitCredentials.Lease lent(final Supplier<GitCredentials.Lease> lease) {
            try {
                return lease.get();
            } catch (final CredentialException ex) {
                final CredentialDeclarations.Check now = parts.credential().apply(address);
                throw new MergeRefused.NoCredential(
                        now.outcome() == CredentialDeclarations.Outcome.READY
                                ? CredentialDeclarations.Outcome.MISSING_VALUE.name()
                                : now.outcome().name(),
                        "the credential for " + address + " could not be taken out: check it");
            }
        }

        @Override
        public Map<String, String> bounded(final Map<String, String> lent) {
            return GateSupport.bounded(context, lent);
        }

        @Override
        public RemoteBranches.Answer branches() {
            try {
                return UpstreamProbe.branches(context, parts.lending(), address, places);
            } catch (final UpstreamProbe.Unread ex) {
                throw unreadable(ex.answer());
            }
        }

        @Override
        public MergeRefused.Unreadable unread(final String said) {
            return unreadable(UpstreamProbe.answer(context, address, said));
        }

        private static MergeRefused.Unreadable unreadable(final UpstreamProbe.Answer answer) {
            return new MergeRefused.Unreadable(
                    answer.cause().name(), answer.detail(), answer.fix());
        }
    }
}
