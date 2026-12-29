package org.fuin.porelo.organization.gittree;

import java.io.IOException;
import java.nio.charset.MalformedInputException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.process.CalledOff;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.ReadTimings;
import org.fuin.porelo.organization.ForgeAddress;
import org.fuin.porelo.organization.IdentitySource;
import org.fuin.porelo.organization.Organization;
import org.fuin.porelo.organization.OrganizationException;
import org.fuin.porelo.organization.OrganizationQuestions;
import org.fuin.porelo.organization.OrganizationUnreachable;
import org.fuin.porelo.organization.access.FetchAccess;
import org.fuin.porelo.organization.access.KeptStore;
import org.fuin.porelo.vault.CardException;
import org.fuin.porelo.wire.OwnerOnlyPaths;
import org.jspecify.annotations.Nullable;

/**
 * An organization of the new structure, read from the repository its settings name. With a state
 * directory it keeps a trust record, so that a later read goes on from what an earlier one
 * accepted, and refuses a tip that does not continue it: an older state served again, or a fork.
 */
public final class GitTreeStore implements KeptStore {

    private static final String RECORD = "trust-record.json";

    Clock clock = Clock.systemDefaultZone();

    private final CommandRunner runner;

    private final String repository;

    private final String organisation;

    private final FetchAccess access;

    private final @Nullable Path state;

    private final OrganizationQuestions.Description description;

    GitTreeStore(
            final CommandRunner runner,
            final String repository,
            final String organisation,
            final String forge,
            final FetchAccess access,
            final @Nullable Path state) {
        this.runner = runner;
        this.repository = repository;
        this.organisation = organisation;
        this.access = access;
        this.state = state;
        this.description =
                new OrganizationQuestions.Description(
                        organisation, "the " + forge + " organization " + organisation, forge);
    }

    private static GitTreeStore opened(
            final CommandRunner runner,
            final String repository,
            final FetchAccess access,
            final @Nullable Path state) {
        final ForgeAddress origin = ForgeAddress.of(repository);
        return new GitTreeStore(
                runner, repository, origin.organization(), origin.forge().getHost(), access, state);
    }

    /**
     * Opens a store at an address that names no forge, such as a directory of a test organization,
     * saying itself what the address would say.
     *
     * @param runner How git runs.
     * @param repository The repository's address.
     * @param organisation The organisation it belongs to.
     * @param forge The forge's host name.
     * @param access What a fetch may use.
     * @param state The directory the record is kept in.
     * @return The store.
     */
    public static GitTreeStore at(
            final CommandRunner runner,
            final String repository,
            final String organisation,
            final String forge,
            final FetchAccess access,
            final Path state) {
        return new GitTreeStore(runner, repository, organisation, forge, access, state);
    }

    /**
     * Opens a store that keeps nothing. Nothing is read yet.
     *
     * @param runner How git runs.
     * @param repository The repository's address, the adapter's {@code repository} setting.
     * @param access What a fetch may use.
     * @return The store.
     * @throws IllegalArgumentException When the address names no forge and organisation.
     */
    public static GitTreeStore open(
            final CommandRunner runner, final String repository, final FetchAccess access) {
        return opened(runner, repository, access, null);
    }

    /**
     * Opens a store that keeps its trust record. Nothing is read yet.
     *
     * @param runner How git runs.
     * @param repository The repository's address, the adapter's {@code repository} setting.
     * @param access What a fetch may use.
     * @param state The directory the record is kept in, made owner-only when first written.
     * @return The store.
     * @throws IllegalArgumentException When the address names no forge and organisation.
     */
    public static GitTreeStore open(
            final CommandRunner runner,
            final String repository,
            final FetchAccess access,
            final Path state) {
        return opened(runner, repository, access, state);
    }

    /**
     * Fetches the repository and walks its history to the branch's tip.
     *
     * @param identities Who says whose keys are whose.
     * @return The answers, at the commit the walk reached.
     * @throws OrganizationUnreachable When it cannot be fetched.
     * @throws IOException When it cannot be read, or the record cannot be kept.
     * @throws OrganizationException When its history proves nothing.
     * @throws OrganizationQuestions.Refused When it does not continue the record, or no owner can
     *     be proven since the founder's key is no longer listed. A single change nobody allowed is
     *     not thrown: it is among the answers' refusals.
     */
    @Override
    public OrganizationQuestions read(final IdentitySource identities) throws IOException {
        return walk(identities, null);
    }

