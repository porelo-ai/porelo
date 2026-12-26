package org.fuin.porelo.app.task;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.fuin.porelo.app.account.ForgeServices;
import org.fuin.porelo.app.account.GitCredentialNames;
import org.fuin.porelo.app.account.HostKeys;
import org.fuin.porelo.app.account.NeedCredentials;
import org.fuin.porelo.app.account.RepositoryAddress;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.CredentialCheck;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.MissingCredential;
import org.fuin.porelo.app.model.SubtreeSources;
import org.fuin.porelo.app.model.TaskSources;
import org.fuin.porelo.app.model.UpstreamProbe;
import org.fuin.porelo.core.credential.CredentialNeed;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.core.process.CalledOff;
import org.fuin.porelo.core.process.RunningTelemetry;
import org.fuin.porelo.core.process.StepLog;
import org.fuin.porelo.core.project.AddressCredential;
import org.fuin.porelo.gate.GateException;
import org.fuin.porelo.gate.SourceInputs;
import org.fuin.porelo.gate.SourceRemote;
import org.fuin.porelo.gate.SubtreeHistory;
import org.jspecify.annotations.Nullable;

/**
 * Says for each repository a checkout is made of whether it can take part in a task's start.
 *
 * <p><strong>Only a confirmed address is ever asked or pushed to.</strong> The lines that make a
 * directory a subtree are text any commit can carry, an agent's too, so an address a remote of the
 * checkout suggests could send a private directory elsewhere. {@link Parts#confirmed()} is the one
 * place that says which address the person took.
 */
public final class SourceChecks {

    /** How long one question to a source may take, so a check costs seconds and not minutes. */
    static final Duration LIMIT = Duration.ofSeconds(30);

    /** Whether a source can take part; the contract's {@code SourceOutcome}. */
    public enum Outcome {
        /** It can. */
        READY,
        /** A submodule beside subtrees: the gate would get its pointer alone. */
        SUBMODULE,
        /** Its whole history would reach the task. */
        NOT_SQUASHED,
        /** No address is known for it. */
        ADDRESS_UNKNOWN,
        /** Its address is suggested and not confirmed. */
        ADDRESS_UNCONFIRMED,
        /** Its forge takes no push from the person. */
        PUSH_REFUSED,
        /** It holds the task's branch already. */
        BRANCH_TAKEN,
        /** Its branch is not at the address. */
        UNKNOWN_BRANCH,
        /** Two sources share one directory. */
        DIRECTORY_TAKEN,
        /** Its address, directory or branch is not one Porelo takes, or meets another's. */
        NOT_ALLOWED,
        /** Its commit is not on the branch the task starts from. */
        NOT_ON_BASE,
        /** This machine never met its host. */
        UNKNOWN_HOST_KEY,
        /** Its address cannot be read. */
        UNREADABLE,
        /** No credential of the person's serves it. */
        CREDENTIAL_MISSING
    }

    /**
     * An address the person took for one directory of a checkout.
     *
     * @param address The address.
     * @param branch The branch it is pulled from, or {@code null} for its default one.
     * @param build Where the person keeps that its builds are read, or {@code null}.
     */
    public record Confirmed(
            String address, @Nullable String branch, SubtreeSources.@Nullable Build build) {

        /** An address no build source is kept for. */
        public Confirmed(final String address, final @Nullable String branch) {
            this(address, branch, null);
        }

        /** Never the address, which can name a private repository. */
        @Override
        public String toString() {
            return "Confirmed";
        }
    }

    /**
     * What a check takes from the machine.
     *
     * @param remote Asks a source.
     * @param confirmed The address the person took for a directory, or {@code null}.
     * @param said Sorts what git said about an address that cannot be read.
     * @param forge Whether an installed forge adapter covers an address, so that its answer to a
     *     push that only asks says whether the person may push.
     * @param missing Names the credential an address lacks, or {@code null} when one was offered.
     * @param same Whether two addresses are one repository.
     * @param traced Whether everything lent for an address was an access whose change shows here,
     *     so that its answer may be kept a moment.
     */
    public record Parts(
            SourceRemote remote,
            Function<String, @Nullable Confirmed> confirmed,
            BiFunction<String, String, UpstreamProbe.Answer> said,
            Predicate<String> forge,
            Function<String, @Nullable MissingCredential> missing,
            java.util.function.BiPredicate<String, String> same,
            Predicate<String> traced) {

        /**
         * Returns the real ones.
         *
         * @param context The machine.
         * @param project The project's name.
         * @param repository The repository's name.
         * @param confirmed The address the person took for a directory, or {@code null}.
         * @return The parts.
         */
        public static Parts of(
                final PoreloContext context,
                final String project,
                final String repository,
                final Function<String, @Nullable Confirmed> confirmed) {
            final TracedLending lending =
                    new TracedLending(GateSupport.lending(context, project + "-" + repository));
            return new Parts(
                    GateSupport.sources(context, lending, LIMIT),
                    confirmed,
                    (address, said) -> UpstreamProbe.answer(context, address, said),
                    address -> ForgeServices.covers(context, address),
                    address -> lacking(context, address),
                    RepositoryAddress::sameUpstream,
                    lending::traced);
        }

        private static @Nullable MissingCredential lacking(
                final PoreloContext context, final String address) {
            final NeedCredentials credentials = new NeedCredentials(context);
            if (CredentialCheck.git(context, address).credential() != null) {
                return null;
            }
            final CredentialNeed need;
            try {
                need = credentials.gitNeed(address, null);
            } catch (final CredentialRefusal ex) {
                // Two adapters claim the address: what git said about it stands.
                return null;
            }
            return need == null
                    ? null
                    : new MissingCredential(
                            need.service(),
                            null,
                            need,
                            "",
                            List.of(GitCredentialNames.storeCommandFor(address).split(" ")),
                            "ask-again");
        }
    }

    /**
     * What is asked.
     *
     * @param base What the commit the task starts from says.
     * @param checkout What the checkout's own newest commit says, or {@code null} when it is not
     *     known or the same.
     * @param own The checkout's own addresses: where it lies, its origin, its upstream.
     * @param branch The task's branch, or {@code null} while the task has no name.
     */
    public record Asked(
            SubtreeHistory.Reading base,
            SubtreeHistory.@Nullable Reading checkout,
            List<String> own,
            @Nullable String branch) {

        /** Constructor. */
        public Asked {
            own = List.copyOf(own);
        }

        /** Never an address. */
        @Override
        public String toString() {
            return "Asked[" + branch + "]";
        }
    }

    /**
     * What one source came to.
     *
     * @param directory Its directory.
     * @param address Its address, or {@code null} when none is known or a refused one may hold a
     *     credential.
     * @param branch The branch it is pulled from, or {@code null} when none is known.
     * @param outcome Whether it can take part.
     * @param pushChecked With {@link Outcome#READY}, whether it said that the person may push.
     * @param detail Why, for a person.
     * @param missing With {@link Outcome#CREDENTIAL_MISSING}, what is missing.
     * @param host With {@link Outcome#UNKNOWN_HOST_KEY}, the host.
     * @param split The source's commit it was last added or pulled at, or "".
     * @param commit The checkout's commit that says so, or "".
     * @param build Where the person keeps that its builds are read, or {@code null}; not part of
     *     the answer, which {@code Subtree} gives.
     */
    public record Check(
            String directory,
            @Nullable String address,
            @Nullable String branch,
            Outcome outcome,
            @Nullable Boolean pushChecked,
            String detail,
            @Nullable MissingCredential missing,
            @Nullable String host,
            String split,
            String commit,
            SubtreeSources.@Nullable Build build) {

        /** A check of a source no build source is kept for. */
        public Check(
                final String directory,
                final @Nullable String address,
                final @Nullable String branch,
                final Outcome outcome,
                final @Nullable Boolean pushChecked,
                final String detail,
                final @Nullable MissingCredential missing,
                final @Nullable String host,
                final String split,
                final String commit) {
            this(
                    directory,
                    address,
                    branch,
                    outcome,
                    pushChecked,
                    detail,
                    missing,
                    host,
                    split,
                    commit,
                    null);
        }

        /** Never the address, which can name a private repository. */
        @Override
        public String toString() {
            return "Check[" + directory + ", " + outcome + "]";
        }
    }