    /**
     * Reads the organization as {@link #read(IdentitySource)} does, for a person who puts it in the
     * place of another. The settings are written under the record's transaction lock, so that a
     * refresh waiting for it sees them, and only then does the other's record go.
     *
     * @param identities Who says whose keys are whose.
     * @param replaced The other's repository address, as the settings name it.
     * @param settling Writes the settings.
     * @return The answers, at the commit the walk reached.
     * @throws OrganizationUnreachable When it cannot be fetched.
     * @throws IOException When it cannot be read, or the settings or the record cannot be written.
     * @throws OrganizationException When its history proves nothing.
     */
    @Override
    public OrganizationQuestions replace(
            final IdentitySource identities, final String replaced, final Settling settling)
            throws IOException {
        final TreeReadLock.Read<OrganizationQuestions> replacing =
                () ->
                        walkLocked(
                                identities,
                                null,
                                () -> TreeRepository.fetch(repository, runner, access),
                                () -> true,
                                true,
                                new Replacing(replaced, settling),
                                false);
        return state == null ? replacing.run() : TreeReadLock.holding(state, replacing);
    }

    /** The organization a person replaces by this one, and what writes that into the settings. */
    private record Replacing(String address, Settling settling) {}

    /**
     * Refreshes display state only while its configuration is current, checked under the record's
     * transaction lock and again before keeping anything. An incomplete walk leaves the kept
     * snapshot unchanged. Decisions always use {@link #read}.
     *
     * @param identities Who says whose keys are whose.
     * @param current Whether the requesting display still belongs to this organization.
     * @return A fresh answer, or empty for an obsolete request.
     * @throws IOException When the source or the settings cannot be read.
     */
    @Override
    public Optional<OrganizationQuestions> refresh(IdentitySource identities, Current current)
            throws IOException {
        final TreeChecks checks = state == null ? null : checks();
        final OptionalLong before = checks == null ? OptionalLong.empty() : checks.before();
        final Optional<String> question =
                state == null
                        ? Optional.empty()
                        : identities.question().filter(value -> !value.isBlank());
        final TreeReadLock.Read<Optional<OrganizationQuestions>> refreshing =
                () -> {
                    if (!current.check()) return Optional.empty();
                    if (checks != null
                            && question.isPresent()
                            && question.equals(identities.question())) {
                        final Optional<String> digest =
                                checks.take(before, questionDigest(question.orElseThrow()));
                        if (digest.isPresent()) {
                            final Optional<Recorded> record = shareableRecord();
                            if (record.isPresent()
                                    && record.orElseThrow().digest().equals(digest.orElseThrow())
                                    && current.check()
                                    && question.equals(identities.question())
                                    && checks.take(before, questionDigest(question.orElseThrow()))
                                            .equals(digest)) {
                                CalledOff.check();
                                ReadTimings.result(ReadTimings.Result.KEPT);
                                return Optional.of(
                                        answers(record.orElseThrow().record(), List.of(), true));
                            }
                        }
                    }
                    final OrganizationQuestions answer =
                            walkLocked(
                                    identities,
                                    null,
                                    () -> TreeRepository.fetch(repository, runner, access),
                                    current,
                                    false,
                                    null,
                                    true);
                    try {
                        if (current.check()) return Optional.of(answer);
                        if (checks != null) checks.failed();
                        return Optional.empty();
                    } catch (IOException | RuntimeException ex) {
                        if (checks != null) {
                            try {
                                checks.failed();
                            } catch (IOException clearing) {
                                ex.addSuppressed(clearing);
                            }
                        }
                        throw ex;
                    }
                };
        return state == null ? refreshing.run() : TreeReadLock.holding(state, refreshing);
    }

    /**
     * Fetches the repository and walks its history to a revision, so that several answers rest on
     * one state. It keeps nothing.
     *
     * @param identities Who says whose keys are whose.
     * @param revision The revision, one an earlier answer named.
     * @return The answers, at that revision.
     * @throws IOException When it cannot be fetched or read.
     * @throws OrganizationException When its history proves nothing, does not continue the record,
     *     or the revision is not on its line or could not be reached.
     */
    @Override
    public OrganizationQuestions read(final IdentitySource identities, final String revision)
            throws IOException {
        return walk(identities, revision);
    }