    private final Parts parts;

    private final CheckParts lines;

    private final KeptAnswers.Reading kept;

    /**
     * Creates it.
     *
     * @param parts What it takes from the machine.
     * @param lines Whether each question is written to the step log.
     * @param kept What the sources answered a moment ago, or none for a start, which asks anew.
     */
    SourceChecks(final Parts parts, final CheckParts lines, final KeptAnswers.Reading kept) {
        this.parts = parts;
        this.lines = lines;
        this.kept = kept;
    }

    private SourceRemote.Branches branches(final Supplier<SourceRemote.Branches> asked) {
        return lines.part(
                StepLog.Name.CHECK_SOURCE_BRANCHES, asked, each -> each.reply().answered());
    }

    /**
     * Tells whether every source can take part.
     *
     * @param checks The checks.
     * @return Whether none refuses.
     */
    public static boolean ready(final List<Check> checks) {
        return checks.stream().allMatch(check -> check.outcome() == Outcome.READY);
    }

    /** A subtree on its way through the check. */
    private record Source(SubtreeHistory.Found found, @Nullable Confirmed confirmed) {

        /** A ready source's address was judged and is worked with; a refused one's may not be. */
        private @Nullable String addressFor(final Outcome outcome) {
            if (confirmed == null) {
                return null;
            }
            return outcome == Outcome.READY ? confirmed.address() : sayable(confirmed.address());
        }

        Check answer(final Outcome outcome, final String detail) {
            return with(outcome, null, detail, null, null);
        }

        Check with(
                final Outcome outcome,
                final @Nullable Boolean pushChecked,
                final String detail,
                final @Nullable MissingCredential missing,
                final @Nullable String host) {
            return new Check(
                    found.directory(),
                    addressFor(outcome),
                    confirmed == null ? null : confirmed.branch(),
                    outcome,
                    pushChecked,
                    detail,
                    missing,
                    host,
                    found.split(),
                    found.commit(),
                    confirmed == null ? null : confirmed.build());
        }
    }

    /**
     * Checks every source of a checkout.
     *
     * @param asked What is asked.
     * @return One check for each subtree and, beside subtrees, each submodule, by directory; none
     *     for a checkout without subtrees.
     */
    public List<Check> of(final Asked asked) {
        final Map<String, Check> checks = new TreeMap<>();
        final Map<String, Source> sources = new TreeMap<>();
        for (final SubtreeHistory.Found found : asked.base().subtrees()) {
            sources.put(
                    found.directory(),
                    new Source(found, parts.confirmed().apply(found.directory())));
        }
        final SubtreeHistory.Reading checkout = asked.checkout();
        if (checkout != null) {
            for (final SubtreeHistory.Found found : checkout.subtrees()) {
                if (!sources.containsKey(found.directory())) {
                    checks.put(
                            found.directory(),
                            new Source(found, null)
                                    .answer(
                                            Outcome.NOT_ON_BASE,
                                            "the commit that added it is not on the branch the task"
                                                    + " starts from: push that branch first, or name"
                                                    + " another with --from"));
                }
            }
        }
        if (sources.isEmpty() && checks.isEmpty()) {
            return List.of();
        }
        for (final String path : asked.base().submodules()) {
            checks.put(
                    path,
                    new Check(
                            path,
                            null,
                            null,
                            Outcome.SUBMODULE,
                            null,
                            "a submodule cannot stand beside a subtree: the gate would get its"
                                    + " pointer, neither its commit nor its files",
                            null,
                            null,
                            "",
                            ""));
        }
        return List.copyOf(new TreeMap<>(settled(asked, checks, sources)).values());
    }