    /**
     * Reads the organization from the checkout a person keeps of its repository, at the checkout's
     * {@code main}, fetching nothing: walked as a fetched one is, against the record last trusted,
     * which it keeps as a read does. The checkout's own settings and hooks have no say, and nothing
     * in it changes.
     *
     * @param checkout The checkout's top directory.
     * @param identities Who says whose keys are whose.
     * @return The answers, at the commit the walk reached.
     * @throws IOException When it cannot be read, or the record cannot be kept.
     * @throws OrganizationException When its history proves nothing.
     * @throws OrganizationQuestions.Refused When it is no checkout of this account, or it does not
     *     continue the record.
     */
    @Override
    public OrganizationQuestions readCheckout(final Path checkout, final IdentitySource identities)
            throws IOException {
        return walk(
                identities,
                null,
                () -> TreeRepository.borrowing(TreeRepository.checkoutDirectory(checkout), runner),
                false);
    }

    /** How the repository a walk reads is had. */
    @FunctionalInterface
    private interface Opening {
        TreeRepository open() throws IOException;
    }

    /**
     * Answers the last state kept, fetching nothing, for when the repository cannot be reached.
     * With no history at hand it cannot check the record against it, so it rests on the owner-only
     * file alone: <strong>no security check may rest on this answer.</strong>
     *
     * @return The answers, or empty when no usable record is kept.
     * @throws IOException When the record cannot be read.
     */
    @Override
    public Optional<OrganizationQuestions> last() throws IOException {
        return lastChecked().map(Checked::answers);
    }

    /**
     * Reads the checked kept value and its timestamp from the same file, without waiting for a
     * fetch.
     *
     * @return The value, or empty when the record fails its checks or is absent.
     * @throws IOException When it cannot be read.
     */
    @Override
    public Optional<Checked> lastChecked() throws IOException {
        final Optional<Checked> last =
                ReadTimings.measure(ReadTimings.Phase.READ, this::readLastChecked);
        if (last.isPresent()) ReadTimings.result(ReadTimings.Result.KEPT);
        return last;
    }

    private Optional<Checked> readLastChecked() throws IOException {
        final List<String> warnings = new ArrayList<>();
        final TreeRecord kept = kept(warnings);
        return kept == null
                ? Optional.empty()
                : Optional.of(new Checked(answers(kept, warnings, true), kept.checkedAt()));
    }

    private OrganizationQuestions walk(
            final IdentitySource identities, final @Nullable String revision) throws IOException {
        return walk(
                identities, revision, () -> TreeRepository.fetch(repository, runner, access), true);
    }

    private OrganizationQuestions walk(
            final IdentitySource identities,
            final @Nullable String revision,
            final Opening opening,
            final boolean publishes)
            throws IOException {
        return state == null
                ? walkLocked(identities, revision, opening, () -> true, true, null, publishes)
                : TreeReadLock.holding(
                        state,
                        () ->
                                walkLocked(
                                        identities,
                                        revision,
                                        opening,
                                        () -> true,
                                        true,
                                        null,
                                        publishes));
    }

    private OrganizationQuestions walkLocked(
            final IdentitySource identities,
            final @Nullable String revision,
            final Opening opening,
            final Current current,
            final boolean keepIncomplete,
            final @Nullable Replacing replacing,
            final boolean publishes)
            throws IOException {
        final TreeChecks checks = state == null ? null : checks();
        final Optional<String> question =
                checks == null
                        ? Optional.empty()
                        : identities.question().filter(value -> !value.isBlank());
        final String day = LocalDate.now(clock).toString();
        final long number = checks == null ? 0 : checks.begin();
        try {
            return logged(
                    () -> {
                        final Walked walked =
                                checked(
                                        identities,
                                        revision,
                                        opening,
                                        current,
                                        keepIncomplete,
                                        replacing);
                        final OrganizationQuestions answer = walked.answer();
                        if (checks != null
                                && publishes
                                && revision == null
                                && replacing == null
                                && walked.kept()
                                && answer.whole()
                                && answer.waiting().isEmpty()
                                && answer.getWarnings().isEmpty()
                                && everybodyAnsweredFor(answer)
                                && question.isPresent()
                                && question.equals(identities.question())
                                && current.check()) {
                            final Optional<Recorded> record = shareableRecord();
                            if (record.isPresent()
                                    && answer.equals(
                                            answers(
                                                    record.orElseThrow().record(),
                                                    List.of(),
                                                    true))) {
                                CalledOff.check();
                                checks.done(
                                        number,
                                        questionDigest(question.orElseThrow()),
                                        record.orElseThrow().digest(),
                                        day);
                            }
                        }
                        return answer;
                    });
        } catch (IOException | RuntimeException ex) {
            if (checks != null) {
                try {
                    checks.failed();
                } catch (IOException clearing) {
                    ex.addSuppressed(clearing);
                }
            }
            throw ex;
        }
    }

    /** Where the forge kept silent about a card, it may say to the next reader what it knows. */
    private static boolean everybodyAnsweredFor(final OrganizationQuestions answer) {
        return answer.getPersons().stream()
                .noneMatch(person -> Organization.FIRST_SEEN.equals(person.state()));
    }

    private static OrganizationQuestions logged(
            final ReadTimings.Work<OrganizationQuestions, IOException> check) throws IOException {
        try {
            final OrganizationQuestions answer =
                    ReadTimings.measure(ReadTimings.Phase.CHECK, check);
            result(answer);
            return answer;
        } catch (OrganizationQuestions.Refused ex) {
            ReadTimings.result(ReadTimings.Result.REFUSED);
            throw ex;
        } catch (OrganizationUnreachable ex) {
            ReadTimings.result(ReadTimings.Result.UNREACHABLE);
            throw ex;
        }
    }

    private static void result(OrganizationQuestions answer) {
        ReadTimings.result(
                answer.whole() && answer.waiting().isEmpty()
                        ? ReadTimings.Result.CHECKED
                        : ReadTimings.Result.INCOMPLETE);
        if (!answer.getRefusals().isEmpty()) ReadTimings.result(ReadTimings.Result.REFUSED);
    }

    private record Walked(OrganizationQuestions answer, boolean kept) {}

    private Walked checked(
            final IdentitySource identities,
            final @Nullable String revision,
            final Opening opening,
            final Current current,
            final boolean keepIncomplete,
            final @Nullable Replacing replacing)
            throws IOException {
        final List<String> warnings = new ArrayList<>();
        final boolean gives = replacing != null && holds(replacing.address());
        final TreeRecord kept = gives ? null : kept(warnings);
        try (TreeRepository clone = opening.open()) {
            final List<String> line = clone.line(null).stream().map(Map.Entry::getKey).toList();
            final String commit = kept == null ? null : kept.commit();
            if (commit != null && !line.contains(commit)) {
                throw new OrganizationQuestions.Refused(
                        OrganizationQuestions.Refused.REFUSED_STATE,
                        "the organization's tip does not continue the commit last trusted: an older"
                                + " state served again, or a fork, at "
                                + commit,
                        commit);
            }
            final TreeWalk walk = new TreeWalk(clone, identities, organisation);
            walk.readChains();
            final TreeRecord start = start(walk, kept, line, revision, warnings);
            final TreeRecord walked = walk.read(revision, start);
            final boolean whole = revision != null || line.getLast().equals(walked.commit());
            if (replacing != null) {
                replacing.settling().settle(answers(walked, warnings, whole));
                if (gives && state != null) {
                    Files.deleteIfExists(state.resolve(RECORD));
                }
            }
            boolean written = false;
            if ((whole || keepIncomplete)
                    && revision == null
                    && keeps(line, commit, walked.commit())
                    && (whole || !java.util.Objects.equals(commit, walked.commit()))
                    && current.check()) {
                keep(walked, whole);
                written = true;
            }
            return new Walked(answers(walked, warnings, whole), written);
        } catch (CommandException ex) {
            // A git that hangs or fails says nothing of the state.
            throw GitFailures.ofRun(ex);
        } catch (CardException ex) {
            throw new OrganizationException(ex.getMessage(), ex);
        }
    }

    /**
     * Fetches the repository and answers it for one host, against its pin and the last state taken.
     *
     * @param identities Who says whose keys are whose: the forge's public list, here.
     * @param host The host's name.
     * @param pin The fingerprints of the keys it holds for its admins.
     * @param since The revision taken last, or "" before the first.
     * @return The answers, at the commit the walk reached.
     * @throws OrganizationUnreachable When it cannot be fetched.
     * @throws IOException When it cannot be read, or the record cannot be kept.
     * @throws OrganizationQuestions.Refused When it refuses: an older state, a commit not signed
     *     for the pin, or a walk that cannot reach what was taken.
     */
    OrganizationQuestions fetchFor(
            final IdentitySource identities,
            final String host,
            final Set<String> pin,
            final String since)
            throws IOException {
        return state == null
                ? fetchForLocked(identities, host, pin, since)
                : TreeReadLock.holding(state, () -> fetchForLocked(identities, host, pin, since));
    }