    /**
     * A repository chosen for a checkout that is not made yet.
     *
     * @param directory The directory it is to have.
     * @param address Its address, which the person named.
     * @param branch Its branch, or {@code null} for its default one.
     */
    public record Chosen(String directory, String address, @Nullable String branch) {

        /** Never the address, which can name a private repository. */
        @Override
        public String toString() {
            return "Chosen[" + directory + "]";
        }
    }

    /**
     * Checks the repositories chosen for a checkout before it is made.
     *
     * @param chosen Them.
     * @param branch The task's branch, or {@code null} while the task has no name.
     * @return One check for each, in their order; one that is ready names its branch.
     */
    public List<Check> chosen(final List<Chosen> chosen, final @Nullable String branch) {
        final Set<String> twice =
                SourceInputs.takenTwice(chosen.stream().map(Chosen::directory).toList());
        final Map<String, Check> checks = new HashMap<>();
        final Map<String, Source> sources = new LinkedHashMap<>();
        for (final Chosen each : chosen) {
            if (taken(twice, each)) {
                continue;
            }
            final Source source = source(each);
            sources.put(each.directory(), source);
            try {
                SourceInputs.directory(each.directory());
            } catch (final SourceInputs.NotAllowed ex) {
                checks.put(
                        each.directory(),
                        source.answer(Outcome.NOT_ALLOWED, String.valueOf(ex.getMessage())));
            }
        }
        if (!twice.isEmpty()) {
            return chosen.stream()
                    .map(
                            each ->
                                    taken(twice, each)
                                            ? source(each)
                                                    .answer(
                                                            Outcome.DIRECTORY_TAKEN,
                                                            "another chosen repository has this"
                                                                    + " directory: name one"
                                                                    + " differently")
                                            : checks.getOrDefault(each.directory(), unasked(each)))
                    .toList();
        }
        final Map<String, Check> settled =
                settled(
                        new Asked(
                                new SubtreeHistory.Reading(
                                        "", List.of(), List.of(), List.of(), false),
                                null,
                                List.of(),
                                branch),
                        checks,
                        sources);
        return chosen.stream()
                .map(
                        each ->
                                java.util.Objects.requireNonNull(
                                        settled.get(each.directory()), "each is checked"))
                .toList();
    }

    /** An address nobody judged yet, or {@code null} when it holds or may hold a credential. */
    private static @Nullable String sayable(final String address) {
        return AddressCredential.mayBeSaid(address) ? address : null;
    }

    private static boolean taken(final Set<String> twice, final Chosen each) {
        return twice.contains(each.directory().toLowerCase(java.util.Locale.ROOT));
    }

    private static Source source(final Chosen each) {
        return new Source(
                new SubtreeHistory.Found(each.directory(), "", "", true, List.of()),
                new Confirmed(each.address(), each.branch()));
    }

    /**
     * Answers for a chosen repository that is not asked, since another one refuses the start.
     *
     * @param chosen It.
     * @return Its check.
     */
    static Check unasked(final Chosen chosen) {
        return unasked(source(chosen));
    }

    /**
     * Puts the checks of a checkout that was made into the order its sources were chosen in.
     *
     * @param checks The checks, by directory.
     * @param chosen The directories as chosen; empty for a checkout nobody chose sources for.
     * @return The checks in that order, one for a directory nobody chose after them.
     */
    static List<Check> inOrderOf(final List<Check> checks, final List<String> chosen) {
        final List<Check> ordered = new ArrayList<>(checks);
        ordered.sort(
                java.util.Comparator.comparingInt(
                        check -> {
                            final int at = chosen.indexOf(check.directory());
                            return at < 0 ? chosen.size() : at;
                        }));
        return List.copyOf(ordered);
    }

    private static Check unasked(final Source source) {
        final Confirmed confirmed = source.confirmed();
        return new Check(
                source.found().directory(),
                confirmed == null ? null : sayable(confirmed.address()),
                confirmed == null ? null : confirmed.branch(),
                Outcome.READY,
                false,
                "not asked yet, since another source refuses the start",
                null,
                null,
                source.found().split(),
                source.found().commit(),
                confirmed == null ? null : confirmed.build());
    }

    private Map<String, Check> settled(
            final Asked asked, final Map<String, Check> checks, final Map<String, Source> sources) {
        judged(asked, sources).forEach(checks::putIfAbsent);
        final Map<String, Source> open = new LinkedHashMap<>(sources);
        open.keySet().removeAll(checks.keySet());
        // Nothing is asked of a network while something here refuses the start already.
        if (!checks.isEmpty()) {
            open.forEach((directory, source) -> checks.put(directory, unasked(source)));
            return checks;
        }
        checks.putAll(answered(asked, open));
        return checks;
    }

    /** What can be said of the sources without asking one. */
    private Map<String, Check> judged(final Asked asked, final Map<String, Source> sources) {
        final Map<String, Check> refused = new HashMap<>();
        final Set<String> twice = SourceInputs.takenTwice(List.copyOf(sources.keySet()));
        for (final Map.Entry<String, Source> each : sources.entrySet()) {
            final String directory = each.getKey();
            final Source source = each.getValue();
            final Check check = judged(asked, sources, twice, directory, source);
            if (check != null) {
                refused.put(directory, check);
            }
        }
        return refused;
    }

    private @Nullable Check judged(
            final Asked asked,
            final Map<String, Source> sources,
            final Set<String> twice,
            final String directory,
            final Source source) {
        try {
            SourceInputs.prefix(directory);
        } catch (final SourceInputs.NotAllowed ex) {
            return source.answer(Outcome.NOT_ALLOWED, String.valueOf(ex.getMessage()));
        }
        if (twice.contains(directory.toLowerCase(java.util.Locale.ROOT))) {
            return source.answer(
                    Outcome.DIRECTORY_TAKEN,
                    "another source has this directory's name in other letters");
        }
        for (final String other : sources.keySet()) {
            if (!other.equals(directory) && SourceInputs.overlap(directory, other)) {
                return source.answer(
                        Outcome.NOT_ALLOWED,
                        "it overlaps the source in '"
                                + SourceInputs.shown(other)
                                + "': each source needs files of its own");
            }
        }
        if (!source.found().squashed()) {
            return source.answer(
                    Outcome.NOT_SQUASHED,
                    "it was added or pulled without --squash, so its whole history would reach the"
                            + " task: add it again with git subtree add --squash");
        }
        final Confirmed confirmed = source.confirmed();
        if (confirmed == null) {
            return unconfirmed(source);
        }
        try {
            SourceInputs.address(confirmed.address(), true);
            if (confirmed.branch() != null) {
                SourceInputs.branch(confirmed.branch());
            }
        } catch (final SourceInputs.NotAllowed ex) {
            return source.answer(Outcome.NOT_ALLOWED, String.valueOf(ex.getMessage()));
        }
        if (asked.own().stream().anyMatch(own -> parts.same().test(own, confirmed.address()))) {
            return source.answer(
                    Outcome.NOT_ALLOWED,
                    "its address is the checkout's own, so both would push the same branch");
        }
        for (final Map.Entry<String, Source> other : sources.entrySet()) {
            final Confirmed theirs = other.getValue().confirmed();
            if (!other.getKey().equals(directory)
                    && theirs != null
                    && parts.same().test(theirs.address(), confirmed.address())) {
                return source.answer(
                        Outcome.NOT_ALLOWED,
                        "'"
                                + SourceInputs.shown(other.getKey())
                                + "' has the same address, so both would push the same branch");
            }
        }
        return null;
    }