    private OrganizationQuestions fetchForLocked(
            final IdentitySource identities,
            final String host,
            final Set<String> pin,
            final String since)
            throws IOException {
        if (state != null) checks().begin();
        return logged(() -> checkedFor(identities, host, pin, since));
    }

    private OrganizationQuestions checkedFor(
            final IdentitySource identities,
            final String host,
            final Set<String> pin,
            final String since)
            throws IOException {
        final List<String> warnings = new ArrayList<>();
        final TreeRecord kept = kept(warnings);
        try (TreeRepository clone = TreeRepository.fetch(repository, runner, access)) {
            final List<String> line = clone.line(null).stream().map(Map.Entry::getKey).toList();
            if (!since.isEmpty() && !line.contains(since)) {
                throw new OrganizationQuestions.Refused(
                        OrganizationQuestions.Refused.REFUSED_STATE,
                        "the organization's tip does not continue the commit last taken: an older"
                                + " state served again, or a fork, at "
                                + since,
                        since);
            }
            if (kept != null && kept.commit() != null && !line.contains(kept.commit())) {
                throw new OrganizationQuestions.Refused(
                        OrganizationQuestions.Refused.REFUSED_STATE,
                        "the organization's tip does not continue the commit this host read last:"
                                + " an older state served again, or a fork, at "
                                + kept.commit(),
                        kept.commit());
            }
            final TreeWalk walk = new TreeWalk(clone, identities, organisation);
            walk.readChains();
            // Only from the commit taken: a later record may hold commits no pin has judged yet.
            final TreeRecord start =
                    kept != null
                                    && since.equals(kept.commit())
                                    && !walk.unsettled(kept)
                                    && !walk.missedTheList(kept)
                            ? kept
                            : null;
            final TreePin watch =
                    new TreePin(
                            host, pin, since, start == null ? null : start.model(), description);
            walk.underPin(watch);
            final TreeRecord walked = walk.read(null, start);
            watch.finish();
            if (state != null && walked.commit() != null) {
                keep(walked, line.getLast().equals(walked.commit()));
            }
            return answers(walked, warnings);
        } catch (CommandException ex) {
            // A git that hangs or fails says nothing of the state.
            throw GitFailures.ofRun(ex);
        } catch (CardException ex) {
            throw new OrganizationException(ex.getMessage(), ex);
        }
    }

    private OrganizationQuestions answers(final TreeRecord walked, final List<String> warnings) {
        return answers(walked, warnings, true);
    }

    /** The answers; a walk that waits says so in its warnings too, a kept one as well. */
    private OrganizationQuestions answers(
            final TreeRecord walked, final List<String> warnings, final boolean whole) {
        final OrganizationQuestions.Waiting waiting = walked.waiting();
        final List<String> said = new ArrayList<>(warnings);
        if (waiting != null) {
            said.add(waiting.said());
        }
        return new GitTreeOrganization(
                walked.commit(),
                walked.model(),
                walked.refusals(),
                said,
                description,
                whole,
                waiting);
    }

    /** The record to go on from: none for a revision before it, or when a card it held changed. */
    private static @Nullable TreeRecord start(
            final TreeWalk walk,
            final @Nullable TreeRecord kept,
            final List<String> line,
            final @Nullable String revision,
            final List<String> warnings)
            throws IOException {
        if (kept == null) {
            return null;
        }
        if (revision != null
                && line.indexOf(revision) >= 0
                && line.indexOf(revision) < line.indexOf(kept.commit())) {
            return null;
        }
        if (walk.missedTheList(kept)) {
            warnings.add(
                    "this machine's record is from before the organization's list of admins;"
                            + " the organization was read afresh from its first commit");
            return null;
        }
        if (walk.unsettled(kept)) {
            warnings.add(
                    "the identity source now says otherwise of a card it could not settle;"
                            + " the organization was read afresh from its first commit");
            return null;
        }
        return kept;
    }