    /** Suggests the one address the checkout's remotes agree on, and never uses it. */
    private Check unconfirmed(final Source source) {
        final List<SubtreeHistory.Remote> remotes = source.found().remotes();
        final String keep =
                "porelo task subtree-source keep "
                        + SourceInputs.word(source.found().directory())
                        + " --address ";
        final boolean one =
                !remotes.isEmpty()
                        && remotes.stream()
                                .allMatch(
                                        each ->
                                                parts.same()
                                                        .test(
                                                                each.address(),
                                                                remotes.getFirst().address()));
        if (!one) {
            return source.answer(
                    Outcome.ADDRESS_UNKNOWN,
                    (remotes.isEmpty()
                                    ? "no remote of the checkout holds its commit"
                                    : "remotes with different addresses hold its commit")
                            + ", so name its address once: "
                            + keep
                            + "<address>");
        }
        final SubtreeHistory.Remote remote = remotes.getFirst();
        return new Check(
                source.found().directory(),
                remote.address(),
                remote.branch(),
                Outcome.ADDRESS_UNCONFIRMED,
                null,
                "the remote '"
                        + SourceInputs.shown(remote.name())
                        + "' holds its commit; confirm once that the work goes there: "
                        + keep
                        + SourceInputs.word(remote.address()),
                null,
                null,
                source.found().split(),
                source.found().commit());
    }

    /** Asks every source at once, so that the slowest alone is waited for. */
    private Map<String, Check> answered(final Asked asked, final Map<String, Source> sources) {
        final Map<String, Future<Check>> running = new LinkedHashMap<>();
        try (ExecutorService threads =
                Executors.newThreadPerTaskExecutor(
                        RunningTelemetry.carrying(Thread.ofVirtual().factory()))) {
            sources.forEach(
                    (directory, source) ->
                            running.put(directory, threads.submit(() -> answered(asked, source))));
        }
        // Each question was broken off with this thread: what is left of them is no answer.
        CalledOff.check();
        final Map<String, Check> checks = new HashMap<>();
        running.forEach(
                (directory, check) -> {
                    try {
                        checks.put(directory, check.get());
                    } catch (final InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        throw new GateException("the check of the sources was interrupted", ex);
                    } catch (final ExecutionException ex) {
                        CalledOff.passOn(ex);
                        final Source refused =
                                java.util.Objects.requireNonNull(sources.get(directory), "asked");
                        final MissingCredential missing =
                                ex.getCause() instanceof CredentialRefusal
                                        ? parts.missing()
                                                .apply(
                                                        java.util.Objects.requireNonNull(
                                                                        refused.confirmed(),
                                                                        "only confirmed are asked")
                                                                .address())
                                        : null;
                        if (missing != null) {
                            checks.put(
                                    directory,
                                    refused.with(
                                            Outcome.CREDENTIAL_MISSING,
                                            null,
                                            "no credential of yours could be lent to it",
                                            missing,
                                            null));
                            return;
                        }
                        // Its kind alone: a lease's or git's words can hold anything.
                        checks.put(
                                directory,
                                refused.answer(
                                        Outcome.UNREADABLE,
                                        "it could not be asked ("
                                                + java.util.Objects.requireNonNullElse(
                                                                ex.getCause(), ex)
                                                        .getClass()
                                                        .getSimpleName()
                                                + ")"));
                    }
                });
        return checks;
    }

    /** The question a source is asked, whatever directory it has in the checkout. */
    private record Question(
            String address, @Nullable String from, @Nullable String branch, String split) {

        /** Never the address, which can name a private repository. */
        @Override
        public String toString() {
            return "Question";
        }
    }

    /** What a ready source answered, without anything of the checkout it was asked for. */
    private record Ready(@Nullable String branch, @Nullable Boolean pushChecked, String detail) {}