    /** A record never goes back: a fresh walk the source stopped early leaves the later one. */
    private boolean keeps(
            final List<String> line, final @Nullable String kept, final @Nullable String reached) {
        return state != null
                && reached != null
                && (kept == null || line.indexOf(reached) >= line.indexOf(kept));
    }

    /**
     * Reads the record kept. One that is no owner-only regular file, or does not read whole, or
     * speaks for another address is discarded, said in a warning: slower, never weaker.
     */
    private @Nullable TreeRecord kept(final List<String> warnings) throws IOException {
        if (state == null) {
            return null;
        }
        final Path file = state.resolve(RECORD);
        if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        try {
            return record(file, repository);
        } catch (CardException | MalformedInputException ex) {
            warnings.add(
                    "the trust record was discarded and the organization read afresh from its"
                            + " first commit: "
                            + (ex instanceof CardException
                                    ? ex.getMessage()
                                    : "it is not UTF-8 text"));
            return null;
        }
    }

    /** Whether the record kept passes every check as the one of an address. */
    private boolean holds(final String address) throws IOException {
        if (state == null || !Files.exists(state.resolve(RECORD), LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        try {
            record(state.resolve(RECORD), address);
            return true;
        } catch (CardException | MalformedInputException ex) {
            return false;
        }
    }

    private record Recorded(TreeRecord record, String digest) {}

    private static TreeRecord record(final Path file, final String address) throws IOException {
        return recorded(file, address).record();
    }

    private static Recorded recorded(final Path file, final String address) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || !OwnerOnlyPaths.holds(file))
            throw new CardException("the trust record is no owner-only regular file");
        final byte[] bytes;
        try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            bytes = input.readAllBytes();
        }
        return new Recorded(
                TreeRecord.read(
                        StandardCharsets.UTF_8
                                .newDecoder()
                                .decode(java.nio.ByteBuffer.wrap(bytes))
                                .toString(),
                        address),
                digest(bytes));
    }

    private Optional<Recorded> shareableRecord() {
        try {
            final Recorded read =
                    ReadTimings.measure(
                            ReadTimings.Phase.READ,
                            () ->
                                    recorded(
                                            java.util.Objects.requireNonNull(state).resolve(RECORD),
                                            repository));
            return read.record().checkedAt() != null && read.record().waiting() == null
                    ? Optional.of(read)
                    : Optional.empty();
        } catch (IOException | CardException ex) {
            CalledOff.passOn(ex);
            return Optional.empty();
        }
    }

    private TreeChecks checks() {
        return new TreeChecks(java.util.Objects.requireNonNull(state), scope(), clock);
    }

    private String scope() {
        return TreeRepository.digest(
                Json.write(
                        List.of(
                                repository,
                                organisation,
                                description.vouchedBy(),
                                java.util.Objects.requireNonNull(state)
                                        .toAbsolutePath()
                                        .normalize()
                                        .toString())));
    }

    private String questionDigest(String identity) {
        return TreeRepository.digest(Json.write(List.of(scope(), identity)));
    }

    private static String digest(byte[] bytes) {
        try {
            return java.util.HexFormat.of()
                    .formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is required", ex);
        }
    }

    /** Makes a folder that is closed from its first moment, and each above it as needed. */
    static void closed(final Path directory) throws IOException {
        final Path above = directory.toAbsolutePath().getParent();
        if (above != null) {
            Files.createDirectories(above);
        }
        try {
            OwnerOnlyPaths.createFolder(directory);
        } catch (java.nio.file.FileAlreadyExistsException ex) {
            // There already, or made by a run at once; the caller closes it.
        }
    }

    /** Writes the record owner-only and whole: a reader never finds half of one. */
    private void keep(final TreeRecord record, final boolean whole) throws IOException {
        final Path directory = java.util.Objects.requireNonNull(state, "a store that keeps");
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            closed(directory);
        }
        OwnerOnlyPaths.close(directory);
        final Path staged = OwnerOnlyPaths.create(directory, ".", ".json.staged");
        try {
            Files.writeString(
                    staged,
                    new TreeRecord(
                                    record.commit(),
                                    record.model(),
                                    record.refusals(),
                                    whole ? Instant.now() : null,
                                    whole ? null : record.waiting())
                            .toJson(repository),
                    StandardCharsets.UTF_8);
            Files.move(
                    staged,
                    directory.resolve(RECORD),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(staged);
        }
    }
}