    /** Asks one source, or takes over that it was ready a moment ago. */
    private Check answered(final Asked asked, final Source source) {
        final Confirmed confirmed =
                java.util.Objects.requireNonNull(source.confirmed(), "only confirmed are asked");
        final String address = confirmed.address();
        if (SourceInputs.isLocal(address)) {
            // Asked where it lies at once, and no stamp shows a change of it.
            return questioned(asked, source);
        }
        final Object answer =
                kept.of(
                        new Question(
                                address,
                                confirmed.branch(),
                                asked.branch(),
                                source.found().split()),
                        Object.class,
                        () -> {
                            final Check check = questioned(asked, source);
                            return check.outcome() == Outcome.READY
                                    ? new KeptAnswers.Heard<>(
                                            new Ready(
                                                    check.branch(),
                                                    check.pushChecked(),
                                                    check.detail()),
                                            parts.traced().test(address))
                                    : new KeptAnswers.Heard<>(check, false);
                        });
        return answer instanceof Ready ready
                ? new Source(
                                source.found(),
                                new Confirmed(address, ready.branch(), confirmed.build()))
                        .with(Outcome.READY, ready.pushChecked(), ready.detail(), null, null)
                : (Check) answer;
    }

    private Check questioned(final Asked asked, final Source source) {
        final Confirmed confirmed =
                java.util.Objects.requireNonNull(source.confirmed(), "only confirmed are asked");
        final String address = confirmed.address();
        final Set<String> names = new HashSet<>();
        if (confirmed.branch() != null) {
            names.add(confirmed.branch());
        }
        if (asked.branch() != null) {
            names.add(asked.branch());
        }
        final List<String> named = List.copyOf(names);
        final String pushed = asked.branch() == null ? "porelo/check" : asked.branch();
        // Beside each other only for an address the person named for this start: of a subtree's the
        // history says first whether it is the right one, before the push's credential goes there.
        if (!fresh(source) || SourceInputs.isLocal(address)) {
            return answered(
                    asked,
                    source,
                    confirmed,
                    branches(() -> parts.remote().branches(address, named)),
                    () -> parts.remote().pushOffered(address, pushed));
        }
        try (SourceRemote.Opening opening = parts.remote().opening(address, named, pushed)) {
            return answered(
                    asked, source, confirmed, branches(opening::branches), opening::pushOffered);
        }
    }

    private SourceRemote.Holding holding(
            final String address, final @Nullable String branch, final String commit) {
        return lines.part(
                StepLog.Name.CHECK_SOURCE_HISTORY,
                () -> parts.remote().holds(address, branch, commit),
                each -> each == SourceRemote.Holding.HOLDS);
    }

    /** Whether it was chosen for this start, so no commit says where it was taken. */
    private static boolean fresh(final Source source) {
        return source.found().split().isEmpty();
    }

    private Check answered(
            final Asked asked,
            final Source given,
            final Confirmed taken,
            final SourceRemote.Branches branches,
            final Supplier<SourceRemote.Reply> pushOffered) {
        Source source = given;
        Confirmed confirmed = taken;
        final String address = confirmed.address();
        final boolean fresh = fresh(source);
        if (!branches.reply().answered()) {
            return unread(source, address, branches.reply());
        }
        if (fresh && confirmed.branch() == null) {
            if (branches.defaultBranch() == null) {
                return source.answer(
                        Outcome.UNKNOWN_BRANCH, "its address names no default branch: choose one");
            }
            final String unlisted = branches.defaultBranch();
            confirmed = new Confirmed(address, unlisted, confirmed.build());
            source = new Source(source.found(), confirmed);
            if (!branches.commits().containsKey(confirmed.branch())
                    && branches.head() == null
                    && branches(() -> parts.remote().branches(address, List.of(unlisted)))
                            .commits()
                            .isEmpty()) {
                return source.answer(
                        Outcome.UNKNOWN_BRANCH, "it has no commit on its default branch yet");
            }
        } else if (confirmed.branch() != null
                && !branches.commits().containsKey(confirmed.branch())) {
            return source.answer(
                    Outcome.UNKNOWN_BRANCH,
                    "its address has no branch '" + SourceInputs.shown(confirmed.branch()) + "'");
        }
        if (asked.branch() != null && branches.commits().containsKey(asked.branch())) {
            return source.answer(
                    Outcome.BRANCH_TAKEN,
                    "it already has the branch '"
                            + SourceInputs.shown(asked.branch())
                            + "', which the task's work would go to");
        }
        // Asked at every start: a path can be another checkout by now, and a history rewritten.
        final SourceRemote.Holding holding =
                fresh
                        ? SourceRemote.Holding.HOLDS
                        : holding(address, confirmed.branch(), source.found().split());
        if (holding == SourceRemote.Holding.UNASKED) {
            return source.answer(
                    Outcome.UNREADABLE, "its address answered, but its history could not be read");
        }
        if (holding == SourceRemote.Holding.LACKS) {
            return source.answer(
                    Outcome.ADDRESS_UNKNOWN,
                    "the address kept for it does not hold the commit it was taken at: keep the"
                            + " right one with porelo task subtree-source keep "
                            + SourceInputs.word(source.found().directory())
                            + " --address <address>");
        }
        if (SourceInputs.isLocal(address)) {
            return unchecked(source);
        }
        final SourceRemote.Reply push =
                lines.part(
                        StepLog.Name.CHECK_SOURCE_PUSH, pushOffered, SourceRemote.Reply::answered);
        if (!push.answered()) {
            final Check refused = unread(source, address, push);
            return refused.outcome() == Outcome.CREDENTIAL_MISSING
                            || !push.late()
                                    && parts.said().apply(address, push.said()).cause()
                                            == UpstreamProbe.Cause.KEY_REFUSED
                    ? source.with(
                            refused.missing() == null
                                    ? Outcome.PUSH_REFUSED
                                    : Outcome.CREDENTIAL_MISSING,
                            null,
                            "it can be read, but takes no push from you, so the task's work could"
                                    + " not reach it",
                            refused.missing(),
                            null)
                    : refused;
        }
        return parts.forge().test(address)
                ? source.with(Outcome.READY, true, "it takes your push", null, null)
                : unchecked(source);
    }

    private static Check unchecked(final Source source) {
        return source.with(
                Outcome.READY,
                false,
                "whether it takes your push could not be checked; a refusal shows when the work is"
                        + " released",
                null,
                null);
    }

    /** Sorts why an address could not be read, in Porelo's own words. */
    private Check unread(
            final Source source, final String address, final SourceRemote.Reply reply) {
        if (reply.late()) {
            return source.answer(Outcome.UNREADABLE, "its address did not answer in time");
        }
        if (SourceInputs.isLocal(address)) {
            return source.answer(
                    Outcome.UNREADABLE, "there is no repository this account can read at its path");
        }
        final UpstreamProbe.Answer answer = parts.said().apply(address, reply.said());
        final String detail =
                answer.detail() + (answer.fix().isEmpty() ? "" : " Then: '" + answer.fix() + "'");
        if (answer.cause() == UpstreamProbe.Cause.UNKNOWN_HOST_KEY) {
            return source.with(
                    Outcome.UNKNOWN_HOST_KEY, null, detail, null, HostKeys.nameOf(address));
        }
        final MissingCredential missing =
                answer.cause() == UpstreamProbe.Cause.KEY_REFUSED
                        ? parts.missing().apply(address)
                        : null;
        return missing == null
                ? source.answer(Outcome.UNREADABLE, detail)
                : source.with(Outcome.CREDENTIAL_MISSING, null, detail, missing, null);
    }

    /**
     * Takes the checks of a start whose sources can all take part.
     *
     * @param start The commit the task starts from.
     * @param checks The checks.
     * @param branch The task's branch.
     * @return The sources.
     */
    public static TaskSources recorded(
            final String start, final List<Check> checks, final String branch) {
        if (!ready(checks)) {
            throw new IllegalArgumentException("a source that cannot take part is never recorded");
        }
        return new TaskSources(
                start,
                checks.stream()
                        .map(
                                check ->
                                        new TaskSources.Source(
                                                        check.directory(),
                                                        java.util.Objects.requireNonNull(
                                                                check.address(),
                                                                "a ready source's"),
                                                        branch,
                                                        Boolean.TRUE.equals(check.pushChecked()),
                                                        check.split(),
                                                        check.commit())
                                                .readBy(check.build()))
                        .toList());
    }
}
